/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <z64/syscall.h>

int putchar(int c) {
    char ch = (char)c;
    int64_t r = z64_syscall3(SYS_WRITE, STDOUT_FD, (int64_t)&ch, 1);
    return r < 0 ? EOF : (unsigned char)ch;
}

int puts(const char *s) {
    size_t len = strlen(s);
    if (len > 0) {
        if (z64_syscall3(SYS_WRITE, STDOUT_FD, (int64_t)s, (int64_t)len) < 0) {
            return EOF;
        }
    }
    return putchar('\n') == EOF ? EOF : 0;
}

int vprintf(const char *fmt, va_list ap) {
    char buf[256];
    int n = vsnprintf(buf, sizeof(buf), fmt, ap);
    if (n > 0) {
        size_t to_write = (size_t)n < sizeof(buf) ? (size_t)n : (sizeof(buf) - 1);
        z64_syscall3(SYS_WRITE, STDOUT_FD, (int64_t)buf, (int64_t)to_write);
    }
    return n;
}

int printf(const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    int n = vprintf(fmt, ap);
    va_end(ap);
    return n;
}

int getchar(void) {
    char ch = 0;
    int64_t r = z64_syscall3(SYS_READ, STDIN_FD, (int64_t)&ch, 1);
    return r <= 0 ? EOF : (unsigned char)ch;
}

void exit(int status) {
    z64_syscall1(SYS_EXIT, (int64_t)status);
    while (1) {
        __asm__ volatile("hlt");
    }
}
