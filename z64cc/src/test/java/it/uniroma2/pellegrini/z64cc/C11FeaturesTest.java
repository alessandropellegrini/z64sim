/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("C11 Language Features & Concurrency Policy Tests")
public class C11FeaturesTest {

    @Test
    public void testC11FeaturesExample() throws Exception {
        String c = new String(Files.readAllBytes(Paths.get("examples/c11_features.c")), StandardCharsets.UTF_8);
        assertEquals(100L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testStaticAssertFailure() {
        String c =
                "_Static_assert(sizeof(int) == 8, \"int is 4 bytes in LP64\");\n" +
                "int main(void) { return 0; }\n";
        CompileException ex = assertThrows(CompileException.class, () -> Z64TestHelper.compileToAsm(c));
        assertTrue(ex.getMessage().contains("int is 4 bytes in LP64"));
    }

    @Test
    public void testAtomicOperationsAndCasSingleCore() throws Exception {
        String c =
                "#include <stdatomic.h>\n" +
                "_Atomic(int) counter = 10;\n" +
                "int main(void) {\n" +
                "    int prev = atomic_fetch_add(&counter, 5);\n" + // prev=10, counter=15
                "    int exp = 15;\n" +
                "    _Bool ok = atomic_compare_exchange_strong(&counter, &exp, 42);\n" + // ok=1, counter=42
                "    int ex = atomic_exchange(&counter, 100);\n" + // ex=42, counter=100
                "    atomic_thread_fence(memory_order_acq_rel);\n" +
                "    return prev + (ok ? 1 : 0) + ex + atomic_load(&counter);\n" + // 10 + 1 + 42 + 100 = 153
                "}\n";
        assertEquals(153L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testThreadsHeaderRecognizedAndErrorsWhenUsed() {
        String includeOnly = "#include <threads.h>\nint main(void) { return 7; }\n";
        assertDoesNotThrow(() -> Z64TestHelper.compileToAsm(includeOnly));

        String usesThrd =
                "#include <threads.h>\n" +
                "int main(void) { thrd_t t; return 0; }\n";
        CompileException ex = assertThrows(CompileException.class, () -> Z64TestHelper.compileToAsm(usesThrd));
        assertTrue(ex.getMessage().contains("<threads.h>"), "Unexpected message: " + ex.getMessage());
    }

    @Test
    public void testFloatingPointRejected() {
        String c = "int main(void) { double x = 1.5; return 0; }\n";
        CompileException ex = assertThrows(CompileException.class, () -> Z64TestHelper.compileToAsm(c));
        assertTrue(ex.getMessage().toLowerCase().contains("floating-point"));
    }

    @Test
    public void testCompoundLiterals() throws Exception {
        String c =
                "struct Pair { int a; int b; };\n" +
                "int sum(struct Pair *p) { return p->a + p->b; }\n" +
                "int main(void) {\n" +
                "    return sum(&(struct Pair){ .a = 19, .b = 23 });\n" +
                "}\n";
        assertEquals(42L, Z64TestHelper.compileAndRun(c));
    }
}
