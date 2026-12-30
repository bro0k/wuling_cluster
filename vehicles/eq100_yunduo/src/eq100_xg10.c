#include "eq100_xg10.h"
#include "eq100_memory.h"

size_t eq100_size(void) { return sizeof(eq100_stream); }

static void put32(uint8_t *p, uint32_t n) {
    for (unsigned i = 0; i < 4; ++i) p[i] = (uint8_t)(n >> (8 * i));
}

static uint8_t *header(uint8_t *out, uint8_t type, uint32_t seq, uint32_t len) {
    memset(out, 0, 20 + len);
    memcpy(out, "XG10", 4);
    out[4] = 1;
    out[5] = type;
    put32(out + 8, seq);
    put32(out + 12, len);
    return out + 20;
}

int eq100_hello(uint32_t seq, uint32_t now, int anim_done, bool vehicle_enabled,
                uint8_t out[76]) {
    if (anim_done != 0 && anim_done != 1) return 0;
    uint8_t *p = header(out, 1, seq, 56);
    put32(p, 1280u | (480u << 16));
    put32(p + 4, vehicle_enabled ? 0x11 : 0x01);
    put32(p + 24, now);
    p[52] = (uint8_t)anim_done;
    return 76;
}

static bool valid(const eq100_source *s) {
    static const char sw[] = "Q10000600HA0140006";
    uint8_t gear = s->pkt10[0x3c];
    uint16_t range = s->pkt10[0x26] | (s->pkt10[0x27] << 8);
    return s->gate <= 1 && s->page <= 15 && s->mode <= 4 &&
           !(s->pkt10[0x1c] == 0xff && s->pkt10[0x1d] == 0xff) &&
           range >= 20 && range <= 1023 &&
           s->pkt10[1] == 0 && s->pkt10[0x2a] <= 100 &&
           (gear == 'P' || gear == 'R' || gear == 'N' || gear == 'D') &&
           memcmp(s->pkt11 + 0x18, sw, sizeof(sw)) == 0;
}

int eq100_poll(eq100_stream *stream, const eq100_source *src, uint32_t now,
               bool requested, uint8_t out[204]) {
    /* 过期采集值不得用发送时间重新包装成心跳。 */
    if (!src || now - src->tick > 50 || !valid(src)) return 0;
    const eq100_source *prev = &stream->previous;
    uint32_t elapsed = now - stream->sent_at;
    uint32_t delta = src->tick - prev->tick;
    bool first = !stream->initialized;
    if (!first && (!elapsed || elapsed > INT32_MAX || !delta || delta > INT32_MAX)) return 0;

    uint8_t flags = 0;
    if (first || memcmp(src->pkt10, prev->pkt10, 112)) flags |= 1;
    if (first || memcmp(src->pkt11, prev->pkt11, 56)) flags |= 2;
    if (first || src->gate != prev->gate || src->page != prev->page || src->mode != prev->mode)
        flags |= 8;
    if (first && stream->live) flags = 7;
    else if (flags) ++stream->changes;
    if (requested || (!first && (stream->live || !flags) && elapsed >= 1000)) flags |= 4;
    if (!flags) return 0;

    uint8_t *p = header(out, 2, ++stream->seq, 184);
    put32(p, now);
    put32(p + 4, stream->changes);
    p[8] = src->gate;
    p[9] = src->page;
    p[10] = src->mode;
    p[11] = flags;
    p[12] = 112;
    p[14] = 56;
    memcpy(p + 16, src->pkt10, 112);
    memcpy(p + 128, src->pkt11, 56);
    stream->previous = *src;
    stream->sent_at = now;
    stream->initialized = true;
    return 204;
}
