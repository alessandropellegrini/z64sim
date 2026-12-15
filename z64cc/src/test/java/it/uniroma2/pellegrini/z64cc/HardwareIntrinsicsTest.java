/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import it.uniroma2.pellegrini.z64cc.backend.Z64ObjectWriter;
import it.uniroma2.pellegrini.z64sim.controller.SimulatorController;
import it.uniroma2.pellegrini.z64sim.devices.Keyboard;
import it.uniroma2.pellegrini.z64sim.devices.Terminal;
import it.uniroma2.pellegrini.z64sim.model.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("z64 Hardware Intrinsics & Clobber-Only ISR Tests")
public class HardwareIntrinsicsTest {

    @Test
    public void testIsrPushesOnlyClobberedRegisters() {
        String c =
                "#include <z64.h>\n" +
                "volatile uint8_t last_key = 0;\n" +
                "Z64_ISR(1)\n" +
                "void kbd_isr(void) {\n" +
                "    last_key = inb(0x21);\n" +
                "    outb(0x20, last_key);\n" +
                "}\n" +
                "int main(void) { return 0; }\n";
        String asm = Z64TestHelper.compileToAsm(c);
        int drvIdx = asm.indexOf(".driver 1");
        assertTrue(drvIdx >= 0, "Expected .driver 1 block in:\n" + asm);
        String driverBody = asm.substring(drvIdx);

        assertTrue(driverBody.contains("pushq %rax"), "Expected %rax to be saved");
        assertTrue(driverBody.contains("iretq"), "Expected iretq at end of ISR");
        // Registers untouched by this simple ISR must NOT be pushed!
        assertFalse(driverBody.contains("pushq %r8"), "Should not push unclobbered %r8:\n" + driverBody);
        assertFalse(driverBody.contains("pushq %r9"), "Should not push unclobbered %r9:\n" + driverBody);
        assertFalse(driverBody.contains("pushq %r12"), "Should not push unclobbered %r12:\n" + driverBody);
        assertFalse(driverBody.contains("pushq %rsi"), "Should not push unclobbered %rsi:\n" + driverBody);
        assertFalse(driverBody.contains("pushq %rdi"), "Should not push unclobbered %rdi:\n" + driverBody);
    }

    @Test
    public void testKeyboardTerminalC11ExampleEndToEnd() throws Exception {
        String c = new String(Files.readAllBytes(Paths.get("examples/keyboard_terminal.c")), StandardCharsets.UTF_8);
        String asm = Z64TestHelper.compileToAsm(c);
        Program prog = Z64ObjectWriter.runZ64Assembler(asm);

        SimulatorController.init();
        Devices devices = Devices.getInstance();
        devices.clearAllDevices();
        SimulatorController.loadProgram(prog);

        Keyboard kbd = new Keyboard();
        DeviceMapping kbdMap = new DeviceMapping(kbd, 1);
        kbdMap.assignPort(0x20, kbd.getDescriptor().getIoPort("INT_REQ"));
        kbdMap.assignPort(0x21, kbd.getDescriptor().getIoPort("DATA"));
        devices.registerPort(0x20, kbdMap);
        devices.registerPort(0x21, kbdMap);
        devices.registerDevice(1, kbdMap);

        Terminal term = new Terminal();
        term.setDmaMode(true);
        DeviceMapping termMap = new DeviceMapping(term, -1);
        termMap.assignPort(0x30, term.getDescriptor().getIoPort("STATUS"));
        termMap.assignPort(0x31, term.getDescriptor().getIoPort("DATA"));
        devices.registerPort(0x30, termMap);
        devices.registerPort(0x31, termMap);
        devices.registerDevice(-1, termMap);

        devices.notifySimulationStart();
        try {
            SimulatorController sc = SimulatorController.getInstance();
            String input = "OK";
            int keyIdx = 0;
            for (int step = 0; step < 5000; step++) {
                if (keyIdx < input.length() && kbd.getIntReq() == 0 && step > 20 && step % 100 == 0) {
                    kbd.keyPressed(input.charAt(keyIdx++));
                }
                sc.stepInstruction();
                if (extractRow0(term).startsWith("OK")) {
                    break;
                }
            }
            assertEquals("OK", extractRow0(term).trim(), "Terminal should echo 'OK' from C11 ISR + main loop");
        } finally {
            devices.notifySimulationStop();
        }
    }

    private static String extractRow0(Terminal t) {
        char[] row = t.getBuffer()[0];
        StringBuilder sb = new StringBuilder();
        for (char c : row) {
            sb.append(c == 0 ? ' ' : c);
        }
        return sb.toString();
    }
}
