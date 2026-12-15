/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
extern int global_bias;
extern int add_with_bias(int a, int b);

int main(void) {
    return add_with_bias(17, 20); /* 42 */
}
