/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import it.uniroma2.pellegrini.z64cc.frontend.ast.Decl;

import java.util.*;

/**
 * Emits .driver <ivn> interrupt service routines with exact clobber-only
 * register saving/restoring around iretq.
 */
final class IsrEmitter {

    private IsrEmitter() {
    }

    static void emitInterruptHandler(CodeGenerator cg, AsmBuilder asm, Decl.Function fn,
                                     String retLabel, Runnable emitBody) {
        List<String> bodyBuf = new ArrayList<>();
        List<String> prevTarget = asm.captureInto(bodyBuf);
        emitBody.run();
        asm.emitLabel(retLabel);
        asm.restoreTarget(prevTarget);

        PeepholeOptimizer.optimizeLines(bodyBuf);

        LinkedHashSet<String> clobbered = detectClobberedRegisters(bodyBuf);
        boolean needsFrame = fn.frameSize > 0 || usesRegister(bodyBuf, "%rbp");
        if (needsFrame) {
            clobbered.remove("%rbp");
        }
        clobbered.remove("%rsp");

        List<String> driverLines = new ArrayList<>();
        List<String> savedList = new ArrayList<>(clobbered);

        for (String reg : savedList) {
            driverLines.add("    pushq " + reg);
        }
        if (needsFrame) {
            driverLines.add("    pushq %rbp");
            driverLines.add("    movq %rsp, %rbp");
            if (fn.frameSize > 0) {
                driverLines.add("    subq $" + fn.frameSize + ", %rsp");
            }
        }

        driverLines.addAll(bodyBuf);

        if (needsFrame) {
            driverLines.add("    movq %rbp, %rsp");
            driverLines.add("    popq %rbp");
        }
        for (int i = savedList.size() - 1; i >= 0; i--) {
            driverLines.add("    popq " + savedList.get(i));
        }
        driverLines.add("    iretq");

        asm.addDriver(fn.interruptVector, driverLines);
    }

    static boolean usesRegister(List<String> lines, String reg64) {
        for (String l : lines) {
            if (l.contains(reg64)) return true;
        }
        return false;
    }

    static LinkedHashSet<String> detectClobberedRegisters(List<String> lines) {
        LinkedHashSet<String> clobbered = new LinkedHashSet<>();
        for (String raw : lines) {
            String s = raw.trim();
            if (s.isEmpty() || s.startsWith("#") || s.endsWith(":")) continue;

            int sp = s.indexOf(' ');
            String mnemonic = (sp < 0 ? s : s.substring(0, sp)).toLowerCase();
            String operands = sp < 0 ? "" : s.substring(sp + 1).trim();

            if (mnemonic.startsWith("call")) {
                clobbered.addAll(Arrays.asList(RegisterInfo.ALL_CALLER_SAVED));
                continue;
            }
            if (mnemonic.startsWith("mul") || mnemonic.startsWith("imul")
                    || mnemonic.startsWith("div") || mnemonic.startsWith("idiv")) {
                clobbered.add("%rax");
                clobbered.add("%rdx");
                continue;
            }
            if (mnemonic.startsWith("in") && !mnemonic.startsWith("int")) {
                clobbered.add("%rax");
                continue;
            }
            if (mnemonic.startsWith("movs") && operands.isEmpty()) {
                clobbered.add("%rcx");
                clobbered.add("%rsi");
                clobbered.add("%rdi");
                continue;
            }
            if (mnemonic.startsWith("stos")) {
                clobbered.add("%rcx");
                clobbered.add("%rdi");
                continue;
            }
            if (mnemonic.startsWith("cmp") || mnemonic.startsWith("test")
                    || mnemonic.startsWith("push") || mnemonic.startsWith("out")
                    || mnemonic.startsWith("j") || mnemonic.equals("hlt")
                    || mnemonic.equals("cli") || mnemonic.equals("sti") || mnemonic.equals("nop")) {
                continue;
            }
            if (mnemonic.startsWith("pop") || mnemonic.startsWith("neg") || mnemonic.startsWith("not")) {
                String dst = RegisterInfo.normalizeReg(operands);
                if (dst != null) clobbered.add(dst);
                continue;
            }
            int lastComma = RegisterInfo.findTopLevelComma(operands);
            if (lastComma >= 0) {
                String dstReg = RegisterInfo.normalizeReg(operands.substring(lastComma + 1).trim());
                if (dstReg != null) clobbered.add(dstReg);
            } else {
                String dstReg = RegisterInfo.normalizeReg(operands);
                if (dstReg != null) clobbered.add(dstReg);
            }
        }
        return clobbered;
    }
}
