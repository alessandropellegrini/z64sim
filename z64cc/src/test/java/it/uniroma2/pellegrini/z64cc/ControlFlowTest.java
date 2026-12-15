/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Control Flow Tests")
public class ControlFlowTest {

    @Test
    public void testLoopsBreakContinue() throws Exception {
        String c =
                "int main(void) {\n" +
                "    int sum = 0;\n" +
                "    for (int i = 0; i < 20; i++) {\n" +
                "        if (i % 2 == 0) continue;\n" +
                "        if (i > 10) break;\n" +
                "        sum += i;\n" + // 1 + 3 + 5 + 7 + 9 = 25
                "    }\n" +
                "    int n = 4;\n" +
                "    do { sum += n; n--; } while (n > 0);\n" + // + 4+3+2+1 = +10 -> 35
                "    return sum;\n" +
                "}\n";
        assertEquals(35L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testSwitchWithFallthroughAndDefault() throws Exception {
        String c =
                "int classify(int x) {\n" +
                "    int r = 0;\n" +
                "    switch (x) {\n" +
                "        case 1:\n" +
                "        case 2:\n" +
                "            r = 10;\n" +
                "            break;\n" +
                "        case 3:\n" +
                "            r = 20;\n" +
                "        default:\n" +
                "            r += 5;\n" +
                "            break;\n" +
                "    }\n" +
                "    return r;\n" +
                "}\n" +
                "int main(void) {\n" +
                "    return classify(1) + classify(3) + classify(99);\n" + // 10 + 25 + 5 = 40
                "}\n";
        assertEquals(40L, Z64TestHelper.compileAndRun(c));
    }

    @Test
    public void testShortCircuitAndTernaryAndGoto() throws Exception {
        String c =
                "int main(void) {\n" +
                "    int x = 0;\n" +
                "    if (0 && (++x)) { return -1; }\n" +
                "    if (1 || (++x)) { /* ok */ }\n" +
                "    int v = (x == 0) ? 10 : 99;\n" +
                "    goto done;\n" +
                "    v = 999;\n" +
                "done:\n" +
                "    return v;\n" +
                "}\n";
        assertEquals(10L, Z64TestHelper.compileAndRun(c));
    }
}
