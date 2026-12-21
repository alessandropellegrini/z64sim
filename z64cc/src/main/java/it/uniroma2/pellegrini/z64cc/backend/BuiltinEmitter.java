/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import it.uniroma2.pellegrini.z64cc.frontend.ast.Decl;
import it.uniroma2.pellegrini.z64cc.frontend.ast.Expr;
import it.uniroma2.pellegrini.z64cc.sema.ConstantEvaluator;
import it.uniroma2.pellegrini.z64cc.sema.SemanticAnalyzer;
import it.uniroma2.pellegrini.z64cc.sema.Type;

/**
 * Emits compiler builtins: <z64.h> port I/O & CPU control, <stdatomic.h>
 * single-core RMW/CAS operations, and <stdarg.h> va_start / va_arg.
 */
final class BuiltinEmitter {

    private final CodeGenerator cg;
    private final SemanticAnalyzer sema;
    private final AsmBuilder asm;
    private final LabelMangler mangler;

    BuiltinEmitter(CodeGenerator cg, SemanticAnalyzer sema, AsmBuilder asm, LabelMangler mangler) {
        this.cg = cg;
        this.sema = sema;
        this.asm = asm;
        this.mangler = mangler;
    }

    boolean tryEmitBuiltin(String name, Expr.Call call, Decl.Function currentFn) {
        switch (name) {
            case "__builtin_hlt":
                asm.emitInsn("hlt");
                return true;
            case "__builtin_cli":
                asm.emitInsn("cli");
                return true;
            case "__builtin_sti":
                asm.emitInsn("sti");
                return true;
            case "__builtin_int": {
                long ivn = ConstantEvaluator.eval(call.args.get(0), sema);
                asm.emitInsn("int $" + ivn);
                return true;
            }
            case "__builtin_va_start": {
                cg.emitExpr(call.args.get(0));
                int startIdx = currentFn.params.size() + (currentFn.returnsViaHiddenPtr ? 1 : 0);
                asm.emitInsn("movq $" + startIdx + ", (%rax)");
                asm.emitInsn("movq %rbp, 8(%rax)");
                return true;
            }
            case "__builtin_inb":
                emitPortIn(call.args.get(0), "inb", "%al", 1);
                return true;
            case "__builtin_inw":
                emitPortIn(call.args.get(0), "inw", "%ax", 2);
                return true;
            case "__builtin_inl":
                emitPortIn(call.args.get(0), "inl", "%eax", 4);
                return true;
            case "__builtin_inq":
                emitPortIn(call.args.get(0), "inq", "%rax", 8);
                return true;
            case "__builtin_outb":
                emitPortOut(call.args.get(0), call.args.get(1), "outb", "%al");
                return true;
            case "__builtin_outw":
                emitPortOut(call.args.get(0), call.args.get(1), "outw", "%ax");
                return true;
            case "__builtin_outl":
                emitPortOut(call.args.get(0), call.args.get(1), "outl", "%eax");
                return true;
            case "__builtin_outq":
                emitPortOut(call.args.get(0), call.args.get(1), "outq", "%rax");
                return true;
            case "__builtin_atomic_exchange":
                emitAtomicRmw(call.args.get(0), call.args.get(1), null);
                return true;
            case "__builtin_atomic_fetch_add":
                emitAtomicRmw(call.args.get(0), call.args.get(1), "addq");
                return true;
            case "__builtin_atomic_fetch_sub":
                emitAtomicRmw(call.args.get(0), call.args.get(1), "subq");
                return true;
            case "__builtin_atomic_fetch_or":
                emitAtomicRmw(call.args.get(0), call.args.get(1), "orq");
                return true;
            case "__builtin_atomic_fetch_xor":
                emitAtomicRmw(call.args.get(0), call.args.get(1), "xorq");
                return true;
            case "__builtin_atomic_fetch_and":
                emitAtomicRmw(call.args.get(0), call.args.get(1), "andq");
                return true;
            case "__builtin_atomic_cas":
                emitAtomicCas(call.args.get(0), call.args.get(1), call.args.get(2));
                return true;
            default:
                return false;
        }
    }

    void emitVaArg(Expr.VaArg va) {
        String stackLbl = mangler.nextLocalLabel("va_stk");
        String doneLbl = mangler.nextLocalLabel("va_done");

        cg.emitAddr(va.apExpr);
        asm.emitInsn("movq (%rax), %rcx");
        asm.emitInsn("movq 8(%rax), %rdx");
        asm.emitInsn("movq %rcx, %r10");
        asm.emitInsn("addq $1, %r10");
        asm.emitInsn("movq %r10, (%rax)");

        asm.emitInsn("cmpq $6, %rcx");
        asm.emitInsn("jge " + stackLbl);

        asm.emitInsn("shlq $3, %rcx");
        asm.emitInsn("movq %rdx, %rax");
        asm.emitInsn("subq $48, %rax");
        asm.emitInsn("addq %rcx, %rax");
        asm.emitInsn("jmp " + doneLbl);

        asm.emitLabel(stackLbl);
        asm.emitInsn("subq $6, %rcx");
        asm.emitInsn("shlq $3, %rcx");
        asm.emitInsn("movq %rdx, %rax");
        asm.emitInsn("addq $16, %rax");
        asm.emitInsn("addq %rcx, %rax");

        asm.emitLabel(doneLbl);
        if (!va.type.isStructOrUnion()) {
            cg.emitLoadFromRax(va.type);
        }
    }

    private void emitPortIn(Expr portExpr, String insn, String dstReg, int size) {
        asm.emitInsn("xorq %rax, %rax");
        Long constPort = tryConst(portExpr);
        if (constPort != null) {
            asm.emitInsn(insn + " $" + constPort + ", " + dstReg);
        } else {
            cg.emitExpr(portExpr);
            asm.emitInsn("movq %rax, %rdx");
            asm.emitInsn(insn + " %dx, " + dstReg);
        }
        if (size == 1) asm.emitInsn("movzbq %al, %rax");
        else if (size == 2) asm.emitInsn("movzwq %ax, %rax");
        else if (size == 4) asm.emitInsn("movzlq %eax, %rax");
    }

    private void emitPortOut(Expr portExpr, Expr valExpr, String insn, String srcReg) {
        Long constPort = tryConst(portExpr);
        if (constPort != null) {
            cg.emitExpr(valExpr);
            asm.emitInsn(insn + " " + srcReg + ", $" + constPort);
        } else {
            cg.emitExpr(portExpr);
            asm.emitInsn("pushq %rax");
            cg.emitExpr(valExpr);
            asm.emitInsn("popq %rdx");
            asm.emitInsn(insn + " " + srcReg + ", %dx");
        }
    }

    private void emitAtomicRmw(Expr ptrExpr, Expr valExpr, String op) {
        Type elemT = ptrExpr.type.decay().getBase();
        cg.emitExpr(ptrExpr);
        asm.emitInsn("pushq %rax");
        cg.emitExpr(valExpr);
        asm.emitInsn("pushq %rax");
        asm.emitInsn("movq 8(%rsp), %rax");
        cg.emitLoadFromRax(elemT);
        asm.emitInsn("pushq %rax");
        asm.emitInsn("movq 8(%rsp), %rcx");
        if (op == null) {
            asm.emitInsn("movq %rcx, %rax");
        } else {
            asm.emitInsn(op + " %rcx, %rax");
        }
        cg.emitConvert(Type.LONG, elemT);
        asm.emitInsn("movq 16(%rsp), %rcx");
        cg.emitStoreRaxToRcx(elemT);
        asm.emitInsn("popq %rax");
        asm.emitInsn("addq $16, %rsp");
    }

    private void emitAtomicCas(Expr objExpr, Expr expExpr, Expr desExpr) {
        Type elemT = objExpr.type.decay().getBase();
        String failLbl = mangler.nextLocalLabel("cas_fail");
        String endLbl = mangler.nextLocalLabel("cas_end");
        cg.emitExpr(objExpr);
        asm.emitInsn("pushq %rax");
        cg.emitExpr(expExpr);
        asm.emitInsn("pushq %rax");
        cg.emitExpr(desExpr);
        asm.emitInsn("pushq %rax");

        asm.emitInsn("movq 16(%rsp), %rax");
        cg.emitLoadFromRax(elemT);
        asm.emitInsn("movq %rax, %r10");
        asm.emitInsn("movq 8(%rsp), %rax");
        cg.emitLoadFromRax(elemT);
        asm.emitInsn("cmpq %rax, %r10");
        asm.emitInsn("jnz " + failLbl);
        asm.emitInsn("movq (%rsp), %rax");
        asm.emitInsn("movq 16(%rsp), %rcx");
        cg.emitStoreRaxToRcx(elemT);
        asm.emitInsn("movq $1, %rax");
        asm.emitInsn("jmp " + endLbl);
        asm.emitLabel(failLbl);
        asm.emitInsn("movq %r10, %rax");
        asm.emitInsn("movq 8(%rsp), %rcx");
        cg.emitStoreRaxToRcx(elemT);
        asm.emitInsn("xorq %rax, %rax");
        asm.emitLabel(endLbl);
        asm.emitInsn("addq $24, %rsp");
    }

    private Long tryConst(Expr e) {
        try {
            return ConstantEvaluator.eval(e, sema);
        } catch (CompileException ex) {
            return null;
        }
    }
}
