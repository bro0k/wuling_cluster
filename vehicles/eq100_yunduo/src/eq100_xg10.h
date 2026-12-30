#ifndef EQ100_XG10_H
#define EQ100_XG10_H
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

/* 输入必须是同一采样周期内已转换成 XG10 的数据，tick 为采集时刻（毫秒）。 */
typedef struct {
    uint32_t tick;
    uint8_t gate, page, mode;
    uint8_t pkt10[112], pkt11[56];
} eq100_source;

typedef struct {
    eq100_source previous;
    uint32_t sent_at, seq, changes;
    bool initialized, live; /* 实时连接按上游首帧 07、变化从 0 起计 */
} eq100_stream;

size_t eq100_size(void);
/* 每条新连接使用清零的 stream。返回完整帧字节数或 0。发送失败需断开并重建。 */
int eq100_poll(eq100_stream *stream, const eq100_source *src, uint32_t now,
               bool requested, uint8_t out[204]);
/* 仅供遥测阶段，未开启视频会话。 */
int eq100_hello(uint32_t seq, uint32_t now, int anim_done, bool vehicle_enabled,
                uint8_t out[76]);
#endif
