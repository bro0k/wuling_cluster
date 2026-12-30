#include "veh10011.h"

_Static_assert(ATOMIC_INT_LOCK_FREE == 2, "UART producer needs lock-free unsigned exchange");
/* 低两位为槽号。生产者和消费者各独占一个槽，交换时只移交中间槽。
 * 代号随无效采样递增，即便坏样本很快被覆盖，消费者仍能结束旧连接。 */
enum { NEW_SAMPLE = 4 };

void eq100_feed_init(eq100_feed *f) {
    f->uart = (eq100_uart){0};
    f->generation = 0;
    f->seen = false;
    f->writer = 0;
    f->reader = 1;
    atomic_init(&f->middle, 2);
}

void eq100_ingest(eq100_feed *f, const uint8_t *p, size_t n, uint32_t tick) {
    eq100_core core;
    eq100_update *u = &f->slots[f->writer];
    if (p && n && *p != 0x10 && *p != 0x11) return;
    if (f->seen && tick - f->last_rx >= EQ100_LOSS_MS) {
        f->uart.identity_ok = false;
        ++f->generation;
    }
    if (!p || !n) {
        f->uart = (eq100_uart){0};
        f->seen = false;
        *u = (eq100_update){0};
    } else {
        f->seen = true;
        f->last_rx = tick;
        bool ok = eq100_payload(&f->uart, p, n, tick, &core);
        if (*p == 0x11 && f->uart.identity_ok) return;
        /* 仅遥测，显示开关关闭、原厂模式。未知百分比用中性占位，SDK 单独标记缺失。 */
        u->source = (eq100_source){.tick = tick, .pkt10 = {[0x3e] = 100}};
        u->valid = ok && eq100_merge_extended(&u->source, &core);
    }
    if (!u->valid) ++f->generation;
    u->generation = f->generation;
    f->writer = atomic_exchange_explicit(&f->middle, f->writer | NEW_SAMPLE,
                                          memory_order_acq_rel) & ~NEW_SAMPLE;
}

static bool take(eq100_feed *f, eq100_update *u) {
    if (!(atomic_load_explicit(&f->middle, memory_order_acquire) & NEW_SAMPLE)) return false;
    f->reader = atomic_exchange_explicit(&f->middle, f->reader, memory_order_acq_rel) & ~NEW_SAMPLE;
    *u = f->slots[f->reader];
    return true;
}

static bool send_all(const eq100_transport *io, eq100_link *link, const uint8_t *p, unsigned n, uint32_t start) {
    while (n) {
        if (io->now() - start >= EQ100_PERIOD_MS) return false;
        int sent = io->write(link, p, n);
        if (sent <= 0 || (unsigned)sent > n) return false;
        n -= (unsigned)sent;
        p += sent;
    }
    return true;
}

void eq100_veh10011_task(eq100_feed *f, const eq100_transport *io) {
    eq100_link link = {0};
    eq100_stream stream = {.live = true};
    eq100_update u = {0};
    bool connected = false, requested = false;
    uint32_t generation = 0, last_sample = 0, retry = 0, failed_at = 0;
    uint8_t frame[204];
    unsigned wait;
    bool pending = false;
    do {
        wait = 10;
        bool fresh = take(f, &u);
        if (fresh) pending = u.valid;
        uint32_t now = io->now();
        if (connected && ((!fresh && now - last_sample >= EQ100_LOSS_MS) ||
                          (fresh && (!u.valid || generation != u.generation)))) {
            io->close(&link);
            connected = false;
        }
        if (!connected) {
            if (!pending) continue;
            if (now - u.source.tick > EQ100_PERIOD_MS) {
                pending = false;
                continue;
            }
            if (now - failed_at < retry) continue;
            if (!io->connect_host(&link, EQ100_PORT)) {
                failed_at = io->now();
                retry = 2000;
                continue;
            }
            connected = true;
            retry = 0;
            requested = false;
            stream.initialized = false;
            /* 建连可能阻塞。取走建连期间的新样本，绝不重打时间戳。 */
            take(f, &u);
            generation = u.generation;
            if (!u.valid) {
                pending = false;
                io->close(&link);
                connected = false;
                continue;
            }
            last_sample = u.source.tick;
        }
        int pull = io->pull(&link);
        if (pull >= 0) {
            requested |= pull > 0;
            if (fresh) last_sample = u.source.tick;
            if (!pending) continue;
            now = io->now();
            uint32_t elapsed = now - stream.sent_at;
            if (stream.initialized && elapsed < EQ100_PERIOD_MS) {
                unsigned left = EQ100_PERIOD_MS - elapsed;
                if (left < wait) wait = left;
                continue;
            }
            pending = false;
            int n = eq100_poll(&stream, &u.source, now, requested, frame);
            if (!n) continue;
            if (send_all(io, &link, frame, (unsigned)n, now)) {
                requested = false;
                continue;
            }
        }
        io->close(&link);
        connected = false;
        pending = false;
        failed_at = io->now();
        retry = 1000;
    } while (io->delay(wait));
    if (connected) io->close(&link);
}
