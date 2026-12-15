/*
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
#include <z64.h>
#include <stdint.h>

#define KBD_IRQ     0x20
#define KBD_DATA    0x21
#define TERM_STATUS 0x30
#define TERM_DATA   0x31

volatile uint8_t new_char = 0;

Z64_ISR(1)
void kbd_isr(void) {
    uint8_t c = inb(KBD_DATA);
    new_char = c;
    outb(KBD_IRQ, c);
}

int main(void) {
    sti();
    while (1) {
        while (new_char == 0) {
        }
        uint8_t c = new_char;
        new_char = 0;
        outb(TERM_DATA, c);
        outb(TERM_STATUS, c);
    }
    return 0;
}
