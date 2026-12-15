/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("C11 Preprocessor Tests")
public class PreprocessorTest {

    @Test
    public void testObjectAndFunctionMacros() throws Exception {
        String c =
                "#define BASE 10\n" +
                "#define MUL(a, b) ((a) * (b))\n" +
                "#define SQUARE(x) MUL(x, x)\n" +
                "int main(void) {\n" +
                "    return SQUARE(BASE - 3);\n" +
                "}\n";
        assertEquals(49L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testConditionalCompilation() throws Exception {
        String c =
                "#define FEATURE_A 2\n" +
                "#if defined(FEATURE_A) && FEATURE_A == 2\n" +
                "#define RESULT 77\n" +
                "#elif defined(FEATURE_B)\n" +
                "#define RESULT 11\n" +
                "#else\n" +
                "#define RESULT 0\n" +
                "#endif\n" +
                "#undef FEATURE_A\n" +
                "#ifndef FEATURE_A\n" +
                "#define BONUS 3\n" +
                "#endif\n" +
                "int main(void) { return RESULT + BONUS; }\n";
        assertEquals(80L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testBuiltInHeaders() throws Exception {
        String c =
                "#include <stdint.h>\n" +
                "#include <stdbool.h>\n" +
                "#include <stddef.h>\n" +
                "#include <limits.h>\n" +
                "int main(void) {\n" +
                "    bool ok = (CHAR_BIT == 8) && (sizeof(size_t) == 8) && (__STDC_VERSION__ == 201112L);\n" +
                "    return ok ? 1 : 0;\n" +
                "}\n";
        assertEquals(1L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testHashError() {
        String c = "#error intentional preprocessor error\nint main(void) { return 0; }\n";
        assertThrows(CompileException.class, () -> Z64TestHelper.compileToAsm(c));
    }
}
