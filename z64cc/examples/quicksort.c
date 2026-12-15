/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
#include <stdint.h>

static void swap(int *a, int *b) {
    int tmp = *a;
    *a = *b;
    *b = tmp;
}

static int partition(int *arr, int lo, int hi) {
    int pivot = arr[hi];
    int i = lo - 1;
    for (int j = lo; j < hi; j++) {
        if (arr[j] <= pivot) {
            i++;
            swap(&arr[i], &arr[j]);
        }
    }
    swap(&arr[i + 1], &arr[hi]);
    return i + 1;
}

static void quicksort(int *arr, int lo, int hi) {
    if (lo < hi) {
        int p = partition(arr, lo, hi);
        quicksort(arr, lo, p - 1);
        quicksort(arr, p + 1, hi);
    }
}

int main(void) {
    int data[8] = {42, 7, 19, 3, 99, 1, 25, 13};
    quicksort(data, 0, 7);
    /* Verify sorted order: 1, 3, 7, 13, 19, 25, 42, 99 */
    for (int i = 0; i < 7; i++) {
        if (data[i] > data[i + 1]) {
            return -1;
        }
    }
    return data[0] + data[7]; /* 1 + 99 = 100 */
}
