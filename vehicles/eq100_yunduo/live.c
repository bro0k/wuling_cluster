#define _POSIX_C_SOURCE 200809L
/* 独立的被动 UART 管道到 XG10 TCP 客户端。默认仅回环。 */
#include "src/veh10011.h"
#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <time.h>
#include <unistd.h>

static eq100_feed feed;
static atomic_bool stop;
static struct sockaddr_in host = {.sin_family = AF_INET};


static uint32_t now_ms(void) {
    struct timespec t;
    if (clock_gettime(CLOCK_MONOTONIC, &t)) abort();
    return (uint32_t)(t.tv_sec * 1000ULL + t.tv_nsec / 1000000);
}

static bool connect_host(eq100_link *link, uint16_t port) {
    if (!host.sin_port) host.sin_port = htons(port);
    int fd = link->socket = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return false;
    if (fcntl(fd, F_SETFL, O_NONBLOCK) == 0) {
        if (connect(fd, (struct sockaddr *)&host, sizeof(host)) == 0) return true;
        struct pollfd p = {.fd = fd, .events = POLLOUT};
        int error;
        socklen_t len = sizeof(error);
        if (errno == EINPROGRESS && poll(&p, 1, 500) > 0 && (p.revents & POLLOUT) &&
            !getsockopt(fd, SOL_SOCKET, SO_ERROR, &error, &len) && !error) return true;
    }
    close(fd);
    return false;
}

static int pull(eq100_link *link) {
    uint8_t buf[32];
    ssize_t n = recv(link->socket, buf, sizeof(buf), 0);
    if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) return 0;
    return n > 0 ? 1 : -1;
}

static int send_bytes(eq100_link *link, const uint8_t *p, unsigned n) {
    return (int)send(link->socket, p, n, 0);
}

static void disconnect(eq100_link *link) { close(link->socket); }

static bool delay_ms(unsigned ms) {
    struct timespec t = {.tv_sec = ms/1000, .tv_nsec = (ms%1000)*1000000L};
    while (nanosleep(&t, &t) && errno == EINTR) {}
    return !atomic_load(&stop);
}

static void *worker(void *unused) {
    (void)unused;
    const eq100_transport io = {now_ms, connect_host, pull, send_bytes, disconnect, delay_ms};
    eq100_veh10011_task(&feed, &io);
    return NULL;
}

int main(int argc, char **argv) {
    if (argc > 3 || inet_pton(AF_INET, argc > 1 ? argv[1] : "127.0.0.1", &host.sin_addr) != 1)
        return 2;
    if (argc == 3) {
        char *end;
        long port = strtol(argv[2], &end, 10);
        if (*end || port < 1 || port > 65535) return 2;
        host.sin_port = htons((uint16_t)port);
    }
    signal(SIGPIPE, SIG_IGN);
    eq100_feed_init(&feed);
    pthread_t task;
    if (pthread_create(&task, NULL, worker, NULL)) return 1;
    eq100_uart rx = {0};
    eq100_frame frame;
    uint8_t buf[512];
    ssize_t n;
    uint32_t last = now_ms();
    for (;;) {
        n = read(STDIN_FILENO, buf, sizeof(buf));
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) break;
        uint32_t now = now_ms();
        if (now - last >= EQ100_LOSS_MS) rx.used = 0;
        last = now;
        for (ssize_t i = 0; i < n; ++i)
            if (eq100_receive_frame(&rx, buf[i], &frame))
                eq100_ingest(&feed, frame.payload, frame.len, now);
    }
    atomic_store(&stop, true);
    pthread_join(task, NULL);
    return n < 0;
}
