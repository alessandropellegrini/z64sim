/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <z64/syscall.h>

struct BlockHeader {
    size_t size;
    int free;
    struct BlockHeader *next;
};

static struct BlockHeader *heap_head = NULL;

static size_t align8(size_t n) {
    return (n + 7UL) & ~7UL;
}

void *malloc(size_t size) {
    if (size == 0) {
        return NULL;
    }
    size = align8(size);

    /* First-fit search in existing free list */
    struct BlockHeader *prev = NULL;
    struct BlockHeader *cur = heap_head;
    while (cur != NULL) {
        if (cur->free && cur->size >= size) {
            cur->free = 0;
            return (void *)(cur + 1);
        }
        prev = cur;
        cur = cur->next;
    }

    /* Request more memory from kernel via SYS_BRK */
    size_t total = sizeof(struct BlockHeader) + size;
    int64_t cur_brk = z64_syscall1(SYS_BRK, 0);
    if (cur_brk <= 0) {
        return NULL;
    }
    int64_t new_brk = z64_syscall1(SYS_BRK, cur_brk + (int64_t)total);
    if (new_brk < cur_brk + (int64_t)total) {
        return NULL;
    }

    struct BlockHeader *blk = (struct BlockHeader *)cur_brk;
    blk->size = size;
    blk->free = 0;
    blk->next = NULL;

    if (prev == NULL) {
        heap_head = blk;
    } else {
        prev->next = blk;
    }
    return (void *)(blk + 1);
}

void free(void *ptr) {
    if (ptr == NULL) {
        return;
    }
    struct BlockHeader *blk = ((struct BlockHeader *)ptr) - 1;
    blk->free = 1;

    /* Coalesce adjacent free blocks */
    struct BlockHeader *cur = heap_head;
    while (cur != NULL && cur->next != NULL) {
        if (cur->free && cur->next->free) {
            uint8_t *end_of_cur = (uint8_t *)(cur + 1) + cur->size;
            if (end_of_cur == (uint8_t *)cur->next) {
                cur->size += sizeof(struct BlockHeader) + cur->next->size;
                cur->next = cur->next->next;
                continue;
            }
        }
        cur = cur->next;
    }
}

void *calloc(size_t nmemb, size_t size) {
    size_t total = nmemb * size;
    void *p = malloc(total);
    if (p != NULL) {
        memset(p, 0, total);
    }
    return p;
}

void *realloc(void *ptr, size_t size) {
    if (ptr == NULL) {
        return malloc(size);
    }
    if (size == 0) {
        free(ptr);
        return NULL;
    }
    struct BlockHeader *blk = ((struct BlockHeader *)ptr) - 1;
    if (blk->size >= size) {
        return ptr;
    }
    void *np = malloc(size);
    if (np == NULL) {
        return NULL;
    }
    memcpy(np, ptr, blk->size);
    free(ptr);
    return np;
}
