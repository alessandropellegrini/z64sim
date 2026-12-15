/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64sim;

import it.uniroma2.pellegrini.z64sim.assembler.Assembler;
import it.uniroma2.pellegrini.z64sim.assembler.ParseException;
import it.uniroma2.pellegrini.z64sim.controller.SimulatorController;
import it.uniroma2.pellegrini.z64sim.model.Memory;
import it.uniroma2.pellegrini.z64sim.model.Program;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.*;


/**
 *
 * @author pellegrini
 */

public class AssemblerTest {

    private void assemble(String testProgram) throws ParseException {
        InputStream is = getClass().getResourceAsStream(testProgram);
        InputStreamReader isr = new InputStreamReader(Objects.requireNonNull(is));
        Assembler a = new Assembler(isr);
        a.Program();
        a.getSyntaxErrors().forEach(System.out::println);
        assert(a.getSyntaxErrors().isEmpty());
    }

    @Test
    @DisplayName("Testing Assembler")
    public void testAssembler() {
        assertDoesNotThrow(() -> assemble("/test.asm"));
        assertDoesNotThrow(() -> assemble("/relocations.asm"));
        assertDoesNotThrow(() -> assemble("/isa.asm"));
        assertDoesNotThrow(() -> assemble("/driver.asm"));
        assertDoesNotThrow(() -> assemble("/busywaiting.asm"));
        assertDoesNotThrow(() -> assemble("/sync_prodcons.asm"));
        assertDoesNotThrow(() -> assemble("/async_prodcons.asm"));
        assertDoesNotThrow(() -> assemble("/alarm.asm"));
        assertDoesNotThrow(() -> assemble("/timer.asm"));
        assertDoesNotThrow(() -> assemble("/scheduler-round-robin.asm"));
    }

    @Test
    @DisplayName("Shift instructions with %cl parse and execute correctly")
    public void testShiftWithCl() throws Exception {
        String code =
                ".org 0x800\n" +
                ".text\n" +
                "main:\n" +
                "  movq $3, %rax\n" +
                "  movb $4, %cl\n" +
                "  shlq %cl, %rax\n" +
                "  movq $128, %rbx\n" +
                "  movb $2, %cl\n" +
                "  shrq %cl, %rbx\n" +
                "  hlt\n";

        Assembler a = new Assembler(code);
        a.Program();
        assertTrue(a.getSyntaxErrors().isEmpty(), "Unexpected errors: " + a.getSyntaxErrors());

        SimulatorController.init();
        SimulatorController.loadProgram(a.getProgram());
        while (!SimulatorController.getCpuState().isHalted()) {
            SimulatorController.getInstance().stepInstruction();
        }
        assertEquals(48L, SimulatorController.getCpuState().getRAX());
        assertEquals(32L, SimulatorController.getCpuState().getRBX());
    }

    @Test
    @DisplayName("Shift instruction with non-%cl register fails assembly")
    public void testShiftWithInvalidRegisterFails() throws Exception {
        String code =
                ".org 0x800\n" +
                ".text\n" +
                "main:\n" +
                "  shlq %dl, %rax\n" +
                "  hlt\n";

        Assembler a = new Assembler(code);
        a.Program();
        assertFalse(a.getSyntaxErrors().isEmpty(), "Expected syntax error for non-%cl shift register");
    }

    @Test
    @DisplayName(".ascii directive unescapes C escape sequences and appends NUL")
    public void testAsciiEscapeSequences() throws Exception {
        String code =
                ".org 0x800\n" +
                ".data\n" +
                "  msg: .ascii \"A\\n\\t\\\\\\\"\\'\\x42\\103\\r\\b\\f\"\n" +
                ".text\n" +
                "main:\n" +
                "  hlt\n";

        Assembler a = new Assembler(code);
        a.Program();
        assertTrue(a.getSyntaxErrors().isEmpty(), "Unexpected errors: " + a.getSyntaxErrors());

        Program p = a.getProgram();
        SimulatorController.init();
        SimulatorController.loadProgram(p);

        byte[] expected = new byte[] {
                'A', '\n', '\t', '\\', '"', '\'', 0x42, 0103, '\r', '\b', '\f', 0
        };
        for (int i = 0; i < expected.length; i++) {
            assertEquals(expected[i], Memory.getValueAt(0x800L + i), "Mismatch at byte " + i);
        }
    }

    @Test
    @DisplayName("Program allocates 4KB stack space")
    public void testStackSize4KB() throws Exception {
        String code =
                ".org 0x800\n" +
                ".text\n" +
                "main:\n" +
                "  hlt\n";

        Assembler a = new Assembler(code);
        a.Program();
        assertTrue(a.getSyntaxErrors().isEmpty());
        Program p = a.getProgram();
        // 0x800 + 8 (hlt) + 0x1000 (4KB stack) - 1 = 0x1807
        assertEquals(0x800 + 8 + 0x1000 - 1, p.getLargestAddress());
    }

}
