#ifndef EQ100_UART_H
#define EQ100_UART_H
#include "eq100_xg10.h"

/* 每个只读接收流单独清零初始化。切换设备或断线时重置整个结构。 */
typedef struct {
    uint8_t bytes[135]; /* 55 + 两字节地址 + 长度 + 最多 129 字节 + CRC16 */
    size_t used;
    bool identity_ok;
} eq100_uart;

typedef struct {
    uint32_t tick;
    uint16_t speed_kmh, range_raw;
    uint8_t gear, soc;
    bool range_visible, identity_ok;
    uint8_t raw[124], len; /* 仅本次 0x10，不跨包补齐 */
} eq100_core;

typedef struct {
    uint8_t address[2], len, payload[129];
} eq100_frame;

/* 诊断入口，返回所有通过 CRC 的帧。与 eq100_receive 二选一。 */
bool eq100_receive_frame(eq100_uart *uart, uint8_t byte, eq100_frame *out);

/* 每收到一个字节调用一次，tick 为接收时间。仅在新的有效 0x10 到达时返回 true。 */
bool eq100_receive(eq100_uart *uart, uint8_t byte, uint32_t tick, eq100_core *out);

/* 原车已完成 CRC 校验的载荷入口，首字节是消息号。 */
bool eq100_payload(eq100_uart *uart, const uint8_t *data, size_t len,
                   uint32_t tick, eq100_core *out);

/* 仅更新四项及版本号，调用方负责其余字段及同周期完整性。 */
bool eq100_merge_core(eq100_source *dst, const eq100_core *core);
/* 仅覆盖已确认字段，失败时不修改 dst。不能证明调用方其它字段有效。 */
bool eq100_merge_extended(eq100_source *dst, const eq100_core *core);
#endif
