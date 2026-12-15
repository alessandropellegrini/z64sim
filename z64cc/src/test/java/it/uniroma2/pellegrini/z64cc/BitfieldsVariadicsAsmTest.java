/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Bitfields, Variadic Functions (<stdarg.h>), and Inline Assembly Tests")
public class BitfieldsVariadicsAsmTest {

    // ---- Bitfields ----

    @Test
    public void testPackedSignedAndUnsignedBitfields() throws Exception {
        String c =
                "struct Reg {\n" +
                "    unsigned int mode : 3;\n" +
                "    signed   int delta : 5;\n" +
                "    unsigned int : 4;\n" +
                "    unsigned int enabled : 1;\n" +
                "};\n" +
                "_Static_assert(sizeof(struct Reg) == 4, \"bitfields should pack into 4 bytes\");\n" +
                "int main(void) {\n" +
                "    struct Reg r = { .mode = 5, .delta = -6, .enabled = 1 };\n" +
                "    r.mode += 2;          /* 7 */\n" +
                "    r.delta++;            /* -5 */\n" +
                "    int prev = r.mode--;  /* prev=7, mode=6 */\n" +
                "    return (int)r.mode + r.delta + (int)r.enabled + prev;\n" + // 6 + (-5) + 1 + 7 = 9
                "}\n";
        assertEquals(9L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testZeroWidthBitfieldForcesNewUnit() throws Exception {
        String c =
                "struct Split {\n" +
                "    unsigned int a : 4;\n" +
                "    unsigned int : 0;\n" +
                "    unsigned int b : 4;\n" +
                "};\n" +
                "_Static_assert(sizeof(struct Split) == 8, \"zero-width bitfield aligns to next int\");\n" +
                "struct Split gs = { .a = 11, .b = 9 };\n" +
                "int main(void) {\n" +
                "    return (int)(gs.a + gs.b);\n" + // 20
                "}\n";
        assertEquals(20L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testAddressOfBitfieldRejected() {
        String c =
                "struct B { unsigned int x : 3; };\n" +
                "int main(void) { struct B b; void *p = &b.x; return 0; }\n";
        assertThrows(CompileException.class, () -> Z64TestHelper.compileToAsm(c));
    }

    // ---- Variadic Functions (<stdarg.h>) ----

    @Test
    public void testVariadicRegistersAndStackSpill() throws Exception {
        String c =
                "#include <stdarg.h>\n" +
                "long sum_all(int count, ...) {\n" +
                "    va_list ap;\n" +
                "    va_start(ap, count);\n" +
                "    long total = 0;\n" +
                "    for (int i = 0; i < count; i++) {\n" +
                "        total += va_arg(ap, long);\n" +
                "    }\n" +
                "    va_end(ap);\n" +
                "    return total;\n" +
                "}\n" +
                "int main(void) {\n" +
                "    /* 10 variadic args -> 5 in regs (%rsi..%r9) + 5 on stack */\n" +
                "    return (int)sum_all(10, 1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);\n" + // 55
                "}\n";
        assertEquals(55L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testVaCopyAndHelperPassThrough() throws Exception {
        String c =
                "#include <stdarg.h>\n" +
                "int vsum(int n, va_list ap) {\n" +
                "    int s = 0;\n" +
                "    for (int i = 0; i < n; i++) s += va_arg(ap, int);\n" +
                "    return s;\n" +
                "}\n" +
                "int double_sum(int n, ...) {\n" +
                "    va_list ap1, ap2;\n" +
                "    va_start(ap1, n);\n" +
                "    va_copy(ap2, ap1);\n" +
                "    int a = vsum(n, ap1);\n" +
                "    int b = vsum(n, ap2);\n" +
                "    va_end(ap1);\n" +
                "    va_end(ap2);\n" +
                "    return a + b;\n" +
                "}\n" +
                "int main(void) {\n" +
                "    return double_sum(4, 5, 10, 15, 20);\n" + // (50) * 2 = 100
                "}\n";
        assertEquals(100L, Z64TestHelper.compileAndRun(c));
    }

    // ---- Inline Assembly ----

    @Test
    public void testBasicAndExtendedInlineAsm() throws Exception {
        String c =
                "#include <stdint.h>\n" +
                "int main(void) {\n" +
                "    asm(\"nop\");\n" +
                "    int64_t x = 15;\n" +
                "    int64_t y = 27;\n" +
                "    int64_t res = 0;\n" +
                "    __asm__ volatile(\n" +
                "        \"movq %1, %0\\n\"\n" +
                "        \"addq %2, %0\\n\"\n" +
                "        \"addq %3, %0\"\n" +
                "        : \"=r\"(res)\n" +
                "        : \"r\"(x), \"r\"(y), \"i\"(8)\n" +
                "        : \"cc\"\n" +
                "    );\n" +
                "    return (int)res;\n" + // 15 + 27 + 8 = 50
                "}\n";
        assertEquals(50L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testExtendedAsmReadWriteAndFixedRegisters() throws Exception {
        String c =
                "#include <stdint.h>\n" +
                "int main(void) {\n" +
                "    int64_t v = 10;\n" +
                "    int64_t shift = 2;\n" +
                "    asm volatile(\n" +
                "        \"shlq %%cl, %0\"\n" +
                "        : \"+a\"(v)\n" +
                "        : \"c\"(shift)\n" +
                "    );\n" +
                "    return (int)v;\n" + // 10 << 2 = 40
                "}\n";
        assertEquals(40L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testInlineAsmInsideIsrRespectsClobberTracking() {
        String c =
                "#include <z64.h>\n" +
                "Z64_ISR(2)\n" +
                "void my_isr(void) {\n" +
                "    asm volatile(\"movq $1, %r9\");\n" +
                "}\n" +
                "int main(void) { return 0; }\n";
        String asm = Z64TestHelper.compileToAsm(c);
        String drv = asm.substring(asm.indexOf(".driver 2"));
        assertTrue(drv.contains("pushq %r9"), "Expected clobbered %r9 to be saved:\n" + drv);
        assertTrue(drv.contains("popq %r9"), "Expected clobbered %r9 to be restored:\n" + drv);
        assertFalse(drv.contains("pushq %r10"), "Unclobbered %r10 should not be saved:\n" + drv);
    }

    // ---- Packed Structs ----

    @Test
    public void testPackedVsUnpackedStructs() throws Exception {
        String c =
                "#include <stddef.h>\n" +
                "#include <stdint.h>\n" +
                "struct Unpacked {\n" +
                "    char a;\n" +
                "    long b;\n" +
                "    short c;\n" +
                "};\n" +
                "struct __attribute__((packed)) PackedBefore {\n" +
                "    char a;\n" +
                "    long b;\n" +
                "    short c;\n" +
                "};\n" +
                "typedef struct {\n" +
                "    char a;\n" +
                "    int b;\n" +
                "} __attribute__((packed)) PackedAfter;\n" +
                "_Static_assert(sizeof(struct Unpacked) == 24, \"unpacked size\");\n" +
                "_Static_assert(offsetof(struct Unpacked, b) == 8, \"unpacked offset b\");\n" +
                "_Static_assert(sizeof(struct PackedBefore) == 11, \"packed size 1+8+2\");\n" +
                "_Static_assert(_Alignof(struct PackedBefore) == 1, \"packed align 1\");\n" +
                "_Static_assert(offsetof(struct PackedBefore, b) == 1, \"packed offset b\");\n" +
                "_Static_assert(offsetof(struct PackedBefore, c) == 9, \"packed offset c\");\n" +
                "_Static_assert(sizeof(PackedAfter) == 5, \"packed typedef size 1+4\");\n" +
                "_Static_assert(offsetof(PackedAfter, b) == 1, \"packed typedef offset b\");\n" +
                "int main(void) {\n" +
                "    struct PackedBefore p = { .a = 3, .b = 1000, .c = 25 };\n" +
                "    PackedAfter q = { .a = 7, .b = 42 };\n" +
                "    return (int)(p.a + p.b + p.c + q.a + q.b);\n" + // 3 + 1000 + 25 + 7 + 42 = 1077
                "}\n";
        assertEquals(1077L, Z64TestHelper.compileAndRun(c));
    }
}
