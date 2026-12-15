/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import it.uniroma2.pellegrini.z64cc.backend.Z64ObjectWriter;
import it.uniroma2.pellegrini.z64sim.controller.SimulatorController;
import it.uniroma2.pellegrini.z64sim.model.Program;

/**
 * Compiles C11 source to z64 assembly, assembles with z64sim, executes on
 * SimulatorController, and returns the final %rax value.
 */
public final class Z64TestHelper {

    private static final int MAX_STEPS = 200_000;

    private Z64TestHelper() {
    }

    public static String compileToAsm(String cSource) {
        Z64ccMain.Options opts = new Z64ccMain.Options();
        return Z64ccMain.compileSourceToAsm(cSource, "<test.c>", null, opts, 0).asmSource;
    }

    public static String compileToAsm(String cSource, Z64ccMain.Options opts) {
        return Z64ccMain.compileSourceToAsm(cSource, "<test.c>", null, opts, 0).asmSource;
    }

    public static long compileAndRun(String cSource) throws Exception {
        String asm = compileToAsm(cSource);
        Program prog = Z64ObjectWriter.runZ64Assembler(asm);
        SimulatorController.init();
        SimulatorController.loadProgram(prog);
        SimulatorController sc = SimulatorController.getInstance();
        int steps = 0;
        while (!SimulatorController.getCpuState().isHalted() && steps < MAX_STEPS) {
            sc.stepInstruction();
            steps++;
        }
        if (steps >= MAX_STEPS) {
            throw new AssertionError("Simulation exceeded " + MAX_STEPS + " steps.\nASM:\n" + asm);
        }
        return SimulatorController.getCpuState().getRAX();
    }
}
