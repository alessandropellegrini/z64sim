/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
#ifndef _Z64_SYSCALL_H
#define _Z64_SYSCALL_H

#include <stdint.h>

/*
 * z64 Syscall ABI (software interrupt 0x80 / IVN 128):
 *   %rax = syscall number (on entry) / return value (on exit)
 *   %rdi = arg1, %rsi = arg2, %rdx = arg3
 */
#define Z64_SYSCALL_IVN 128

#define SYS_EXIT   1
#define SYS_READ   2
#define SYS_WRITE  3
#define SYS_BRK    4
#define SYS_YIELD  5

#define STDIN_FD   0
#define STDOUT_FD  1
#define STDERR_FD  2

#ifdef Z64_SYSCALL_DIRECT_CALL
/*
 * Direct-call syscall hook for testing hosted libc in z64sim
 * (until software `int $imm` dispatch is implemented in the simulator).
 */
extern int64_t __z64_syscall_dispatch(int64_t nr, int64_t a1, int64_t a2, int64_t a3);

static inline int64_t z64_syscall0(int64_t nr) {
    return __z64_syscall_dispatch(nr, 0, 0, 0);
}
static inline int64_t z64_syscall1(int64_t nr, int64_t a1) {
    return __z64_syscall_dispatch(nr, a1, 0, 0);
}
static inline int64_t z64_syscall2(int64_t nr, int64_t a1, int64_t a2) {
    return __z64_syscall_dispatch(nr, a1, a2, 0);
}
static inline int64_t z64_syscall3(int64_t nr, int64_t a1, int64_t a2, int64_t a3) {
    return __z64_syscall_dispatch(nr, a1, a2, a3);
}
#else
static inline int64_t z64_syscall0(int64_t nr) {
    int64_t ret = nr;
    __asm__ volatile(
        "int $128"
        : "+a"(ret)
    );
    return ret;
}

static inline int64_t z64_syscall1(int64_t nr, int64_t a1) {
    int64_t ret = nr;
    __asm__ volatile(
        "int $128"
        : "+a"(ret)
        : "D"(a1)
    );
    return ret;
}

static inline int64_t z64_syscall2(int64_t nr, int64_t a1, int64_t a2) {
    int64_t ret = nr;
    __asm__ volatile(
        "int $128"
        : "+a"(ret)
        : "D"(a1), "S"(a2)
    );
    return ret;
}

static inline int64_t z64_syscall3(int64_t nr, int64_t a1, int64_t a2, int64_t a3) {
    int64_t ret = nr;
    __asm__ volatile(
        "int $128"
        : "+a"(ret)
        : "D"(a1), "S"(a2), "d"(a3)
    );
    return ret;
}
#endif

#endif
