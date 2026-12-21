/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
#include <stdio.h>
#include <stdint.h>

static void emit_char(char *buf, size_t size, size_t *pos, char c) {
    if (*pos + 1 < size) {
        buf[*pos] = c;
    }
    (*pos)++;
}

static void emit_str(char *buf, size_t size, size_t *pos, const char *s) {
    if (s == NULL) {
        s = "(null)";
    }
    while (*s != '\0') {
        emit_char(buf, size, pos, *s++);
    }
}

static void emit_uint(char *buf, size_t size, size_t *pos, uint64_t v, unsigned int base, int upper) {
    const char *digits = upper ? "0123456789ABCDEF" : "0123456789abcdef";
    char tmp[24];
    int n = 0;
    if (v == 0) {
        tmp[n++] = '0';
    } else {
        while (v != 0) {
            tmp[n++] = digits[v % base];
            v /= base;
        }
    }
    while (n > 0) {
        emit_char(buf, size, pos, tmp[--n]);
    }
}

int vsnprintf(char *buf, size_t size, const char *fmt, va_list ap) {
    size_t pos = 0;
    for (size_t i = 0; fmt[i] != '\0'; i++) {
        if (fmt[i] != '%') {
            emit_char(buf, size, &pos, fmt[i]);
            continue;
        }
        i++;
        if (fmt[i] == '\0') break;
        if (fmt[i] == '%') {
            emit_char(buf, size, &pos, '%');
            continue;
        }
        int is_long = 0;
        if (fmt[i] == 'l') {
            is_long = 1;
            i++;
            if (fmt[i] == 'l') i++;
        }
        char spec = fmt[i];
        if (spec == 'd' || spec == 'i') {
            int64_t v = is_long ? va_arg(ap, long) : (int64_t)va_arg(ap, int);
            if (v < 0) {
                emit_char(buf, size, &pos, '-');
                emit_uint(buf, size, &pos, (uint64_t)(-v), 10, 0);
            } else {
                emit_uint(buf, size, &pos, (uint64_t)v, 10, 0);
            }
        } else if (spec == 'u') {
            uint64_t v = is_long ? va_arg(ap, unsigned long) : (uint64_t)va_arg(ap, unsigned int);
            emit_uint(buf, size, &pos, v, 10, 0);
        } else if (spec == 'x' || spec == 'X') {
            uint64_t v = is_long ? va_arg(ap, unsigned long) : (uint64_t)va_arg(ap, unsigned int);
            emit_uint(buf, size, &pos, v, 16, spec == 'X');
        } else if (spec == 'p') {
            uint64_t v = (uint64_t)va_arg(ap, void *);
            emit_str(buf, size, &pos, "0x");
            emit_uint(buf, size, &pos, v, 16, 0);
        } else if (spec == 's') {
            const char *s = va_arg(ap, const char *);
            emit_str(buf, size, &pos, s);
        } else if (spec == 'c') {
            int c = va_arg(ap, int);
            emit_char(buf, size, &pos, (char)c);
        } else {
            emit_char(buf, size, &pos, '%');
            emit_char(buf, size, &pos, spec);
        }
    }
    if (size > 0) {
        size_t nul = pos < size ? pos : (size - 1);
        buf[nul] = '\0';
    }
    return (int)pos;
}

int snprintf(char *buf, size_t size, const char *fmt, ...) {
    va_list ap;
    va_start(ap, fmt);
    int r = vsnprintf(buf, size, fmt, ap);
    va_end(ap);
    return r;
}
