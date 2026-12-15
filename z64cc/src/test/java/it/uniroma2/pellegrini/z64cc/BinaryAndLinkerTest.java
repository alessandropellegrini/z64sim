/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import it.uniroma2.pellegrini.z64cc.backend.Z64BinaryFormat;
import it.uniroma2.pellegrini.z64cc.backend.Z64Linker;
import it.uniroma2.pellegrini.z64cc.backend.Z64ObjectWriter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.file.Paths;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Unified .z64 (ET_EXEC) & .z64o (ET_REL) Binary Format & Linker Tests")
public class BinaryAndLinkerTest {

    @Test
    public void testExecBinaryHeaderHonorsOrgAndEntryPoint() throws Exception {
        String c = "int g = 7;\nint main(void) { return g + 35; }\n";
        Z64ccMain.Options opts = new Z64ccMain.Options();
        opts.orgAddress = 0x1000L;
        Z64ccMain.CompiledUnit cu = Z64ccMain.compileSourceToAsm(c, "t.c", null, opts, 0);

        Z64BinaryFormat.ExecFile exec = Z64ObjectWriter.assembleToExec(cu.asmSource, opts.orgAddress);

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        Z64BinaryFormat.writeExec(exec, baos);
        byte[] raw = baos.toByteArray();

        // Check 32-byte header magic & version & ET_EXEC
        assertEquals('Z', raw[0]);
        assertEquals('6', raw[1]);
        assertEquals('4', raw[2]);
        assertEquals(0, raw[3]);

        Z64BinaryFormat.ExecFile decoded = Z64BinaryFormat.readExec(new ByteArrayInputStream(raw));
        assertEquals(0x1000L, decoded.loadAddress);
        assertTrue(decoded.entryPoint >= 0x1000L, "entry_point must be >= load_address");
        assertTrue(decoded.payload.length > 0);
        assertTrue(decoded.idtPatches.isEmpty());
    }

    @Test
    public void testExecBinaryCapturesIdtPatchesForDrivers() throws Exception {
        String c =
                "#include <z64.h>\n" +
                "Z64_ISR(3) void my_isr(void) { outb(0x20, 1); }\n" +
                "int main(void) { return 0; }\n";
        Z64ccMain.Options opts = new Z64ccMain.Options();
        Z64ccMain.CompiledUnit cu = Z64ccMain.compileSourceToAsm(c, "drv.c", null, opts, 0);
        Z64BinaryFormat.ExecFile exec = Z64ObjectWriter.assembleToExec(cu.asmSource, 0x800L);

        assertEquals(1, exec.idtPatches.size());
        assertEquals(3, exec.idtPatches.get(0).ivn);
        assertTrue(exec.idtPatches.get(0).handlerAddress >= 0x800L);
    }

    @Test
    public void testSeparateCompilationAndLinking() throws Exception {
        Z64ccMain.Options opts = new Z64ccMain.Options();
        Z64ccMain.CompiledUnit libCu = Z64ccMain.compileFileToAsm(Paths.get("examples/math_lib.c"), opts, 0);
        Z64ccMain.CompiledUnit mainCu = Z64ccMain.compileFileToAsm(Paths.get("examples/math_main.c"), opts, 1);

        Z64BinaryFormat.ObjectFile libObj = Z64ObjectWriter.assembleToObject(libCu.asmSource, libCu.globalSymbols);
        Z64BinaryFormat.ObjectFile mainObj = Z64ObjectWriter.assembleToObject(mainCu.asmSource, mainCu.globalSymbols);

        // Round-trip .z64o serialization
        ByteArrayOutputStream libOut = new ByteArrayOutputStream();
        Z64BinaryFormat.writeObject(libObj, libOut);
        Z64BinaryFormat.ObjectFile libRead = Z64BinaryFormat.readObject(new ByteArrayInputStream(libOut.toByteArray()));

        ByteArrayOutputStream mainOut = new ByteArrayOutputStream();
        Z64BinaryFormat.writeObject(mainObj, mainOut);
        Z64BinaryFormat.ObjectFile mainRead = Z64BinaryFormat.readObject(new ByteArrayInputStream(mainOut.toByteArray()));

        assertFalse(libRead.symbols.isEmpty());
        assertFalse(mainRead.relocations.isEmpty());

        // Link both objects into ET_EXEC at 0x0800
        Z64BinaryFormat.ExecFile linked = Z64Linker.link(Arrays.asList(libRead, mainRead), 0x800L);
        assertEquals(0x800L, linked.loadAddress);
        assertTrue(linked.entryPoint >= 0x800L);
        assertTrue(linked.payload.length >= libRead.payload.length + mainRead.payload.length);
    }
}
