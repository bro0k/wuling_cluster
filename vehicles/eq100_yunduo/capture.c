#define _POSIX_C_SOURCE 200809L
/* 只读标准输入。默认逐帧 JSONL，--fixture 仅生成离线测试向量。 */
#include "src/eq100_uart.h"
#include <stdio.h>
#include <string.h>
#include <time.h>

static unsigned word(const uint8_t *p) {
    return p[0] | (p[1] << 8);
}

static unsigned dword(const uint8_t *p) {
    return word(p) | word(p+2) << 16;
}

static void tpms(const uint8_t *r) {
    unsigned mux = r[6] & 3;
    bool available[4];
    printf(",\"tpms\":{\"status\":[");
    for (unsigned i = 0; i < 4; ++i) {
        unsigned code = (r[i/2] >> (3*(i%2))) & 7;
        available[i] = !(r[6] & 4) && (code == 0 || code == 1 || code == 4);
        printf("%s%u", i ? "," : "", code);
    }
    printf("],\"kpa\":[");
    for (unsigned i = 0; i < 4; ++i) {
        if (i) putchar(',');
        if (available[i] && r[2+i]) printf("%d", r[2+i]*138/100);
        else printf("null");
    }
    printf("],\"wheel\":%u,\"temp_c\":", mux);
    if (available[mux]) printf("%d", r[7]*65/100-40);
    else printf("null");
    putchar('}');
}

static void diagnostics(const eq100_core *sample) {
    const uint8_t *r = sample->raw;
    int current = (int)word(r + 30) - 1000;
    printf(",\"motor_rpm\":%d,\"voltage_v\":%u,\"current_a\":%d,\"power_raw\":%u,"
           "\"odo_km\":%u,\"trip_tenths_km\":%u,\"mode_raw\":%u,\"ambient_raw\":%u",
           ((int)word(r + 14) - 32768) / 100 * 100, word(r + 28),
           current > 1000 ? 1000 : current, word(r + 16),
           dword(r + 20), dword(r + 24),
           r[35], (r[46] >> 1) & 1);
    if (sample->len >= 0x40) tpms(r + 0x38);
    if (sample->len >= 0x60) {
        static const unsigned bits[] = {0,3,8,11,16,19,22,25,28,32,35,38};
        printf(",\"radar_raw\":[");
        for (unsigned i = 0; i < sizeof(bits)/sizeof(*bits); ++i)
            printf("%s%u", i ? "," : "", (word(r + 0x58 + bits[i]/8) >> (bits[i]%8)) & 7);
        printf("]");
    }
    if (sample->len >= 124) {
        unsigned hw = dword(r + 0x78);
        printf(",\"device_info\":{\"sw\":\"%X.%02X\",\"hw\":\"%X.%02X\","
               "\"sw_date\":\"%08X\",\"hw_date\":\"%08X\",\"visible\":%s}",
               r[113], r[112], r[115], r[114], dword(r + 0x74), hw >> 1, hw & 1 ? "true" : "false");
    }
    printf(",\"supply_raw\":%u,\"display_raw\":%u", r[2], r[3]);
    if (sample->len >= 72) printf(",\"mcu_crc_raw\":%u", dword(r + 0x44));
    eq100_source src = {.tick = sample->tick};
    if (eq100_merge_extended(&src, sample)) {
        const uint8_t *p = src.pkt10;
        printf(",\"page\":%u,\"drive_mode\":\"%c\",\"power_tenths_kw\":%d,"
               "\"lamp1\":%u,\"lamp2\":%u,\"body\":%u,\"adas60\":%u,\"adas64\":%u,"
               "\"fault_id\":%u,\"charge_page\":%u,\"adas_id\":%u,\"tpms_hex\":\"",
               src.page, p[59], (int)word(p+32)-1020,
               dword(p + 8), word(p+12), word(p+16),
               dword(p + 96), dword(p + 100),
               p[68], p[69], p[70]);
        for (unsigned i = 72; i < 80; ++i) printf("%02x", p[i]);
        printf("\"");
    }
    printf(",\"raw10_hex\":\"");
    for (unsigned i = 0; i < sample->len; ++i) printf("%02x", r[i]);
    printf("\"");
}

int main(int argc, char **argv) {
    bool extended = argc == 2 && !strcmp(argv[1], "--extended-fixture");
    bool fixture = extended || (argc == 2 && !strcmp(argv[1], "--fixture"));
    bool frames = argc == 2 && !strcmp(argv[1], "--frames");
    if (argc != 1 && !fixture && !frames) return 2;
    eq100_uart uart = {0};
    eq100_stream stream = {0};
    eq100_core sample;
    uint32_t tick = 0;
    int ch;
    while ((ch = getchar()) != EOF) {
        if (!fixture && uart.used == 0 && ch != 0x55) continue;
        if (!fixture) {
            struct timespec ts;
            if (clock_gettime(CLOCK_MONOTONIC, &ts)) return 1;
            tick = (uint32_t)(ts.tv_sec * 1000ULL + ts.tv_nsec / 1000000);
        }
        if (frames) {
            eq100_frame rx;
            if (!eq100_receive_frame(&uart, (uint8_t)ch, &rx)) continue;
            printf("{\"tick_ms\":%u,\"address\":\"%02x%02x\",\"id\":%u,\"payload_hex\":\"",
                   tick, rx.address[0], rx.address[1], rx.payload[0]);
            for (unsigned i = 0; i < rx.len; ++i) printf("%02x", rx.payload[i]);
            puts("\"}");
            if (fflush(stdout)) return 1;
            continue;
        }
        if (!eq100_receive(&uart, (uint8_t)ch, tick, &sample)) continue;
        if (fixture) {
            /* 人工时间和空白非核心字段仅用于本机字节对照，不连接车机。 */
            eq100_source src = {0};
            uint8_t frame[204];
            src.tick = sample.tick = ++tick;
            if (extended ? !eq100_merge_extended(&src, &sample)
                         : !eq100_merge_core(&src, &sample)) continue;
            size_t n = eq100_poll(&stream, &src, tick, false, frame);
            if (n && fwrite(frame, 1, n, stdout) != n) return 1;
        } else {
            printf("{\"tick_ms\":%u,\"identity_ok\":%s,\"speed_kmh\":%u,\"gear\":\"%c\","
                   "\"soc\":%u,\"range_raw\":%u,\"range_km\":", tick,
                   sample.identity_ok ? "true" : "false", sample.speed_kmh, sample.gear,
                   sample.soc, sample.range_raw);
            if (sample.range_visible) printf("%u", sample.range_raw);
            else printf("null");
            diagnostics(&sample);
            puts("}");
            if (fflush(stdout)) return 1;
        }
    }
    return ferror(stdin) || fflush(stdout) ? 1 : 0;
}
