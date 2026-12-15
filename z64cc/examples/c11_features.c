/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
#include <stdint.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdatomic.h>

_Static_assert(sizeof(void *) == 8, "z64 is a 64-bit LP64 architecture");
_Static_assert(_Alignof(int64_t) == 8, "64-bit alignment");

#define TYPE_TAG(x) _Generic((x), \
    int: 1,                       \
    long: 2,                      \
    char *: 3,                    \
    default: 0)

struct Packet {
    int kind;
    union {
        struct {
            int x;
            int y;
        };
        long raw;
    };
};

_Thread_local int tls_counter = 10;
_Atomic int shared_counter = 0;

int main(void) {
    struct Packet p = { .kind = 5, .x = 12, .y = 30 };
    atomic_store(&shared_counter, p.x + p.y);
    atomic_thread_fence(memory_order_seq_cst);
    int old = atomic_fetch_add(&shared_counter, tls_counter);

    int a = 0;
    long b = 0;
    char *s = "hi\n";
    int tags = TYPE_TAG(a) + TYPE_TAG(b) + TYPE_TAG(s); /* 1 + 2 + 3 = 6 */

    /* old = 42, shared_counter = 52, tags = 6 -> 100 */
    return old + atomic_load(&shared_counter) + tags;
}
