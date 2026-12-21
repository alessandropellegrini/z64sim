/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
#ifndef _Z64_STDIO_H
#define _Z64_STDIO_H

#include <stddef.h>
#include <stdarg.h>

#define EOF (-1)

/* Freestanding formatting */
int vsnprintf(char *buf, size_t size, const char *fmt, va_list ap);
int snprintf(char *buf, size_t size, const char *fmt, ...);

/* Hosted (syscall-backed) */
int putchar(int c);
int puts(const char *s);
int vprintf(const char *fmt, va_list ap);
int printf(const char *fmt, ...);
int getchar(void);

#endif
