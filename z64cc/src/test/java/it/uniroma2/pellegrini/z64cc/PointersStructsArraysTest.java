/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Pointers, Structs, Unions, Arrays, Strings, Function Pointers Tests")
public class PointersStructsArraysTest {

    @Test
    public void testPointerArithmeticAndArrays() throws Exception {
        String c =
                "int main(void) {\n" +
                "    int arr[5] = {10, 20, 30, 40, 50};\n" +
                "    int *p = arr;\n" +
                "    int *q = p + 4;\n" +
                "    long diff = q - p;\n" + // 4
                "    return (int)(*(p + 2) + *q + diff);\n" + // 30 + 50 + 4 = 84
                "}\n";
        assertEquals(84L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testStructsUnionsAndEnums() throws Exception {
        String c =
                "enum Color { RED = 1, GREEN = 4, BLUE };\n" +
                "typedef struct {\n" +
                "    int x;\n" +
                "    int y;\n" +
                "} Point;\n" +
                "int main(void) {\n" +
                "    Point p = { .y = 15, .x = 7 };\n" +
                "    Point *pp = &p;\n" +
                "    pp->x += BLUE;\n" + // 7 + 5 = 12
                "    return p.x + p.y + GREEN;\n" + // 12 + 15 + 4 = 31
                "}\n";
        assertEquals(31L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testFunctionPointers() throws Exception {
        String c =
                "int add(int a, int b) { return a + b; }\n" +
                "int mul(int a, int b) { return a * b; }\n" +
                "int apply(int (*fn)(int, int), int x, int y) { return fn(x, y); }\n" +
                "int main(void) {\n" +
                "    return apply(add, 6, 7) + apply(mul, 3, 4);\n" + // 13 + 12 = 25
                "}\n";
        assertEquals(25L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testAsciiStringsWithEscapes() throws Exception {
        String c =
                "const char *msg = \"Hi\\n\\t!\";\n" +
                "int main(void) {\n" +
                "    return (msg[0] == 'H') + (msg[1] == 'i') + (msg[2] == '\\n') + (msg[3] == '\\t') + (msg[4] == '!') + (msg[5] == 0);\n" +
                "}\n";
        String asm = Z64TestHelper.compileToAsm(c);
        assertTrue(asm.contains(".ascii \"Hi\\n\\t!\""), "Expected clean .ascii directive in:\n" + asm);
        assertEquals(6L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testCaseSensitiveCIdentifiers() throws Exception {
        String c =
                "int Foo = 10;\n" +
                "int foo = 20;\n" +
                "int FOO = 30;\n" +
                "int main(void) { return Foo + foo + FOO; }\n";
        assertEquals(60L, Z64TestHelper.compileAndRun(c));
    }
}
