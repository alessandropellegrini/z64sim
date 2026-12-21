/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
#include <string.h>
#include <stdint.h>

void *memcpy(void *dst, const void *src, size_t n) {
    size_t qwords = n >> 3;
    size_t rem = n & 7UL;
    if (qwords > 0) {
        __asm__ volatile("movsq" : : "D"(dst), "S"(src), "c"(qwords) : "memory");
    }
    if (rem > 0) {
        uint8_t *d = (uint8_t *)dst + (qwords << 3);
        const uint8_t *s = (const uint8_t *)src + (qwords << 3);
        __asm__ volatile("movsb" : : "D"(d), "S"(s), "c"(rem) : "memory");
    }
    return dst;
}

void *memmove(void *dst, const void *src, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    if (d < s) {
        for (size_t i = 0; i < n; i++) {
            d[i] = s[i];
        }
    } else if (d > s) {
        for (size_t i = n; i > 0; i--) {
            d[i - 1] = s[i - 1];
        }
    }
    return dst;
}

void *memset(void *dst, int c, size_t n) {
    size_t qwords = n >> 3;
    size_t rem = n & 7UL;
    uint64_t byte_val = (uint64_t)(uint8_t)c;
    if (qwords > 0) {
        uint64_t pat = byte_val;
        pat |= pat << 8;
        pat |= pat << 16;
        pat |= pat << 32;
        __asm__ volatile("stosq" : : "D"(dst), "a"(pat), "c"(qwords) : "memory");
    }
    if (rem > 0) {
        uint8_t *d = (uint8_t *)dst + (qwords << 3);
        __asm__ volatile("stosb" : : "D"(d), "a"(byte_val), "c"(rem) : "memory");
    }
    return dst;
}

int memcmp(const void *a, const void *b, size_t n) {
    const uint8_t *pa = (const uint8_t *)a;
    const uint8_t *pb = (const uint8_t *)b;
    for (size_t i = 0; i < n; i++) {
        if (pa[i] != pb[i]) {
            return (int)pa[i] - (int)pb[i];
        }
    }
    return 0;
}

size_t strlen(const char *s) {
    size_t n = 0;
    while (s[n] != '\0') {
        n++;
    }
    return n;
}

int strcmp(const char *a, const char *b) {
    while (*a != '\0' && *a == *b) {
        a++;
        b++;
    }
    return (int)(unsigned char)(*a) - (int)(unsigned char)(*b);
}

int strncmp(const char *a, const char *b, size_t n) {
    for (size_t i = 0; i < n; i++) {
        unsigned char ca = (unsigned char)a[i];
        unsigned char cb = (unsigned char)b[i];
        if (ca != cb || ca == '\0') {
            return (int)ca - (int)cb;
        }
    }
    return 0;
}

char *strcpy(char *dst, const char *src) {
    char *p = dst;
    while ((*p++ = *src++) != '\0') {
    }
    return dst;
}

char *strncpy(char *dst, const char *src, size_t n) {
    size_t i = 0;
    for (; i < n && src[i] != '\0'; i++) {
        dst[i] = src[i];
    }
    for (; i < n; i++) {
        dst[i] = '\0';
    }
    return dst;
}

char *strchr(const char *s, int c) {
    char target = (char)c;
    while (1) {
        if (*s == target) {
            return (char *)s;
        }
        if (*s == '\0') {
            return NULL;
        }
        s++;
    }
}
