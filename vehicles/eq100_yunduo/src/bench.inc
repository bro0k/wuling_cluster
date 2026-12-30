/* 仅由软件台架调用。输入缓冲区、原厂缓存和发送任务共享同一 ARM 地址空间。
 * 原厂复制函数地址由测试环境传入，保留其返回值及复制语义。 */
static eq100_feed *bench_feed;

eq100_feed *bench_prepare(void) {
    bench_feed = eq100_prepare_feed();
    return bench_feed;
}

typedef void *(*bench_copy_fn)(void *, const void *, size_t);
void *bench_copy(void *dst, const uint8_t *src, unsigned len, bench_copy_fn copy) {
    void *result = copy(dst, src, len);
    eq100_on_oem_frame(bench_feed, dst, len);
    return result;
}
