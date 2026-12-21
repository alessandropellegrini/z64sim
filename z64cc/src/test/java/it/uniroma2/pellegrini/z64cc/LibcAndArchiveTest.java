/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import it.uniroma2.pellegrini.z64cc.backend.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("z64libc, .z64a Static Archives, Selective Linking & Syscall ABI Tests")
public class LibcAndArchiveTest {

    private static final Path LIBC_INCLUDE = Paths.get("libc/include");
    private static final Path LIBC_SRC = Paths.get("libc/src");

    private Z64ccMain.Options libcOptions() {
        Z64ccMain.Options opts = new Z64ccMain.Options();
        opts.includePaths.add(LIBC_INCLUDE);
        return opts;
    }

    private Z64Archive buildFreestandingArchive() throws Exception {
        Z64ccMain.Options opts = libcOptions();
        String[] files = {"string.c", "ctype.c", "stdlib.c", "vsnprintf.c", "errno.c"};
        List<Z64Archive.Member> members = new ArrayList<>();
        for (int i = 0; i < files.length; i++) {
            Z64ccMain.CompiledUnit cu = Z64ccMain.compileFileToAsm(LIBC_SRC.resolve(files[i]), opts, i + 1);
            Z64BinaryFormat.ObjectFile obj = Z64ObjectWriter.assembleToObject(cu.asmSource, cu.globalSymbols);
            members.add(new Z64Archive.Member(files[i], obj));
        }
        // Round-trip serialize/deserialize .z64a
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        Z64Archive.write(new Z64Archive(members), baos);
        return Z64Archive.read(new ByteArrayInputStream(baos.toByteArray()));
    }

    @Test
    public void testArchiveCreationAndSelectiveLinking() throws Exception {
        Z64Archive libz64k = buildFreestandingArchive();
        assertEquals(5, libz64k.getMembers().size());

        // Program only calls strlen -> selective linker must pull ONLY string.c (not stdlib.c/vsnprintf.c)
        String userC =
                "#include <string.h>\n" +
                "int main(void) { return (int)strlen(\"z64sim\"); }\n";
        Z64ccMain.Options opts = libcOptions();
        Z64ccMain.CompiledUnit userCu = Z64ccMain.compileSourceToAsm(userC, "user.c", null, opts, 0);
        Z64BinaryFormat.ObjectFile userObj = Z64ObjectWriter.assembleToObject(userCu.asmSource, userCu.globalSymbols);

        List<Z64BinaryFormat.ObjectFile> selected = Z64Linker.resolveArchiveMembers(
                Collections.singletonList(userObj), Collections.singletonList(libz64k));
        assertEquals(2, selected.size(), "Selective linking should pull only string.c, not unused modules");

        Z64BinaryFormat.ExecFile exec = Z64Linker.link(
                Collections.singletonList(userObj), Collections.singletonList(libz64k), 0x800L);
        assertEquals(0x800L, exec.loadAddress);
        assertTrue(exec.entryPoint >= 0x800L);
    }

    @Test
    public void testArchiveLinksTransitiveDependencies() throws Exception {
        // stdlib.c depends on ctype.c (isspace); calling atoi should pull both stdlib.c and ctype.c
        Z64Archive libz64k = buildFreestandingArchive();
        String userC =
                "#include <stdlib.h>\n" +
                "int main(void) { return atoi(\"  -42\"); }\n";
        Z64ccMain.Options opts = libcOptions();
        Z64ccMain.CompiledUnit userCu = Z64ccMain.compileSourceToAsm(userC, "user.c", null, opts, 0);
        Z64BinaryFormat.ObjectFile userObj = Z64ObjectWriter.assembleToObject(userCu.asmSource, userCu.globalSymbols);

        List<Z64BinaryFormat.ObjectFile> selected = Z64Linker.resolveArchiveMembers(
                Collections.singletonList(userObj), Collections.singletonList(libz64k));
        assertEquals(3, selected.size(), "Expected user + stdlib.c + ctype.c");

        Z64BinaryFormat.ExecFile exec = Z64Linker.link(
                Collections.singletonList(userObj), Collections.singletonList(libz64k), 0x800L);
        assertTrue(exec.payload.length > 0);
    }

    @Test
    public void testFreestandingStringCtypeStdlibAndSnprintfEndToEnd() throws Exception {
        String c =
                "#include <string.h>\n" +
                "#include <ctype.h>\n" +
                "#include <stdlib.h>\n" +
                "#include <stdio.h>\n" +
                "#include \"libc/src/string.c\"\n" +
                "#include \"libc/src/ctype.c\"\n" +
                "#include \"libc/src/stdlib.c\"\n" +
                "#include \"libc/src/vsnprintf.c\"\n" +
                "static int cmp_int(const void *a, const void *b) {\n" +
                "    return (*(const int *)a) - (*(const int *)b);\n" +
                "}\n" +
                "int main(void) {\n" +
                "    char buf[64];\n" +
                "    int n = snprintf(buf, sizeof(buf), \"%s=%d,0x%x\", \"ok\", -7, 0x2a);\n" +
                "    if (strcmp(buf, \"ok=-7,0x2a\") != 0) return -1;\n" +
                "    if (n != 10) return -2;\n" +
                "    if (toupper('z') != 'Z' || !isdigit('5')) return -3;\n" +
                "    if (strtol(\"0x10\", NULL, 0) != 16 || atoi(\"-12\") != -12) return -4;\n" +
                "    int arr[5] = {30, 10, 50, 20, 40};\n" +
                "    qsort(arr, 5, sizeof(int), cmp_int);\n" +
                "    return arr[0] + arr[4] + abs(-5);\n" + // 10 + 50 + 5 = 65
                "}\n";
        Z64ccMain.Options opts = libcOptions();
        opts.includePaths.add(Paths.get("."));
        String asm = Z64TestHelper.compileToAsm(c, opts);
        long res = runAsm(asm);
        assertEquals(65L, res);
    }

    @Test
    public void testMemcpyAndMemsetUseMovsqMovsbStosqStosb() throws Exception {
        String c =
                "#include <string.h>\n" +
                "#include \"libc/src/string.c\"\n" +
                "int main(void) {\n" +
                "    char a[19];\n" +
                "    char b[19];\n" +
                "    memset(a, 0x2A, 19); /* 2 stosq + 3 stosb */\n" +
                "    a[0] = 1; a[18] = 9;\n" +
                "    memcpy(b, a, 19);    /* 2 movsq + 3 movsb */\n" +
                "    if (memcmp(a, b, 19) != 0) return -1;\n" +
                "    return b[0] + b[8] + b[17] + b[18]; /* 1 + 42 + 42 + 9 = 94 */\n" +
                "}\n";
        Z64ccMain.Options opts = libcOptions();
        opts.includePaths.add(Paths.get("."));
        String asm = Z64TestHelper.compileToAsm(c, opts);
        assertTrue(asm.contains("movsq"), "Expected movsq in memcpy");
        assertTrue(asm.contains("movsb"), "Expected movsb in memcpy");
        assertTrue(asm.contains("stosq"), "Expected stosq in memset");
        assertTrue(asm.contains("stosb"), "Expected stosb in memset");
        assertEquals(94L, runAsm(asm));
    }

    @Test
    public void testHostedSyscallAbiEmitsInt128ByDefault() {
        String c =
                "#include <z64/syscall.h>\n" +
                "int main(void) {\n" +
                "    return (int)z64_syscall1(SYS_EXIT, 0);\n" +
                "}\n";
        String asm = Z64TestHelper.compileToAsm(c, libcOptions());
        assertTrue(asm.contains("int $128"), "Expected int $128 syscall instruction in:\n" + asm);
    }

    @Test
    public void testHostedPrintfAndMallocEndToEnd() throws Exception {
        String c =
                "#define Z64_SYSCALL_DIRECT_CALL\n" +
                "#include <z64/syscall.h>\n" +
                "#include <string.h>\n" +
                "#include <stdio.h>\n" +
                "#include <stdlib.h>\n" +
                "#include \"libc/src/string.c\"\n" +
                "#include \"libc/src/vsnprintf.c\"\n" +
                "#include \"libc/src/stdio.c\"\n" +
                "#include \"libc/src/malloc.c\"\n" +
                "\n" +
                "static char out_buf[64];\n" +
                "static int  out_pos = 0;\n" +
                "static char fake_heap[512];\n" +
                "static int64_t cur_brk = 0;\n" +
                "\n" +
                "int64_t __z64_syscall_dispatch(int64_t nr, int64_t a1, int64_t a2, int64_t a3) {\n" +
                "    if (nr == SYS_WRITE) {\n" +
                "        const char *s = (const char *)a2;\n" +
                "        for (int64_t i = 0; i < a3 && out_pos < 63; i++) {\n" +
                "            out_buf[out_pos++] = s[i];\n" +
                "        }\n" +
                "        out_buf[out_pos] = '\\0';\n" +
                "        return a3;\n" +
                "    }\n" +
                "    if (nr == SYS_BRK) {\n" +
                "        if (cur_brk == 0) cur_brk = (int64_t)&fake_heap[0];\n" +
                "        if (a1 == 0) return cur_brk;\n" +
                "        int64_t limit = (int64_t)&fake_heap[512];\n" +
                "        if (a1 <= limit) { cur_brk = a1; return cur_brk; }\n" +
                "        return -1;\n" +
                "    }\n" +
                "    return -1;\n" +
                "}\n" +
                "\n" +
                "int main(void) {\n" +
                "    int *p = (int *)malloc(4 * sizeof(int));\n" +
                "    if (p == NULL) return -1;\n" +
                "    p[0] = 10; p[1] = 20; p[2] = 30; p[3] = 40;\n" +
                "    int sum = p[0] + p[1] + p[2] + p[3];\n" +
                "    free(p);\n" +
                "    int *q = (int *)calloc(2, sizeof(int));\n" +
                "    if (q == NULL || q[0] != 0 || q[1] != 0) return -2;\n" +
                "    printf(\"sum=%d\", sum);\n" +
                "    if (strcmp(out_buf, \"sum=100\") != 0) return -3;\n" +
                "    return sum;\n" + // 100
                "}\n";
        Z64ccMain.Options opts = libcOptions();
        opts.includePaths.add(Paths.get("."));
        String asm = Z64TestHelper.compileToAsm(c, opts);
        long res = runAsm(asm);
        assertEquals(100L, res);
    }

    private static long runAsm(String asm) throws Exception {
        it.uniroma2.pellegrini.z64sim.model.Program prog = Z64ObjectWriter.runZ64Assembler(asm);
        it.uniroma2.pellegrini.z64sim.controller.SimulatorController.init();
        it.uniroma2.pellegrini.z64sim.controller.SimulatorController.loadProgram(prog);
        it.uniroma2.pellegrini.z64sim.controller.SimulatorController sc =
                it.uniroma2.pellegrini.z64sim.controller.SimulatorController.getInstance();
        int steps = 0;
        while (!it.uniroma2.pellegrini.z64sim.controller.SimulatorController.getCpuState().isHalted() && steps < 200_000) {
            sc.stepInstruction();
            steps++;
        }
        return it.uniroma2.pellegrini.z64sim.controller.SimulatorController.getCpuState().getRAX();
    }
}
