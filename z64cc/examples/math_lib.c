/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
int global_bias = 5;

int add_with_bias(int a, int b) {
    return a + b + global_bias;
}
