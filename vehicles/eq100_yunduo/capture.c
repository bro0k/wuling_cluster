#define _POSIX_C_SOURCE 200809L
/* 只读标准输入。默认逐帧 JSONL，--fixture 仅生成离线测试向量。 */
#include "src/eq100_uart.h"
#include <stdio.h>
#include <string.h>
#include <time.h>

int main(int argc, char **argv) {
    bool fixture = argc == 2 && !strcmp(argv[1], "--fixture");
    if (argc != 1 && !fixture) return 2;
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
        if (!eq100_receive(&uart, (uint8_t)ch, tick, &sample)) continue;
        if (fixture) {
            /* 人工时间和空白非核心字段仅用于本机字节对照，不连接车机。 */
            eq100_source src = {0};
            uint8_t frame[204];
            src.tick = sample.tick = ++tick;
            if (!eq100_merge_core(&src, &sample)) continue;
            size_t n = eq100_poll(&stream, &src, tick, false, frame);
            if (n && fwrite(frame, 1, n, stdout) != n) return 1;
        } else {
            printf("{\"tick_ms\":%u,\"identity_ok\":%s,\"speed_kmh\":%u,\"gear\":\"%c\","
                   "\"soc\":%u,\"range_raw\":%u,\"range_km\":", tick,
                   sample.identity_ok ? "true" : "false", sample.speed_kmh, sample.gear,
                   sample.soc, sample.range_raw);
            if (sample.range_visible) printf("%u", sample.range_raw);
            else printf("null");
            puts("}");
            if (fflush(stdout)) return 1;
        }
    }
    return ferror(stdin) || fflush(stdout) ? 1 : 0;
}
