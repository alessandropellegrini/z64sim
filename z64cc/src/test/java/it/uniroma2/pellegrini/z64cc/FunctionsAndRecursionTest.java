/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Functions, >6 Arguments, Recursion, and -nostartfiles Tests")
public class FunctionsAndRecursionTest {

    @Test
    public void testEightArgumentsAcrossRegistersAndStack() throws Exception {
        String c =
                "int sum8(int a, int b, int c, int d, int e, int f, int g, int h) {\n" +
                "    return a + b + c + d + e + f + g + h;\n" +
                "}\n" +
                "int main(void) {\n" +
                "    return sum8(1, 2, 3, 4, 5, 6, 7, 8);\n" + // 36
                "}\n";
        assertEquals(36L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testFibonacciExample() throws Exception {
        String c = new String(Files.readAllBytes(Paths.get("examples/fibonacci.c")), StandardCharsets.UTF_8);
        assertEquals(55L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testQuicksortExample() throws Exception {
        String c = new String(Files.readAllBytes(Paths.get("examples/quicksort.c")), StandardCharsets.UTF_8);
        assertEquals(100L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testNoStartFilesOmitsTrampoline() {
        String c = "int main(void) { return 42; }\n";
        Z64ccMain.Options withStart = new Z64ccMain.Options();
        withStart.emitStartStub = true;
        String asmWith = Z64TestHelper.compileToAsm(c, withStart);
        assertTrue(asmWith.contains("__start:"), "Expected __start trampoline");
        assertTrue(asmWith.contains("callq c_main"), "Expected call to c_main");
        assertTrue(asmWith.contains("hlt"), "Expected hlt in trampoline");

        Z64ccMain.Options noStart = new Z64ccMain.Options();
        noStart.emitStartStub = false;
        String asmWithout = Z64TestHelper.compileToAsm(c, noStart);
        assertFalse(asmWithout.contains("__start:"), "Should not emit __start with -nostartfiles");
        assertFalse(asmWithout.contains("c_main"), "User main should be emitted directly as main:");
        assertTrue(asmWithout.contains("main:"), "Expected main: label");
    }
}
