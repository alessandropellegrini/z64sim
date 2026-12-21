/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import it.uniroma2.pellegrini.z64cc.frontend.ast.Expr;
import it.uniroma2.pellegrini.z64cc.frontend.ast.Stmt;
import it.uniroma2.pellegrini.z64cc.sema.ConstantEvaluator;
import it.uniroma2.pellegrini.z64cc.sema.SemanticAnalyzer;

import java.util.*;

/**
 * Emits basic and GCC-style extended inline assembly (asm / __asm__ / volatile).
 */
final class InlineAsmEmitter {

    private static final String[] ASM_REG_POOL = {
            "%rax", "%rcx", "%rdx", "%rsi", "%rdi", "%r8", "%r9", "%r10", "%r11", "%rbx"
    };

    private final CodeGenerator cg;
    private final SemanticAnalyzer sema;
    private final AsmBuilder asm;

    InlineAsmEmitter(CodeGenerator cg, SemanticAnalyzer sema, AsmBuilder asm) {
        this.cg = cg;
        this.sema = sema;
        this.asm = asm;
    }

    void emit(Stmt.InlineAsm ia) {
        if (!ia.isExtended) {
            emitRawAsmLines(ia.template);
            return;
        }

        int nOut = ia.outputs.size();
        int nIn = ia.inputs.size();
        int totalOps = nOut + nIn;

        String[] assignedRegs = new String[totalOps];
        String[] immStrings = new String[totalOps];
        boolean[] isMemOp = new boolean[totalOps];
        boolean[] isReadWrite = new boolean[nOut];

        Set<String> usedRegs = new HashSet<>();
        Set<String> clobberedSet = new HashSet<>();
        for (String c : ia.clobbers) {
            String norm = normalizeClobberReg(c);
            if (norm != null) clobberedSet.add(norm);
        }

        // First pass: fixed-register constraints (a, b, c, d, S, D) and immediates (i, n)
        for (int i = 0; i < totalOps; i++) {
            boolean isOut = i < nOut;
            Stmt.AsmOperand op = isOut ? ia.outputs.get(i) : ia.inputs.get(i - nOut);
            String c = op.constraint.trim();
            if (isOut && c.startsWith("+")) {
                isReadWrite[i] = true;
            }
            String core = stripConstraintModifiers(c);
            if (!isOut && (core.equals("i") || core.equals("n"))) {
                long v = ConstantEvaluator.eval(op.expr, sema);
                immStrings[i] = "$" + v;
                continue;
            }
            String fixed = fixedConstraintReg(core);
            if (fixed != null) {
                assignedRegs[i] = fixed;
                usedRegs.add(fixed);
            }
        }

        // Second pass: matching digit constraints ("0".."9") and generic "r"/"m"
        for (int i = 0; i < totalOps; i++) {
            if (assignedRegs[i] != null || immStrings[i] != null) continue;
            boolean isOut = i < nOut;
            Stmt.AsmOperand op = isOut ? ia.outputs.get(i) : ia.inputs.get(i - nOut);
            String core = stripConstraintModifiers(op.constraint.trim());

            if (!isOut && core.length() == 1 && core.charAt(0) >= '0' && core.charAt(0) <= '9') {
                int matchIdx = core.charAt(0) - '0';
                if (matchIdx >= nOut || assignedRegs[matchIdx] == null) {
                    throw new CompileException(ia.location, "invalid matching constraint '" + core + "' in inline asm");
                }
                assignedRegs[i] = assignedRegs[matchIdx];
                continue;
            }
            if (core.contains("m") && !core.contains("r")) {
                isMemOp[i] = true;
            }
            String reg = allocateAsmReg(usedRegs, clobberedSet);
            if (reg == null) {
                throw new CompileException(ia.location, "out of registers for inline asm operands");
            }
            assignedRegs[i] = reg;
            usedRegs.add(reg);
        }

        boolean saveRbx = usedRegs.contains("%rbx") || clobberedSet.contains("%rbx");
        if (saveRbx) {
            asm.emitInsn("pushq %rbx");
        }

        List<Integer> loadOpIndices = new ArrayList<>();
        for (int i = 0; i < nOut; i++) {
            cg.emitAddr(ia.outputs.get(i).expr);
            asm.emitInsn("pushq %rax");
            if (isReadWrite[i] || isMemOp[i]) {
                loadOpIndices.add(i);
            }
        }
        for (int i = 0; i < nIn; i++) {
            int opIdx = nOut + i;
            if (immStrings[opIdx] != null) continue;
            loadOpIndices.add(opIdx);
        }

        for (int opIdx : loadOpIndices) {
            boolean isOut = opIdx < nOut;
            Stmt.AsmOperand op = isOut ? ia.outputs.get(opIdx) : ia.inputs.get(opIdx - nOut);
            if (isMemOp[opIdx]) {
                cg.emitAddr(op.expr);
            } else {
                cg.emitExpr(op.expr);
            }
            asm.emitInsn("pushq %rax");
        }
        for (int k = loadOpIndices.size() - 1; k >= 0; k--) {
            int opIdx = loadOpIndices.get(k);
            asm.emitInsn("popq " + assignedRegs[opIdx]);
        }

        String expanded = expandAsmTemplate(ia, assignedRegs, immStrings, isMemOp, nOut);
        emitRawAsmLines(expanded);

        List<Integer> storeOutIndices = new ArrayList<>();
        for (int i = 0; i < nOut; i++) {
            if (!isMemOp[i]) {
                asm.emitInsn("pushq " + assignedRegs[i]);
                storeOutIndices.add(i);
            }
        }
        int numPushedVals = storeOutIndices.size();
        for (int idx = numPushedVals - 1; idx >= 0; idx--) {
            int outIdx = storeOutIndices.get(idx);
            int addrStackPos = (idx + 1) * 8 + (nOut - 1 - outIdx) * 8;
            asm.emitInsn("popq %rax");
            asm.emitInsn("movq " + (addrStackPos - 8) + "(%rsp), %rcx");
            cg.emitStoreRaxToRcx(ia.outputs.get(outIdx).expr.type);
        }
        if (nOut > 0) {
            asm.emitInsn("addq $" + (nOut * 8) + ", %rsp");
        }
        if (saveRbx) {
            asm.emitInsn("popq %rbx");
        }
    }

    private void emitRawAsmLines(String text) {
        for (String raw : text.split("\n")) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty()) continue;
            if (trimmed.endsWith(":")) {
                asm.emitText(trimmed);
            } else {
                asm.emitInsn(trimmed);
            }
        }
    }

    private String expandAsmTemplate(Stmt.InlineAsm ia, String[] regs, String[] imms, boolean[] isMem, int nOut) {
        String tmpl = ia.template;
        StringBuilder sb = new StringBuilder();
        int i = 0;
        int n = tmpl.length();
        while (i < n) {
            char c = tmpl.charAt(i);
            if (c == '%' && i + 1 < n) {
                char next = tmpl.charAt(i + 1);
                if (next == '%') {
                    sb.append('%');
                    i += 2;
                    continue;
                }
                char mod = 0;
                int numStart = i + 1;
                if ((next == 'b' || next == 'w' || next == 'k' || next == 'q')
                        && i + 2 < n && Character.isDigit(tmpl.charAt(i + 2))) {
                    mod = next;
                    numStart = i + 2;
                }
                if (numStart < n && Character.isDigit(tmpl.charAt(numStart))) {
                    int numEnd = numStart;
                    while (numEnd < n && Character.isDigit(tmpl.charAt(numEnd))) numEnd++;
                    int opIdx = Integer.parseInt(tmpl.substring(numStart, numEnd));
                    if (opIdx < 0 || opIdx >= regs.length) {
                        throw new CompileException(ia.location, "inline asm operand %" + opIdx + " out of range");
                    }
                    if (imms[opIdx] != null) {
                        sb.append(imms[opIdx]);
                    } else if (isMem[opIdx]) {
                        sb.append("(").append(regs[opIdx]).append(")");
                    } else {
                        int size;
                        if (mod == 'b') size = 1;
                        else if (mod == 'w') size = 2;
                        else if (mod == 'k') size = 4;
                        else if (mod == 'q') size = 8;
                        else {
                            Expr e = opIdx < nOut ? ia.outputs.get(opIdx).expr : ia.inputs.get(opIdx - nOut).expr;
                            size = e.type != null ? Math.max(1, e.type.getSize()) : 8;
                        }
                        sb.append(RegisterInfo.formatSizedReg(regs[opIdx], size));
                    }
                    i = numEnd;
                    continue;
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static String stripConstraintModifiers(String c) {
        int i = 0;
        while (i < c.length() && (c.charAt(i) == '=' || c.charAt(i) == '+' || c.charAt(i) == '&' || c.charAt(i) == '%')) {
            i++;
        }
        return c.substring(i);
    }

    private static String fixedConstraintReg(String core) {
        switch (core) {
            case "a": return "%rax";
            case "b": return "%rbx";
            case "c": return "%rcx";
            case "d": return "%rdx";
            case "S": return "%rsi";
            case "D": return "%rdi";
            default:  return null;
        }
    }

    private static String normalizeClobberReg(String name) {
        String s = name.trim().toLowerCase();
        if (!s.startsWith("%")) s = "%" + s;
        return RegisterInfo.normalizeReg(s);
    }

    private static String allocateAsmReg(Set<String> used, Set<String> clobbered) {
        for (String r : ASM_REG_POOL) {
            if (!used.contains(r) && !clobbered.contains(r)) return r;
        }
        for (String r : ASM_REG_POOL) {
            if (!used.contains(r)) return r;
        }
        return null;
    }
}
