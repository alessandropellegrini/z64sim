/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Arithmetic, Shifts, Signed/Unsigned Types Tests")
public class ArithmeticAndTypesTest {

    @Test
    public void testBasicArithmeticAndPrecedence() throws Exception {
        String c =
                "int main(void) {\n" +
                "    int a = 10, b = 3;\n" +
                "    return (a + b * 4) - (a / b) + (a % b);\n" + // 22 - 3 + 1 = 20
                "}\n";
        assertEquals(20L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testSignedAndUnsignedDivision() throws Exception {
        String c =
                "#include <stdint.h>\n" +
                "int main(void) {\n" +
                "    int64_t a = -47;\n" +
                "    int64_t b = 5;\n" +
                "    int64_t q = a / b;   /* -9 */\n" +
                "    int64_t r = a % b;   /* -2 */\n" +
                "    return (int)(q * 10 + r); /* -92 */\n" +
                "}\n";
        assertEquals(-92L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testConstantAndVariableShiftsWithCl() throws Exception {
        String c =
                "#include <stdint.h>\n" +
                "int main(void) {\n" +
                "    int64_t x = 3;\n" +
                "    int n = 4;\n" +
                "    int64_t a = x << n;       /* 48 (uses %cl) */\n" +
                "    int64_t b = a >> 2;       /* 12 (immediate) */\n" +
                "    int64_t neg = -64;\n" +
                "    int k = 3;\n" +
                "    int64_t s = neg >> k;     /* -8 (arithmetic right shift via %cl) */\n" +
                "    return (int)(a + b + s);  /* 48 + 12 - 8 = 52 */\n" +
                "}\n";
        String asm = Z64TestHelper.compileToAsm(c);
        assertTrue(asm.contains("%cl"), "Expected native %cl shift instruction in:\n" + asm);
        assertEquals(52L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testBitwiseAndCompoundAssignments() throws Exception {
        String c =
                "int main(void) {\n" +
                "    unsigned int x = 0xF0;\n" +
                "    x |= 0x05;\n" +
                "    x &= 0x55;\n" +
                "    x ^= 0xFF;\n" +
                "    return (int)(x & 0xFF);\n" + // (0xF5 & 0x55) = 0x55, ^ 0xFF = 0xAA = 170
                "}\n";
        assertEquals(170L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testSub64SignAndZeroExtension() throws Exception {
        String c =
                "#include <stdint.h>\n" +
                "int main(void) {\n" +
                "    int8_t  sc = -10;\n" +
                "    uint8_t uc = 250;\n" +
                "    int16_t ss = -100;\n" +
                "    uint16_t us = 65000;\n" +
                "    return (int)sc + (int)uc + (int)ss + (int)(us - 64900);\n" + // -10 + 250 - 100 + 100 = 240
                "}\n";
        assertEquals(240L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testUnsigned64Comparison() throws Exception {
        String c =
                "#include <stdint.h>\n" +
                "int main(void) {\n" +
                "    uint64_t big = 0xFFFFFFFFFFFFFF00UL;\n" +
                "    uint64_t small = 10UL;\n" +
                "    return (big > small && small < big) ? 1 : 0;\n" +
                "}\n";
        assertEquals(1L, Z64TestHelper.compileAndRun(c));
    }
}
