/* 与上游 -ffreestanding -fno-builtin -nostdlib 链接方式配套。
 * 已有 libc 的系统不需要此文件。 */
#include "eq100_memory.h"
#if !__STDC_HOSTED__
#include <stdint.h>
void *memcpy(void *dst, const void *src, size_t n) {
    unsigned char *d = dst;
    const unsigned char *s = src;
    for (size_t i = 0; i < n; ++i) d[i] = s[i];
    return dst;
}

void *memmove(void *dst, const void *src, size_t n) {
    unsigned char *d = dst;
    const unsigned char *s = src;
    if ((uintptr_t)dst <= (uintptr_t)src) {
        for (size_t i = 0; i < n; ++i) d[i] = s[i];
        return dst;
    }
    while (n) {
        --n;
        d[n] = s[n];
    }
    return dst;
}

void *memset(void *dst, int value, size_t n) {
    unsigned char *d = dst;
    for (size_t i = 0; i < n; ++i) d[i] = (unsigned char)value;
    return dst;
}

int memcmp(const void *a, const void *b, size_t n) {
    const unsigned char *x = a, *y = b;
    for (size_t i = 0; i < n; ++i)
        if (x[i] != y[i]) return x[i] - y[i];
    return 0;
}
#endif
