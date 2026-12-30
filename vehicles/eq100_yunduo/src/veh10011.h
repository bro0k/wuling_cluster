#ifndef EQ100_VEH10011_H
#define EQ100_VEH10011_H
#include "eq100_uart.h"
#include <stdatomic.h>

#define EQ100_PORT 10011
#define EQ100_PERIOD_MS 50u
#define EQ100_LOSS_MS 1500u

/* 单生产者（UART 接收任务）、单消费者（veh10011）。中间槽由原子交换移交。 */
typedef struct {
    eq100_source source;
    uint32_t generation;
    bool valid;
} eq100_update;

typedef struct {
    eq100_uart uart;
    uint32_t generation, last_rx;
    bool seen;
    unsigned writer, reader;
    atomic_uint middle;
    eq100_update slots[3];
} eq100_feed;

void eq100_feed_init(eq100_feed *feed);
/* 仅在 CRC 正确后调用，包含消息号。源断开时传 NULL, 0。 */
void eq100_ingest(eq100_feed *feed, const uint8_t *payload, size_t len, uint32_t tick);

/* 由 q100_port.inc 提供。接收回调须使用同一生产者任务。 */
eq100_feed *eq100_prepare_feed(void);
bool eq100_start_feed(eq100_feed *feed);
eq100_feed *eq100_start_10011(void);
void eq100_on_oem_frame(eq100_feed *feed, const uint8_t *payload, size_t len);

typedef struct {
    int32_t socket;
    void *set;
} eq100_link;

/* 独立连接。connect_host 成功返回 true，失败时端口层自行释放资源。
 * pull 非阻塞，负数为断开，正数为按需请求。write 返回实际字节数。 */
typedef struct {
    uint32_t (*now)(void);
    bool (*connect_host)(eq100_link *link, uint16_t port);
    int (*pull)(eq100_link *link);
    int (*write)(eq100_link *link, const uint8_t *data, unsigned length);
    void (*close)(eq100_link *link);
    bool (*delay)(unsigned ms);
} eq100_transport;

void eq100_veh10011_task(eq100_feed *feed, const eq100_transport *io);
#endif
