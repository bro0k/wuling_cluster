#include "eq100_uart.h"
#include "eq100_memory.h"

static const char software[] = "Q10000600HA0140006";

static uint16_t le16(const uint8_t *p) {
    return (uint16_t)(p[0] | (p[1] << 8));
}

static uint16_t crc16(const uint8_t *p, size_t len) {
    uint16_t crc = 0xffff;
    while (len--) {
        crc ^= *p++;
        for (unsigned i = 0; i < 8; ++i)
            crc = (crc >> 1) ^ ((crc & 1) ? 0xa001 : 0);
    }
    return crc;
}

bool eq100_payload(eq100_uart *uart, const uint8_t *data, size_t len,
                   uint32_t tick, eq100_core *out) {
    if (!len) return false;
    if (data[0] == 0x11) {
        uart->identity_ok = len >= 20 && len <= 129 &&
            !memcmp(data + 2, software, sizeof(software) - 1);
        return false;
    }
    /* 短包不拼接上次残余。只读到 SOC 所在的最后一个必要字节。 */
    if (data[0] != 0x10 || len < 0x31 || len > 129) return false;
    uint16_t speed = le16(data + 0x0c), range = le16(data + 0x20);
    uint8_t gear = data[0x22], soc = data[0x30];
    if (speed == UINT16_MAX || range > 1023 || soc > 100 ||
        (gear != 'P' && gear != 'R' && gear != 'N' && gear != 'D')) return false;
    *out = (eq100_core){.tick = tick, .speed_kmh = speed, .range_raw = range,
        .gear = gear, .soc = soc, .range_visible = range >= 20,
        .identity_ok = uart->identity_ok};
    out->len = len < sizeof(out->raw) ? len : sizeof(out->raw);
    memcpy(out->raw, data, out->len);
    return true;
}

bool eq100_receive(eq100_uart *uart, uint8_t byte, uint32_t tick, eq100_core *out) {
    eq100_frame frame;
    return eq100_receive_frame(uart, byte, &frame) &&
        eq100_payload(uart, frame.payload, frame.len, tick, out);
}

bool eq100_receive_frame(eq100_uart *uart, uint8_t byte, eq100_frame *out) {
    uint8_t *p = uart->bytes;
    uart->bytes[uart->used++] = byte;
    while (uart->used) {
        size_t n = uart->used;
        if (p[0] == 0x55 && (n < 2 || p[1] == 0x80 || p[1] == 0x81) &&
            (n < 3 || p[2] == 0xc6 || p[2] == 0xd6 || p[2] == 0xd5) &&
            (n < 4 || (p[3] >= 1 && p[3] <= 129))) {
            if (n < 4 || n < 6u + p[3]) return false;
            size_t len = p[3];
            if (crc16(p + 1, 3 + len) == le16(p + 4 + len)) {
                memcpy(out->address, p + 1, 2);
                out->len = (uint8_t)len;
                memcpy(out->payload, p + 4, len);
                uart->used -= 6 + len;
                memmove(p, p + 6 + len, uart->used);
                return true;
            }
        }
        /* 丢弃一个字节重新同步，保留坏帧内可能出现的新帧头。 */
        memmove(p, p + 1, --uart->used);
    }
    return false;
}

bool eq100_merge_core(eq100_source *dst, const eq100_core *core) {
    if (!core->identity_ok || !core->range_visible || dst->tick != core->tick ||
        dst->pkt10[1] != 0) return false;
    dst->pkt10[0x1c] = (uint8_t)core->speed_kmh;
    dst->pkt10[0x1d] = (uint8_t)(core->speed_kmh >> 8);
    dst->pkt10[0x26] = (uint8_t)core->range_raw;
    dst->pkt10[0x27] = (uint8_t)(core->range_raw >> 8);
    dst->pkt10[0x2a] = core->soc;
    dst->pkt10[0x3c] = core->gear;
    memcpy(dst->pkt11 + 0x18, software, sizeof(software));
    return true;
}

static uint32_t le32(const uint8_t *p) {
    return le16(p) | ((uint32_t)le16(p + 2) << 16);
}

static void merge_bits(uint8_t *p, uint32_t mask, uint32_t value) {
    uint32_t word = (le32(p) & ~mask) | (value & mask);
    for (unsigned i = 0; i < 4; ++i) p[i] = (uint8_t)(word >> (8*i));
}

bool eq100_merge_extended(eq100_source *dst, const eq100_core *core) {
    if (core->len < 0x6d) return false;
    const uint8_t *r = core->raw;
    uint8_t page = r[0x36] & 7, mode = r[0x23];
    uint16_t power = le16(r + 0x10);
    if (page > 2 || (mode != 'N' && mode != 'E' && mode != 'e' && mode != 'S') ||
        power < 4100 - 1020 || power > 4100 - 1020 + 0x7fff || !eq100_merge_core(dst, core))
        return false;

    uint8_t *p = dst->pkt10;
    uint32_t lamps = le16(r + 8), body = le32(r + 0x2c);
    /* 行李厢来自尾门控件。制动灯为两位枚举，倒车灯在第三字节。 */
    merge_bits(p + 8, UINT32_MAX, (le32(r + 4) & ~0x400u) | ((body & 32) << 5));
    merge_bits(p + 12, 0xf7f, (lamps & 0x7f) | ((lamps & 0x1e00) >> 1));
    merge_bits(p + 16, 0xb7ef, (body & 0x17ef) | ((body & 0x6000) == 0x4000 ? 0x2000 : 0)
               | ((body & 0x10000) >> 1));
    memcpy(p + 0x14, r + 0x14, 8);
    merge_bits(p + 0x20, 0xffff, power - 4100 + 1020);
    p[0x3b] = mode;
    dst->page = page;
    merge_bits(p + 0x40, 0x3e, (page << 1) | ((r[0x36] & 0x38) == 8 ? 32 : 0));
    p[0x44] = r[0x32];
    p[0x45] = r[0x33];
    p[0x46] = r[0x60];
    merge_bits(p + 0x48, 0x3f3f, le16(r + 0x38));
    memcpy(p + 0x4a, r + 0x3a, 4);
    merge_bits(p + 0x4e, 0xff07, le16(r + 0x3e));

    /* 原厂 16f2b8 的两组显示字需拆分重排。LV01 不能当成自动远光。 */
    uint32_t a = le32(r + 0x64), b = le32(r + 0x68);
    uint32_t w60 = (a & 7) | ((b & 64) >> 3) | ((b & 32) >> 1)
        | ((a & 24) << 2) | ((r[0x6c] & 64) << 1) | ((a & 0x1fffe0) << 3)
        | ((b & 31) << 24) | (((b >> 11) & 7) << 29);
    uint32_t w64 = ((b >> 12) & 0x3ffc) | ((b & 0x600) << 5) | ((a >> 5) & 0x7f0000);
    merge_bits(p + 0x60, UINT32_MAX, w60);
    merge_bits(p + 0x64, 0x7ffffc, w64);
    merge_bits(p + 0x68, 0x3f, r[0x6c]);
    return true;
}
