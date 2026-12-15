/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.frontend;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Built-in freestanding C11 and z64 target headers.
 */
public final class BuiltInHeaders {
    private static final Map<String, String> HEADERS;

    static {
        Map<String, String> map = new HashMap<>();

        map.put("stdint.h",
                "#ifndef _Z64_STDINT_H\n" +
                "#define _Z64_STDINT_H\n" +
                "typedef signed char        int8_t;\n" +
                "typedef unsigned char      uint8_t;\n" +
                "typedef short              int16_t;\n" +
                "typedef unsigned short     uint16_t;\n" +
                "typedef int                int32_t;\n" +
                "typedef unsigned int       uint32_t;\n" +
                "typedef long               int64_t;\n" +
                "typedef unsigned long      uint64_t;\n" +
                "typedef long               intptr_t;\n" +
                "typedef unsigned long      uintptr_t;\n" +
                "typedef long               intmax_t;\n" +
                "typedef unsigned long      uintmax_t;\n" +
                "#define INT8_MIN   (-128)\n" +
                "#define INT8_MAX   127\n" +
                "#define UINT8_MAX  255U\n" +
                "#define INT16_MIN  (-32768)\n" +
                "#define INT16_MAX  32767\n" +
                "#define UINT16_MAX 65535U\n" +
                "#define INT32_MIN  (-2147483647 - 1)\n" +
                "#define INT32_MAX  2147483647\n" +
                "#define UINT32_MAX 4294967295U\n" +
                "#define INT64_MIN  (-9223372036854775807L - 1)\n" +
                "#define INT64_MAX  9223372036854775807L\n" +
                "#define UINT64_MAX 18446744073709551615UL\n" +
                "#endif\n");

        map.put("stddef.h",
                "#ifndef _Z64_STDDEF_H\n" +
                "#define _Z64_STDDEF_H\n" +
                "typedef unsigned long size_t;\n" +
                "typedef long          ptrdiff_t;\n" +
                "typedef long          max_align_t;\n" +
                "#define NULL ((void *)0)\n" +
                "#define offsetof(type, member) ((size_t)&(((type *)0)->member))\n" +
                "#endif\n");

        map.put("stdbool.h",
                "#ifndef _Z64_STDBOOL_H\n" +
                "#define _Z64_STDBOOL_H\n" +
                "#define bool  _Bool\n" +
                "#define true  1\n" +
                "#define false 0\n" +
                "#define __bool_true_false_are_defined 1\n" +
                "#endif\n");

        map.put("limits.h",
                "#ifndef _Z64_LIMITS_H\n" +
                "#define _Z64_LIMITS_H\n" +
                "#define CHAR_BIT   8\n" +
                "#define SCHAR_MIN  (-128)\n" +
                "#define SCHAR_MAX  127\n" +
                "#define UCHAR_MAX  255\n" +
                "#define CHAR_MIN   SCHAR_MIN\n" +
                "#define CHAR_MAX   SCHAR_MAX\n" +
                "#define SHRT_MIN   (-32768)\n" +
                "#define SHRT_MAX   32767\n" +
                "#define USHRT_MAX  65535\n" +
                "#define INT_MIN    (-2147483647 - 1)\n" +
                "#define INT_MAX    2147483647\n" +
                "#define UINT_MAX   4294967295U\n" +
                "#define LONG_MIN   (-9223372036854775807L - 1)\n" +
                "#define LONG_MAX   9223372036854775807L\n" +
                "#define ULONG_MAX  18446744073709551615UL\n" +
                "#define LLONG_MIN  LONG_MIN\n" +
                "#define LLONG_MAX  LONG_MAX\n" +
                "#define ULLONG_MAX ULONG_MAX\n" +
                "#endif\n");

        map.put("stdalign.h",
                "#ifndef _Z64_STDALIGN_H\n" +
                "#define _Z64_STDALIGN_H\n" +
                "#define alignas _Alignas\n" +
                "#define alignof _Alignof\n" +
                "#define __alignas_is_defined 1\n" +
                "#define __alignof_is_defined 1\n" +
                "#endif\n");

        map.put("stdarg.h",
                "#ifndef _Z64_STDARG_H\n" +
                "#define _Z64_STDARG_H\n" +
                "typedef struct {\n" +
                "    long __gp_idx;\n" +
                "    long __rbp;\n" +
                "} va_list;\n" +
                "#define va_start(ap, last) __builtin_va_start(&(ap))\n" +
                "#define va_arg(ap, type)   __builtin_va_arg(ap, type)\n" +
                "#define va_end(ap)         ((void)0)\n" +
                "#define va_copy(dest, src) ((dest) = (src))\n" +
                "#endif\n");

        map.put("stdatomic.h",
                "#ifndef _Z64_STDATOMIC_H\n" +
                "#define _Z64_STDATOMIC_H\n" +
                "#include <stdint.h>\n" +
                "#include <stddef.h>\n" +
                "typedef enum {\n" +
                "    memory_order_relaxed,\n" +
                "    memory_order_consume,\n" +
                "    memory_order_acquire,\n" +
                "    memory_order_release,\n" +
                "    memory_order_acq_rel,\n" +
                "    memory_order_seq_cst\n" +
                "} memory_order;\n" +
                "typedef _Atomic _Bool          atomic_bool;\n" +
                "typedef _Atomic char           atomic_char;\n" +
                "typedef _Atomic signed char    atomic_schar;\n" +
                "typedef _Atomic unsigned char  atomic_uchar;\n" +
                "typedef _Atomic short          atomic_short;\n" +
                "typedef _Atomic unsigned short atomic_ushort;\n" +
                "typedef _Atomic int            atomic_int;\n" +
                "typedef _Atomic unsigned int   atomic_uint;\n" +
                "typedef _Atomic long           atomic_long;\n" +
                "typedef _Atomic unsigned long  atomic_ulong;\n" +
                "typedef _Atomic long long      atomic_llong;\n" +
                "typedef _Atomic unsigned long long atomic_ullong;\n" +
                "typedef _Atomic size_t         atomic_size_t;\n" +
                "typedef _Atomic intptr_t       atomic_intptr_t;\n" +
                "typedef _Atomic uintptr_t      atomic_uintptr_t;\n" +
                "typedef struct { _Atomic _Bool _val; } atomic_flag;\n" +
                "#define ATOMIC_FLAG_INIT { 0 }\n" +
                "#define ATOMIC_VAR_INIT(v) (v)\n" +
                "#define atomic_init(obj, val) (*(obj) = (val))\n" +
                "#define atomic_load(obj) (*(obj))\n" +
                "#define atomic_load_explicit(obj, mo) (*(obj))\n" +
                "#define atomic_store(obj, val) (*(obj) = (val))\n" +
                "#define atomic_store_explicit(obj, val, mo) (*(obj) = (val))\n" +
                "#define atomic_exchange(obj, val) __builtin_atomic_exchange((obj), (val))\n" +
                "#define atomic_exchange_explicit(obj, val, mo) __builtin_atomic_exchange((obj), (val))\n" +
                "#define atomic_fetch_add(obj, val) __builtin_atomic_fetch_add((obj), (val))\n" +
                "#define atomic_fetch_add_explicit(obj, val, mo) __builtin_atomic_fetch_add((obj), (val))\n" +
                "#define atomic_fetch_sub(obj, val) __builtin_atomic_fetch_sub((obj), (val))\n" +
                "#define atomic_fetch_sub_explicit(obj, val, mo) __builtin_atomic_fetch_sub((obj), (val))\n" +
                "#define atomic_fetch_or(obj, val) __builtin_atomic_fetch_or((obj), (val))\n" +
                "#define atomic_fetch_or_explicit(obj, val, mo) __builtin_atomic_fetch_or((obj), (val))\n" +
                "#define atomic_fetch_xor(obj, val) __builtin_atomic_fetch_xor((obj), (val))\n" +
                "#define atomic_fetch_xor_explicit(obj, val, mo) __builtin_atomic_fetch_xor((obj), (val))\n" +
                "#define atomic_fetch_and(obj, val) __builtin_atomic_fetch_and((obj), (val))\n" +
                "#define atomic_fetch_and_explicit(obj, val, mo) __builtin_atomic_fetch_and((obj), (val))\n" +
                "#define atomic_compare_exchange_strong(obj, exp, des) __builtin_atomic_cas((obj), (exp), (des))\n" +
                "#define atomic_compare_exchange_weak(obj, exp, des) __builtin_atomic_cas((obj), (exp), (des))\n" +
                "#define atomic_compare_exchange_strong_explicit(obj, exp, des, s, f) __builtin_atomic_cas((obj), (exp), (des))\n" +
                "#define atomic_compare_exchange_weak_explicit(obj, exp, des, s, f) __builtin_atomic_cas((obj), (exp), (des))\n" +
                "#define atomic_flag_test_and_set(obj) __builtin_atomic_exchange(&((obj)->_val), 1)\n" +
                "#define atomic_flag_test_and_set_explicit(obj, mo) __builtin_atomic_exchange(&((obj)->_val), 1)\n" +
                "#define atomic_flag_clear(obj) ((obj)->_val = 0)\n" +
                "#define atomic_flag_clear_explicit(obj, mo) ((obj)->_val = 0)\n" +
                "#define atomic_thread_fence(mo) ((void)0)\n" +
                "#define atomic_signal_fence(mo) ((void)0)\n" +
                "#define kill_dependency(y) (y)\n" +
                "#endif\n");

        map.put("threads.h",
                "#ifndef _Z64_THREADS_H\n" +
                "#define _Z64_THREADS_H\n" +
                "#define thread_local _Thread_local\n" +
                "typedef long thrd_t;\n" +
                "typedef long mtx_t;\n" +
                "typedef long cnd_t;\n" +
                "typedef long tss_t;\n" +
                "typedef long once_flag;\n" +
                "typedef int (*thrd_start_t)(void *);\n" +
                "enum { thrd_success = 0, thrd_nomem, thrd_timedout, thrd_busy, thrd_error };\n" +
                "enum { mtx_plain = 0, mtx_recursive = 1, mtx_timed = 2 };\n" +
                "#define ONCE_FLAG_INIT 0\n" +
                "int thrd_create(thrd_t *thr, thrd_start_t func, void *arg);\n" +
                "int thrd_join(thrd_t thr, int *res);\n" +
                "void thrd_exit(int res);\n" +
                "thrd_t thrd_current(void);\n" +
                "void thrd_yield(void);\n" +
                "int mtx_init(mtx_t *mtx, int type);\n" +
                "int mtx_lock(mtx_t *mtx);\n" +
                "int mtx_unlock(mtx_t *mtx);\n" +
                "void mtx_destroy(mtx_t *mtx);\n" +
                "int cnd_init(cnd_t *cond);\n" +
                "int cnd_wait(cnd_t *cond, mtx_t *mtx);\n" +
                "int cnd_signal(cnd_t *cond);\n" +
                "int cnd_broadcast(cnd_t *cond);\n" +
                "void cnd_destroy(cnd_t *cond);\n" +
                "void call_once(once_flag *flag, void (*func)(void));\n" +
                "#endif\n");

        map.put("z64.h",
                "#ifndef _Z64_H\n" +
                "#define _Z64_H\n" +
                "#include <stdint.h>\n" +
                "#define Z64_ISR(ivn) __attribute__((interrupt(ivn)))\n" +
                "#define inb(port)        __builtin_inb(port)\n" +
                "#define inw(port)        __builtin_inw(port)\n" +
                "#define inl(port)        __builtin_inl(port)\n" +
                "#define inq(port)        __builtin_inq(port)\n" +
                "#define outb(port, val)  __builtin_outb((port), (val))\n" +
                "#define outw(port, val)  __builtin_outw((port), (val))\n" +
                "#define outl(port, val)  __builtin_outl((port), (val))\n" +
                "#define outq(port, val)  __builtin_outq((port), (val))\n" +
                "#define hlt()            __builtin_hlt()\n" +
                "#define cli()            __builtin_cli()\n" +
                "#define sti()            __builtin_sti()\n" +
                "#define soft_int(ivn)    __builtin_int(ivn)\n" +
                "#endif\n");

        HEADERS = Collections.unmodifiableMap(map);
    }

    private BuiltInHeaders() {
    }

    public static String get(String name) {
        return HEADERS.get(name);
    }
}
