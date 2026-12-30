/* 在已提供 Q100 FN_* 与 FR_* 定义的仪表源文件中包含一次。
 * 仅使用原有 NCM 主机连接，不能沿用 F410S 的 ROM 地址或 UART 缓存偏移。 */
#include "veh10011.h"

static void q100_close(eq100_link *l) {
    if (l->set) {
        FN_FR_FD_CLR(l->socket, l->set, FR_EV_READ | FR_EV_EXCEPT);
        FN_FR_DELETE_SET(l->set);
        l->set = NULL;
    }
    FN_FR_CLOSE(l->socket);
}

static bool q100_connect(eq100_link *l, uint16_t port) {
    l->socket = FN_FR_SOCKET(FR_AF_INET, FR_SOCK_STREAM, FR_IPPROTO_TCP);
    if (!l->socket || l->socket == -1) return false;
    FN_NCM_CFG_SOCK(l->socket);
    uint32_t timeout = 50;
    if (FN_NCM_CONNECT_HOST(l->socket, port) != 0 ||
        FN_FR_SETSOCKOPT(l->socket, 0, FR_SO_SNDTIMEO, &timeout, sizeof(timeout)) != 0 ||
        FN_FR_SETSOCKOPT(l->socket, 0, FR_SO_RCVTIMEO, &timeout, sizeof(timeout)) != 0 ||
        !(l->set = FN_FR_CREATE_SET())) {
        FN_FR_CLOSE(l->socket);
        return false;
    }
    FN_FR_FD_SET(l->socket, l->set, FR_EV_READ | FR_EV_EXCEPT);
    return true;
}

static int q100_pull(eq100_link *l) {
    int32_t ev = FN_FR_SELECT(l->set, 0);
    if (ev <= 0) return ev;
    uint32_t bits = FN_FR_FD_ISSET(l->socket, l->set);
    if (bits & FR_EV_EXCEPT) return -1;
    if (!(bits & FR_EV_READ)) return 0;
    uint8_t buf[32];
    return FN_FR_RECV(l->socket, buf, sizeof(buf), 0) > 0 ? 1 : -1;
}

static int q100_write(eq100_link *l, const uint8_t *data, unsigned n) {
    return FN_FR_SEND(l->socket, data, n, 0);
}

static bool q100_delay(unsigned ms) {
    FN_VTASK_DELAY(ms);
    return true;
}

static void veh10011_task(void *arg) {
    const eq100_transport io = {FN_XTASK_GET_TICKS, q100_connect, q100_pull,
                                q100_write, q100_close, q100_delay};
    FN_VTASK_DELAY(2500);
    eq100_veh10011_task(arg, &io);
}

/* UART 接收前准备。网络尚未启动也能记录首个版本帧。 */
eq100_feed *eq100_prepare_feed(void) {
    eq100_feed *f = FN_PVPORT_MALLOC(sizeof(*f));
    if (!f) return NULL;
    eq100_feed_init(f);
    return f;
}

/* 发布给 UART 后句柄由接收任务持有，创建网络任务失败也不能释放。 */
bool eq100_start_feed(eq100_feed *f) {
    return f && FN_XTASK_CREATE(veh10011_task, "veh10011", 1024, f, 2, NULL) == 1;
}

/* 兼容原一次性启动入口，失败时句柄尚未发布。 */
eq100_feed *eq100_start_10011(void) {
    eq100_feed *f = eq100_prepare_feed();
    if (!f) return NULL;
    if (!eq100_start_feed(f)) {
        FN_VPORT_FREE(f);
        return NULL;
    }
    return f;
}

void eq100_on_oem_frame(eq100_feed *f, const uint8_t *payload, size_t len) {
    if (f) eq100_ingest(f, payload, len, FN_XTASK_GET_TICKS());
}
