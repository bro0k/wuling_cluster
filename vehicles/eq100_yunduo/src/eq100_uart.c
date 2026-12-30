#include "eq100_uart.h"
#include <string.h>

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
    return true;
}

bool eq100_receive(eq100_uart *uart, uint8_t byte, uint32_t tick, eq100_core *out) {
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
                bool valid = eq100_payload(uart, p + 4, len, tick, out);
                uart->used -= 6 + len;
                memmove(p, p + 6 + len, uart->used);
                return valid;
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
