/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import it.uniroma2.pellegrini.z64cc.backend.regalloc.LinearScanAllocator;
import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import it.uniroma2.pellegrini.z64cc.frontend.SourceLocation;
import it.uniroma2.pellegrini.z64cc.frontend.ast.*;
import it.uniroma2.pellegrini.z64cc.sema.ConstantEvaluator;
import it.uniroma2.pellegrini.z64cc.sema.SemanticAnalyzer;
import it.uniroma2.pellegrini.z64cc.sema.Symbol;
import it.uniroma2.pellegrini.z64cc.sema.Type;

import java.util.*;

/**
 * Core AST-to-z64 assembly code generator coordinating functions, statements,
 * expressions, control flow, bitfields, and calls.
 * Delegates specialized subsystems to {@link DataEmitter}, {@link IsrEmitter},
 * {@link InlineAsmEmitter}, and {@link BuiltinEmitter}.
 */
public class CodeGenerator {

    private final SemanticAnalyzer sema;
    private final AsmBuilder asm;
    private final LabelMangler mangler = new LabelMangler();
    private final DataEmitter dataEmitter;
    private final InlineAsmEmitter inlineAsmEmitter;
    private final BuiltinEmitter builtinEmitter;
    private final boolean emitStartStub;
    private final int tuIndex;

    private final Deque<String> breakLabels = new ArrayDeque<>();
    private final Deque<String> continueLabels = new ArrayDeque<>();
    private Decl.Function currentFn;
    private String currentFnLabel;
    private String currentRetLabel;
    private final Map<Integer, String> currentPreferredRegs = new HashMap<>();
    private final Map<Integer, Integer> currentSpillOffsets = new HashMap<>();
    private boolean currentHasStackLocals = false;

    public CodeGenerator(SemanticAnalyzer sema, long orgAddress, boolean emitStartStub,
                         boolean verboseAsm, int tuIndex) {
        this.sema = sema;
        this.asm = new AsmBuilder(orgAddress, verboseAsm);
        this.dataEmitter = new DataEmitter(sema, asm, mangler);
        this.inlineAsmEmitter = new InlineAsmEmitter(this, sema, asm);
        this.builtinEmitter = new BuiltinEmitter(this, sema, asm, mangler);
        this.emitStartStub = emitStartStub;
        this.tuIndex = tuIndex;
    }

    public AsmBuilder generate(Decl.TranslationUnit tu) {
        boolean hasMain = assignTopLevelLabels(tu);
        emitAllGlobals(tu);

        if (emitStartStub && hasMain) {
            asm.emitLabel("__start");
            asm.emitLabel("main");
            asm.emitInsn("callq c_main");
            asm.emitInsn("hlt");
        }

        for (Decl d : tu.declarations) {
            if (d instanceof Decl.Function) {
                Decl.Function fn = (Decl.Function) d;
                if (fn.body != null) {
                    if (fn.interruptVector != null) {
                        emitInterruptHandler(fn);
                    } else {
                        emitFunction(fn);
                    }
                }
            }
        }

        PeepholeOptimizer.optimize(asm);
        return asm;
    }

    private boolean assignTopLevelLabels(Decl.TranslationUnit tu) {
        boolean hasMain = false;
        for (Decl d : tu.declarations) {
            if (d instanceof Decl.Function) {
                Decl.Function fn = (Decl.Function) d;
                if (fn.name.equals("main")) {
                    if (fn.body != null) hasMain = true;
                    fn.symbol.asmLabel = emitStartStub ? "c_main" : "main";
                } else {
                    fn.symbol.asmLabel = fn.isStatic
                            ? LabelMangler.mangleStatic(tuIndex, fn.name)
                            : LabelMangler.mangleGlobal(fn.name);
                }
            } else if (d instanceof Decl.Var) {
                Decl.Var v = (Decl.Var) d;
                if (v.symbol.asmLabel == null) {
                    v.symbol.asmLabel = v.isStatic
                            ? LabelMangler.mangleStatic(tuIndex, v.name)
                            : LabelMangler.mangleGlobal(v.name);
                }
            }
        }
        return hasMain;
    }

    private void emitAllGlobals(Decl.TranslationUnit tu) {
        Set<String> emittedGlobals = new HashSet<>();
        for (Decl d : tu.declarations) {
            if (d instanceof Decl.Var) {
                Decl.Var v = (Decl.Var) d;
                if (v.isExtern && v.init == null) continue;
                if (emittedGlobals.add(v.symbol.asmLabel)) {
                    dataEmitter.emitGlobalVar(v);
                }
            }
        }
        for (Decl.Var sl : sema.getStaticLocals()) {
            if (emittedGlobals.add(sl.symbol.asmLabel)) {
                dataEmitter.emitGlobalVar(sl);
            }
        }
    }

    // ---- Functions & ISRs ----

    private void emitFunction(Decl.Function fn) {
        currentFn = fn;
        currentFnLabel = fn.symbol.asmLabel;
        currentRetLabel = mangler.nextLocalLabel("ret_" + currentFnLabel);
        currentPreferredRegs.clear();
        currentSpillOffsets.clear();
        currentHasStackLocals = fn.variadic || fn.returnsViaHiddenPtr;

        List<String> bodyBuf = new ArrayList<>();
        List<String> prevTarget = asm.captureInto(bodyBuf);

        if (fn.variadic) {
            for (int r = 0; r < 6; r++) {
                asm.emitInsn("movq " + RegisterInfo.ARG_REGS_64[r] + ", " + (-48 + r * 8) + "(%rbp)");
            }
        } else {
            int regIdx = 0;
            if (fn.returnsViaHiddenPtr) {
                asm.emitInsn("movq %rdi, -8(%rbp)");
                regIdx = 1;
            }
            for (Decl.Param p : fn.params) {
                if (regIdx >= 6) break;
                if (p.symbol.vreg >= 0) {
                    registerVreg(p.symbol);
                    asm.emitInsn("movq " + RegisterInfo.ARG_REGS_64[regIdx] + ", %v" + p.symbol.vreg);
                } else if (p.symbol.stackOffset < 0) {
                    currentHasStackLocals = true;
                    Type pt = p.symbol.type;
                    if (pt.isStructOrUnion()) {
                        emitCopyStructFromRegToFrame(RegisterInfo.ARG_REGS_64[regIdx], p.symbol.stackOffset, pt.getSize());
                    } else {
                        storeRegToFrame(regIdx, p.symbol.stackOffset, pt.getSize());
                    }
                }
                regIdx++;
            }
        }

        emitStmt(fn.body);
        asm.emitLabel(currentRetLabel);
        asm.restoreTarget(prevTarget);

        LinearScanAllocator.Result alloc = LinearScanAllocator.allocate(
                bodyBuf, currentPreferredRegs, currentSpillOffsets);

        boolean needsFrame = fn.frameSize > 0 && (currentHasStackLocals || alloc.anySpilled);

        asm.emitComment("function " + fn.name);
        asm.emitLabel(currentFnLabel);
        asm.emitInsn("pushq %rbp");
        asm.emitInsn("movq %rsp, %rbp");
        if (needsFrame) {
            asm.emitInsn("subq $" + fn.frameSize + ", %rsp");
        }
        for (String r : alloc.usedCalleeSaved) {
            asm.emitInsn("pushq " + r);
        }
        for (String line : alloc.lines) {
            asm.emitText(line);
        }
        for (int i = alloc.usedCalleeSaved.size() - 1; i >= 0; i--) {
            asm.emitInsn("popq " + alloc.usedCalleeSaved.get(i));
        }
        asm.emitInsn("movq %rbp, %rsp");
        asm.emitInsn("popq %rbp");
        asm.emitInsn("retq");
    }

    private void emitInterruptHandler(Decl.Function fn) {
        currentFn = fn;
        currentFnLabel = fn.symbol.asmLabel;
        currentRetLabel = mangler.nextLocalLabel("iret_" + currentFnLabel);
        IsrEmitter.emitInterruptHandler(this, asm, fn, currentRetLabel, () -> emitStmt(fn.body));
    }

    private void registerVreg(Symbol sym) {
        if (sym.vreg >= 0) {
            currentSpillOffsets.put(sym.vreg, sym.stackOffset);
            if (sym.preferredReg != null) {
                currentPreferredRegs.put(sym.vreg, sym.preferredReg);
            }
        }
    }

    private void storeRegToFrame(int regIdx, int offset, int size) {
        switch (size) {
            case 1: asm.emitInsn("movb " + RegisterInfo.ARG_REGS_8[regIdx] + ", " + offset + "(%rbp)"); break;
            case 2: asm.emitInsn("movw " + RegisterInfo.ARG_REGS_16[regIdx] + ", " + offset + "(%rbp)"); break;
            case 4: asm.emitInsn("movl " + RegisterInfo.ARG_REGS_32[regIdx] + ", " + offset + "(%rbp)"); break;
            default: asm.emitInsn("movq " + RegisterInfo.ARG_REGS_64[regIdx] + ", " + offset + "(%rbp)"); break;
        }
    }

    private void emitCopyStructFromRegToFrame(String srcPtrReg, int dstFrameOffset, int size) {
        int off = 0;
        while (off + 8 <= size) {
            asm.emitInsn("movq " + off + "(" + srcPtrReg + "), %r10");
            asm.emitInsn("movq %r10, " + (dstFrameOffset + off) + "(%rbp)");
            off += 8;
        }
        while (off < size) {
            asm.emitInsn("movb " + off + "(" + srcPtrReg + "), %r10b");
            asm.emitInsn("movb %r10b, " + (dstFrameOffset + off) + "(%rbp)");
            off++;
        }
    }

    // ---- Statements ----

    private void emitStmt(Stmt s) {
        if (s == null) return;
        if (s instanceof Stmt.Block) {
            for (Stmt item : ((Stmt.Block) s).items) {
                emitStmt(item);
            }
        } else if (s instanceof Stmt.DeclStmt) {
            for (Decl d : ((Stmt.DeclStmt) s).decls) {
                if (d instanceof Decl.Var) {
                    Decl.Var v = (Decl.Var) d;
                    if (!v.isStatic && !v.isExtern) {
                        if (v.symbol.vreg >= 0) {
                            registerVreg(v.symbol);
                            if (v.init instanceof Decl.Initializer.ExprInit) {
                                Expr e = ((Decl.Initializer.ExprInit) v.init).expr;
                                emitExpr(e);
                                emitConvert(e.type.decay(), v.symbol.type);
                                asm.emitInsn("movq %rax, %v" + v.symbol.vreg);
                            }
                        } else {
                            currentHasStackLocals = true;
                            if (v.init != null) {
                                emitLocalInit(v.init, v.symbol.type, v.symbol.stackOffset);
                            }
                        }
                    }
                }
            }
        } else if (s instanceof Stmt.ExprStmt) {
            Expr e = ((Stmt.ExprStmt) s).expr;
            if (e != null) emitDiscardedExpr(e);
        } else if (s instanceof Stmt.If) {
            Stmt.If ifs = (Stmt.If) s;
            String elseLbl = mangler.nextLocalLabel("else");
            String endLbl = mangler.nextLocalLabel("endif");
            emitCondBranch(ifs.cond, ifs.elseBranch != null ? elseLbl : endLbl, false);
            emitStmt(ifs.thenBranch);
            if (ifs.elseBranch != null) {
                asm.emitInsn("jmp " + endLbl);
                asm.emitLabel(elseLbl);
                emitStmt(ifs.elseBranch);
            }
            asm.emitLabel(endLbl);
        } else if (s instanceof Stmt.While) {
            Stmt.While ws = (Stmt.While) s;
            String startLbl = mangler.nextLocalLabel("while");
            String endLbl = mangler.nextLocalLabel("endwhile");
            breakLabels.push(endLbl);
            continueLabels.push(startLbl);
            asm.emitLabel(startLbl);
            emitCondBranch(ws.cond, endLbl, false);
            emitStmt(ws.body);
            asm.emitInsn("jmp " + startLbl);
            asm.emitLabel(endLbl);
            continueLabels.pop();
            breakLabels.pop();
        } else if (s instanceof Stmt.DoWhile) {
            Stmt.DoWhile dw = (Stmt.DoWhile) s;
            String startLbl = mangler.nextLocalLabel("do");
            String condLbl = mangler.nextLocalLabel("docond");
            String endLbl = mangler.nextLocalLabel("enddo");
            breakLabels.push(endLbl);
            continueLabels.push(condLbl);
            asm.emitLabel(startLbl);
            emitStmt(dw.body);
            asm.emitLabel(condLbl);
            emitCondBranch(dw.cond, startLbl, true);
            asm.emitLabel(endLbl);
            continueLabels.pop();
            breakLabels.pop();
        } else if (s instanceof Stmt.For) {
            Stmt.For fs = (Stmt.For) s;
            String startLbl = mangler.nextLocalLabel("for");
            String contLbl = mangler.nextLocalLabel("forcont");
            String endLbl = mangler.nextLocalLabel("endfor");
            if (fs.initStmt != null) emitStmt(fs.initStmt);
            breakLabels.push(endLbl);
            continueLabels.push(contLbl);
            asm.emitLabel(startLbl);
            if (fs.cond != null) emitCondBranch(fs.cond, endLbl, false);
            emitStmt(fs.body);
            asm.emitLabel(contLbl);
            if (fs.post != null) emitDiscardedExpr(fs.post);
            asm.emitInsn("jmp " + startLbl);
            asm.emitLabel(endLbl);
            continueLabels.pop();
            breakLabels.pop();
        } else if (s instanceof Stmt.Switch) {
            Stmt.Switch sw = (Stmt.Switch) s;
            String endLbl = mangler.nextLocalLabel("endswitch");
            emitExpr(sw.expr);
            for (Stmt.Case cs : sw.cases) {
                cs.label = mangler.nextLocalLabel("case");
                asm.emitInsn("movq $" + cs.resolvedValue + ", %rcx");
                asm.emitInsn("cmpq %rcx, %rax");
                asm.emitInsn("jz " + cs.label);
            }
            if (sw.defaultCase != null) {
                sw.defaultCase.label = mangler.nextLocalLabel("default");
                asm.emitInsn("jmp " + sw.defaultCase.label);
            } else {
                asm.emitInsn("jmp " + endLbl);
            }
            breakLabels.push(endLbl);
            emitStmt(sw.body);
            asm.emitLabel(endLbl);
            breakLabels.pop();
        } else if (s instanceof Stmt.Case) {
            Stmt.Case cs = (Stmt.Case) s;
            asm.emitLabel(cs.label);
            emitStmt(cs.stmt);
        } else if (s instanceof Stmt.Default) {
            Stmt.Default ds = (Stmt.Default) s;
            asm.emitLabel(ds.label);
            emitStmt(ds.stmt);
        } else if (s instanceof Stmt.Break) {
            asm.emitInsn("jmp " + breakLabels.peek());
        } else if (s instanceof Stmt.Continue) {
            asm.emitInsn("jmp " + continueLabels.peek());
        } else if (s instanceof Stmt.Return) {
            Stmt.Return rs = (Stmt.Return) s;
            if (rs.expr != null) {
                Type retType = currentFn.resolvedType.getBase();
                if (currentFn.returnsViaHiddenPtr) {
                    emitAddr(rs.expr);
                    asm.emitInsn("movq %rax, %rsi");
                    asm.emitInsn("movq -8(%rbp), %rdi");
                    emitMemcpyConst(retType.getSize());
                    asm.emitInsn("movq -8(%rbp), %rax");
                } else if (retType.isStructOrUnion()) {
                    emitAddr(rs.expr);
                    emitLoadFromRax(retType);
                } else {
                    emitExpr(rs.expr);
                    emitConvert(rs.expr.type.decay(), retType);
                }
            }
            asm.emitInsn("jmp " + currentRetLabel);
        } else if (s instanceof Stmt.Goto) {
            asm.emitInsn("jmp " + LabelMangler.mangleGotoLabel(currentFnLabel, ((Stmt.Goto) s).label));
        } else if (s instanceof Stmt.Label) {
            Stmt.Label lbl = (Stmt.Label) s;
            asm.emitLabel(LabelMangler.mangleGotoLabel(currentFnLabel, lbl.name));
            emitStmt(lbl.stmt);
        } else if (s instanceof Stmt.InlineAsm) {
            inlineAsmEmitter.emit((Stmt.InlineAsm) s);
        }
    }

    private void emitLocalInit(Decl.Initializer init, Type t, int frameOffset) {
        if (init instanceof Decl.Initializer.ExprInit) {
            Expr e = ((Decl.Initializer.ExprInit) init).expr;
            if (t.isArray() && t.getBase().getKind() == Type.Kind.CHAR && e instanceof Expr.StringLit) {
                emitZeroFrame(frameOffset, t.getSize());
                byte[] sb = ((Expr.StringLit) e).bytes;
                for (int i = 0; i < sb.length && i < t.getSize(); i++) {
                    asm.emitInsn("movb $" + (sb[i] & 0xFF) + ", " + (frameOffset + i) + "(%rbp)");
                }
                return;
            }
            if (t.isStructOrUnion()) {
                emitAddr(e);
                asm.emitInsn("movq %rax, %rsi");
                asm.emitInsn("leaq " + frameOffset + "(%rbp), %rdi");
                emitMemcpyConst(t.getSize());
                return;
            }
            emitExpr(e);
            emitConvert(e.type.decay(), t);
            asm.emitInsn("leaq " + frameOffset + "(%rbp), %rcx");
            emitStoreRaxToRcx(t);
            return;
        }
        if (init instanceof Decl.Initializer.InitList) {
            emitZeroFrame(frameOffset, t.getSize());
            emitLocalInitList((Decl.Initializer.InitList) init, t, frameOffset);
        }
    }

    private void emitLocalInitList(Decl.Initializer.InitList list, Type t, int baseOffset) {
        int idx = 0;
        for (Decl.Initializer.ListEntry entry : list.entries) {
            if (!entry.designators.isEmpty()) {
                Type curT = t;
                int curOff = baseOffset;
                Type.Field lastField = null;
                for (Decl.Initializer.Designator d : entry.designators) {
                    if (d.fieldName != null) {
                        Type.Field f = curT.findField(d.fieldName);
                        curOff += f.offset;
                        curT = f.type;
                        lastField = f;
                    } else {
                        int i = (int) ConstantEvaluator.eval(d.indexExpr, sema);
                        curOff += i * curT.getBase().getSize();
                        curT = curT.getBase();
                        lastField = null;
                    }
                }
                if (lastField != null && lastField.isBitfield() && entry.value instanceof Decl.Initializer.ExprInit) {
                    emitExpr(((Decl.Initializer.ExprInit) entry.value).expr);
                    asm.emitInsn("leaq " + curOff + "(%rbp), %rcx");
                    emitStoreBitfieldRaxToRcx(lastField);
                } else {
                    emitLocalInit(entry.value, curT, curOff);
                }
            } else {
                if (t.isArray()) {
                    emitLocalInit(entry.value, t.getBase(), baseOffset + idx * t.getBase().getSize());
                } else if (t.isStructOrUnion() && t.getFields() != null && idx < t.getFields().size()) {
                    Type.Field f = t.getFields().get(idx);
                    if (f.isBitfield() && entry.value instanceof Decl.Initializer.ExprInit) {
                        emitExpr(((Decl.Initializer.ExprInit) entry.value).expr);
                        asm.emitInsn("leaq " + (baseOffset + f.offset) + "(%rbp), %rcx");
                        emitStoreBitfieldRaxToRcx(f);
                    } else {
                        emitLocalInit(entry.value, f.type, baseOffset + f.offset);
                    }
                }
            }
            idx++;
        }
    }

    private void emitZeroFrame(int frameOffset, int size) {
        int off = 0;
        while (off + 8 <= size) {
            asm.emitInsn("movq $0, " + (frameOffset + off) + "(%rbp)");
            off += 8;
        }
        while (off < size) {
            asm.emitInsn("movb $0, " + (frameOffset + off) + "(%rbp)");
            off++;
        }
    }

    private void emitMemcpyConst(int size) {
        if (size <= 0) return;
        int qwords = size / 8;
        int rem = size % 8;
        asm.emitInsn("pushq %rdi");
        if (qwords > 0) {
            if (rem > 0) asm.emitInsn("pushq %rsi");
            asm.emitInsn("movq $" + qwords + ", %rcx");
            asm.emitInsn("movsq");
            if (rem > 0) {
                asm.emitInsn("popq %rsi");
                asm.emitInsn("movq (%rsp), %rdi");
                asm.emitInsn("addq $" + (qwords * 8) + ", %rsi");
                asm.emitInsn("addq $" + (qwords * 8) + ", %rdi");
            }
        }
        if (rem > 0) {
            asm.emitInsn("movq $" + rem + ", %rcx");
            asm.emitInsn("movsb");
        }
        asm.emitInsn("popq %rdi");
    }

    private void emitDiscardedExpr(Expr e) {
        Expr target = null;
        String op = null;
        if (e instanceof Expr.PostIncDec) {
            target = ((Expr.PostIncDec) e).operand;
            op = ((Expr.PostIncDec) e).op;
        } else if (e instanceof Expr.Unary && (((Expr.Unary) e).op.equals("++") || ((Expr.Unary) e).op.equals("--"))) {
            target = ((Expr.Unary) e).operand;
            op = ((Expr.Unary) e).op;
        }
        if (target instanceof Expr.Ident) {
            Expr.Ident id = (Expr.Ident) target;
            if (id.symbol != null && id.type != null && (id.type.isInteger() || id.type.isPointer()) && !id.type.isBool()) {
                int step = id.type.isPointer() ? Math.max(1, id.type.getBase().getSize()) : 1;
                if (id.symbol.vreg >= 0) {
                    asm.emitInsn((op.equals("++") ? "addq" : "subq") + " $" + step + ", %v" + id.symbol.vreg);
                    return;
                }
                if (id.symbol.kind == Symbol.Kind.LOCAL_VAR || id.symbol.kind == Symbol.Kind.PARAM) {
                    String suf = RegisterInfo.sizeSuffix(id.type.getSize());
                    asm.emitInsn((op.equals("++") ? "add" : "sub") + suf + " $" + step + ", " + id.symbol.stackOffset + "(%rbp)");
                    return;
                }
            }
        }
        emitExpr(e);
    }

    // ---- Direct Conditional Branching ----

    private void emitCondBranch(Expr cond, String target, boolean branchOnTrue) {
        if (cond instanceof Expr.Unary && ((Expr.Unary) cond).op.equals("!")) {
            emitCondBranch(((Expr.Unary) cond).operand, target, !branchOnTrue);
            return;
        }
        if (cond instanceof Expr.Binary) {
            Expr.Binary b = (Expr.Binary) cond;
            if (b.op.equals("&&")) {
                if (!branchOnTrue) {
                    emitCondBranch(b.left, target, false);
                    emitCondBranch(b.right, target, false);
                } else {
                    String skip = mangler.nextLocalLabel("and_skip");
                    emitCondBranch(b.left, skip, false);
                    emitCondBranch(b.right, target, true);
                    asm.emitLabel(skip);
                }
                return;
            }
            if (b.op.equals("||")) {
                if (branchOnTrue) {
                    emitCondBranch(b.left, target, true);
                    emitCondBranch(b.right, target, true);
                } else {
                    String skip = mangler.nextLocalLabel("or_skip");
                    emitCondBranch(b.left, skip, true);
                    emitCondBranch(b.right, target, false);
                    asm.emitLabel(skip);
                }
                return;
            }
            if (isComparisonOp(b.op)) {
                emitCompareAndJump(b.left, b.right, branchOnTrue ? b.op : invertCmpOp(b.op), target);
                return;
            }
        }
        emitExpr(cond);
        asm.emitInsn("cmpq $0, %rax");
        asm.emitInsn((branchOnTrue ? "jnz " : "jz ") + target);
    }

    private void emitCompareAndJump(Expr left, Expr right, String op, String target) {
        Type lt = left.type.decay();
        Type rt = right.type.decay();
        Type common = (lt.isPointer() || rt.isPointer())
                ? Type.ULONG
                : Type.usualArithmeticConversion(lt, rt);
        boolean unsignedCmp = !common.isSigned();

        if (unsignedCmp && right instanceof Expr.IntLit && ((Expr.IntLit) right).value == 0L) {
            switch (op) {
                case ">":
                case "!=":
                    emitExpr(left);
                    emitConvert(lt, common);
                    asm.emitInsn("cmpq $0, %rax");
                    asm.emitInsn("jnz " + target);
                    return;
                case "<=":
                case "==":
                    emitExpr(left);
                    emitConvert(lt, common);
                    asm.emitInsn("cmpq $0, %rax");
                    asm.emitInsn("jz " + target);
                    return;
                case ">=":
                    emitExpr(left);
                    asm.emitInsn("jmp " + target);
                    return;
                case "<":
                    emitExpr(left);
                    return;
                default:
                    break;
            }
        }

        if ((!unsignedCmp || op.equals("==") || op.equals("!="))
                && right instanceof Expr.IntLit && fitsInt32(((Expr.IntLit) right).value)) {
            emitExpr(left);
            emitConvert(lt, common);
            asm.emitInsn("cmpq $" + ((Expr.IntLit) right).value + ", %rax");
            asm.emitInsn(pickJcc(op, false) + " " + target);
            return;
        }

        emitExpr(left);
        emitConvert(lt, common);
        asm.emitInsn("pushq %rax");
        emitExpr(right);
        emitConvert(rt, common);
        asm.emitInsn("popq %rcx");

        if (unsignedCmp && common.getSize() == 8 && !op.equals("==") && !op.equals("!=")) {
            String sameSignLbl = mangler.nextLocalLabel("ucmp_same");
            String fallLbl = mangler.nextLocalLabel("ucmp_fall");
            asm.emitInsn("movq %rcx, %r10");
            asm.emitInsn("xorq %rax, %r10");
            asm.emitInsn("cmpq $0, %r10");
            asm.emitInsn("jns " + sameSignLbl);
            asm.emitInsn("cmpq $0, %rcx");
            asm.emitInsn(((op.equals(">") || op.equals(">=")) ? "js " : "jns ") + target);
            asm.emitInsn("jmp " + fallLbl);
            asm.emitLabel(sameSignLbl);
            asm.emitInsn("movq $1, %r10");
            asm.emitInsn("shlq $63, %r10");
            asm.emitInsn("notq %r10");
            asm.emitInsn("andq %r10, %rcx");
            asm.emitInsn("andq %r10, %rax");
            asm.emitInsn("cmpq %rax, %rcx");
            asm.emitInsn(pickJcc(op, false) + " " + target);
            asm.emitLabel(fallLbl);
            return;
        }

        asm.emitInsn("cmpq %rax, %rcx");
        asm.emitInsn(pickJcc(op, unsignedCmp) + " " + target);
    }

    // ---- Expressions (package-private for helper emitters) ----

    void emitExpr(Expr expr) {
        if (expr instanceof Expr.IntLit) {
            emitLoadImm64(((Expr.IntLit) expr).value, "%rax");
            return;
        }
        if (expr instanceof Expr.StringLit) {
            asm.emitInsn("movq $" + dataEmitter.internString(((Expr.StringLit) expr).bytes) + ", %rax");
            return;
        }
        if (expr instanceof Expr.Ident) {
            Expr.Ident id = (Expr.Ident) expr;
            if (id.isEnumConst) {
                asm.emitInsn("movq $" + id.enumValue + ", %rax");
                return;
            }
            if (id.symbol != null && id.symbol.vreg >= 0) {
                asm.emitInsn("movq %v" + id.symbol.vreg + ", %rax");
                return;
            }
            if (id.type.isArray() || id.type.isFunction()) {
                emitAddr(id);
                return;
            }
            emitAddr(id);
            emitLoadFromRax(id.type);
            return;
        }
        if (expr instanceof Expr.Generic) {
            emitExpr(((Expr.Generic) expr).selectedExpr);
            return;
        }
        if (expr instanceof Expr.SizeofType) {
            asm.emitInsn("movq $" + ((Expr.SizeofType) expr).targetType.resolvedType.getSize() + ", %rax");
            return;
        }
        if (expr instanceof Expr.SizeofExpr) {
            asm.emitInsn("movq $" + ((Expr.SizeofExpr) expr).expr.type.getSize() + ", %rax");
            return;
        }
        if (expr instanceof Expr.AlignofType) {
            asm.emitInsn("movq $" + ((Expr.AlignofType) expr).targetType.resolvedType.getAlignment() + ", %rax");
            return;
        }
        if (expr instanceof Expr.Cast) {
            Expr.Cast c = (Expr.Cast) expr;
            emitExpr(c.expr);
            if (!c.type.isVoid()) emitConvert(c.expr.type.decay(), c.type);
            return;
        }
        if (expr instanceof Expr.CompoundLit) {
            currentHasStackLocals = true;
            Expr.CompoundLit cl = (Expr.CompoundLit) expr;
            emitLocalInit(cl.initializer, cl.type, cl.stackOffset);
            asm.emitInsn("leaq " + cl.stackOffset + "(%rbp), %rax");
            if (!cl.type.isArray() && !cl.type.isStructOrUnion()) emitLoadFromRax(cl.type);
            return;
        }
        if (expr instanceof Expr.Unary) { emitUnary((Expr.Unary) expr); return; }
        if (expr instanceof Expr.PostIncDec) { emitPostIncDec((Expr.PostIncDec) expr); return; }
        if (expr instanceof Expr.Binary) { emitBinary((Expr.Binary) expr); return; }
        if (expr instanceof Expr.Assign) { emitAssign((Expr.Assign) expr); return; }
        if (expr instanceof Expr.Ternary) {
            Expr.Ternary t = (Expr.Ternary) expr;
            String elseLbl = mangler.nextLocalLabel("tern_else");
            String endLbl = mangler.nextLocalLabel("tern_end");
            emitCondBranch(t.cond, elseLbl, false);
            emitExpr(t.thenExpr);
            asm.emitInsn("jmp " + endLbl);
            asm.emitLabel(elseLbl);
            emitExpr(t.elseExpr);
            asm.emitLabel(endLbl);
            return;
        }
        if (expr instanceof Expr.Comma) {
            Expr.Comma c = (Expr.Comma) expr;
            emitExpr(c.left);
            emitExpr(c.right);
            return;
        }
        if (expr instanceof Expr.Index) {
            emitAddr(expr);
            if (!expr.type.isArray() && !expr.type.isStructOrUnion()) emitLoadFromRax(expr.type);
            return;
        }
        if (expr instanceof Expr.Member) {
            Expr.Member m = (Expr.Member) expr;
            emitAddr(m);
            if (m.resolvedField.isBitfield()) {
                emitLoadFromRax(m.resolvedField.type);
                emitExtractBitfield(m.resolvedField);
            } else if (!expr.type.isArray() && !expr.type.isStructOrUnion()) {
                emitLoadFromRax(expr.type);
            }
            return;
        }
        if (expr instanceof Expr.VaArg) {
            builtinEmitter.emitVaArg((Expr.VaArg) expr);
            return;
        }
        if (expr instanceof Expr.Call) {
            emitCall((Expr.Call) expr);
            return;
        }
        throw new CompileException(expr.location, "unsupported expression in codegen: " + expr.getClass().getSimpleName());
    }

    void emitAddr(Expr expr) {
        if (expr instanceof Expr.Ident) {
            Symbol sym = ((Expr.Ident) expr).symbol;
            if (sym.kind == Symbol.Kind.LOCAL_VAR || sym.kind == Symbol.Kind.PARAM) {
                asm.emitInsn("leaq " + sym.stackOffset + "(%rbp), %rax");
            } else {
                asm.emitInsn("movq $" + sym.asmLabel + ", %rax");
            }
            return;
        }
        if (expr instanceof Expr.Unary && ((Expr.Unary) expr).op.equals("*")) {
            emitExpr(((Expr.Unary) expr).operand);
            return;
        }
        if (expr instanceof Expr.Index) {
            Expr.Index idx = (Expr.Index) expr;
            Type at = idx.array.type.decay();
            Expr ptrExpr = at.isPointer() ? idx.array : idx.index;
            Expr offExpr = at.isPointer() ? idx.index : idx.array;
            int elemSize = Math.max(1, expr.type.getSize());
            emitExpr(ptrExpr);
            asm.emitInsn("pushq %rax");
            emitExpr(offExpr);
            if (elemSize > 1) emitScaleRax(elemSize);
            asm.emitInsn("popq %rcx");
            asm.emitInsn("addq %rcx, %rax");
            return;
        }
        if (expr instanceof Expr.Member) {
            Expr.Member m = (Expr.Member) expr;
            if (m.arrow) emitExpr(m.base);
            else emitAddr(m.base);
            if (m.resolvedField.offset != 0) {
                asm.emitInsn("addq $" + m.resolvedField.offset + ", %rax");
            }
            return;
        }
        if (expr instanceof Expr.CompoundLit) {
            currentHasStackLocals = true;
            Expr.CompoundLit cl = (Expr.CompoundLit) expr;
            emitLocalInit(cl.initializer, cl.type, cl.stackOffset);
            asm.emitInsn("leaq " + cl.stackOffset + "(%rbp), %rax");
            return;
        }
        if (expr instanceof Expr.Generic) {
            emitAddr(((Expr.Generic) expr).selectedExpr);
            return;
        }
        throw new CompileException(expr.location, "expression is not an lvalue");
    }

    void emitLoadFromRax(Type t) {
        switch (t.getKind()) {
            case BOOL:  asm.emitInsn("movzbq (%rax), %rax"); break;
            case CHAR:  asm.emitInsn((t.isSigned() ? "movsbq" : "movzbq") + " (%rax), %rax"); break;
            case SHORT: asm.emitInsn((t.isSigned() ? "movswq" : "movzwq") + " (%rax), %rax"); break;
            case INT:   asm.emitInsn((t.isSigned() ? "movslq" : "movzlq") + " (%rax), %rax"); break;
            default:    asm.emitInsn("movq (%rax), %rax"); break;
        }
    }

    void emitStoreRaxToRcx(Type t) {
        switch (t.getSize()) {
            case 1: asm.emitInsn("movb %al, (%rcx)"); break;
            case 2: asm.emitInsn("movw %ax, (%rcx)"); break;
            case 4: asm.emitInsn("movl %eax, (%rcx)"); break;
            default: asm.emitInsn("movq %rax, (%rcx)"); break;
        }
    }

    void emitConvert(Type from, Type to) {
        if (to.isVoid()) return;
        if (to.isBool()) {
            String zLbl = mangler.nextLocalLabel("bool0");
            String dLbl = mangler.nextLocalLabel("boold");
            asm.emitInsn("cmpq $0, %rax");
            asm.emitInsn("jz " + zLbl);
            asm.emitInsn("movq $1, %rax");
            asm.emitInsn("jmp " + dLbl);
            asm.emitLabel(zLbl);
            asm.emitInsn("xorq %rax, %rax");
            asm.emitLabel(dLbl);
            return;
        }
        switch (to.getKind()) {
            case CHAR:  asm.emitInsn((to.isSigned() ? "movsbq" : "movzbq") + " %al, %rax"); break;
            case SHORT: asm.emitInsn((to.isSigned() ? "movswq" : "movzwq") + " %ax, %rax"); break;
            case INT:   asm.emitInsn((to.isSigned() ? "movslq" : "movzlq") + " %eax, %rax"); break;
            default: break;
        }
    }

    // ---- Bitfields ----

    private void emitExtractBitfield(Type.Field f) {
        if (f.bitWidth >= 64) return;
        int leftShift = 64 - f.bitOffset - f.bitWidth;
        int rightShift = 64 - f.bitWidth;
        if (leftShift > 0) asm.emitInsn("shlq $" + leftShift + ", %rax");
        if (rightShift > 0) asm.emitInsn((f.type.isSigned() ? "sarq" : "shrq") + " $" + rightShift + ", %rax");
        if (f.type.isBool()) emitConvert(Type.ULONG, Type.BOOL);
    }

    private void emitStoreBitfieldRaxToRcx(Type.Field f) {
        long valMask = (f.bitWidth == 64) ? -1L : ((1L << f.bitWidth) - 1L);
        long clearMask = ~(valMask << f.bitOffset);

        emitLoadImm64(valMask, "%r11");
        asm.emitInsn("andq %r11, %rax");
        asm.emitInsn("movq %rax, %r10");
        if (f.bitOffset > 0) asm.emitInsn("shlq $" + f.bitOffset + ", %r10");

        asm.emitInsn("pushq %rax");
        asm.emitInsn("movq %rcx, %rax");
        emitLoadFromRax(f.type);
        asm.emitInsn("movq %rax, %rdx");
        emitLoadImm64(clearMask, "%r11");
        asm.emitInsn("andq %r11, %rdx");
        asm.emitInsn("orq %r10, %rdx");
        asm.emitInsn("movq %rdx, %rax");
        emitStoreRaxToRcx(f.type);
        asm.emitInsn("popq %rax");

        if (f.type.isSigned() && f.bitWidth < 64) {
            int s = 64 - f.bitWidth;
            asm.emitInsn("shlq $" + s + ", %rax");
            asm.emitInsn("sarq $" + s + ", %rax");
        }
    }

    private static Type.Field getBitfieldTarget(Expr target) {
        if (target instanceof Expr.Member) {
            Expr.Member m = (Expr.Member) target;
            if (m.resolvedField != null && m.resolvedField.isBitfield()) return m.resolvedField;
        }
        return null;
    }

    // ---- Unary, Binary, Assignment, Calls ----

    private void emitUnary(Expr.Unary u) {
        switch (u.op) {
            case "&": emitAddr(u.operand); break;
            case "*":
                emitExpr(u.operand);
                if (!u.type.isArray() && !u.type.isStructOrUnion() && !u.type.isFunction()) emitLoadFromRax(u.type);
                break;
            case "+": emitExpr(u.operand); break;
            case "-":
                emitExpr(u.operand);
                asm.emitInsn("negq %rax");
                emitConvert(Type.LONG, u.type);
                break;
            case "~":
                emitExpr(u.operand);
                asm.emitInsn("notq %rax");
                emitConvert(Type.LONG, u.type);
                break;
            case "!": {
                emitExpr(u.operand);
                String tLbl = mangler.nextLocalLabel("not1");
                String eLbl = mangler.nextLocalLabel("note");
                asm.emitInsn("cmpq $0, %rax");
                asm.emitInsn("jz " + tLbl);
                asm.emitInsn("xorq %rax, %rax");
                asm.emitInsn("jmp " + eLbl);
                asm.emitLabel(tLbl);
                asm.emitInsn("movq $1, %rax");
                asm.emitLabel(eLbl);
                break;
            }
            case "++":
            case "--": {
                int step = u.type.isPointer() ? Math.max(1, u.type.getBase().getSize()) : 1;
                if (u.operand instanceof Expr.Ident && ((Expr.Ident) u.operand).symbol != null
                        && ((Expr.Ident) u.operand).symbol.vreg >= 0) {
                    int vreg = ((Expr.Ident) u.operand).symbol.vreg;
                    asm.emitInsn("movq %v" + vreg + ", %rax");
                    asm.emitInsn((u.op.equals("++") ? "addq" : "subq") + " $" + step + ", %rax");
                    emitConvert(Type.LONG, u.type);
                    asm.emitInsn("movq %rax, %v" + vreg);
                    break;
                }
                Type.Field bf = getBitfieldTarget(u.operand);
                emitAddr(u.operand);
                asm.emitInsn("pushq %rax");
                emitLoadFromRax(u.type);
                if (bf != null) emitExtractBitfield(bf);
                asm.emitInsn((u.op.equals("++") ? "addq" : "subq") + " $" + step + ", %rax");
                if (bf != null) {
                    asm.emitInsn("popq %rcx");
                    emitStoreBitfieldRaxToRcx(bf);
                } else {
                    emitConvert(Type.LONG, u.type);
                    asm.emitInsn("popq %rcx");
                    emitStoreRaxToRcx(u.type);
                }
                break;
            }
            default:
                throw new CompileException(u.location, "unhandled unary op: " + u.op);
        }
    }

    private void emitPostIncDec(Expr.PostIncDec p) {
        int step = p.type.isPointer() ? Math.max(1, p.type.getBase().getSize()) : 1;
        if (p.operand instanceof Expr.Ident && ((Expr.Ident) p.operand).symbol != null
                && ((Expr.Ident) p.operand).symbol.vreg >= 0) {
            int vreg = ((Expr.Ident) p.operand).symbol.vreg;
            asm.emitInsn("movq %v" + vreg + ", %rax");
            asm.emitInsn("pushq %rax");
            asm.emitInsn((p.op.equals("++") ? "addq" : "subq") + " $" + step + ", %rax");
            emitConvert(Type.LONG, p.type);
            asm.emitInsn("movq %rax, %v" + vreg);
            asm.emitInsn("popq %rax");
            return;
        }
        Type.Field bf = getBitfieldTarget(p.operand);
        emitAddr(p.operand);
        asm.emitInsn("pushq %rax");
        emitLoadFromRax(p.type);
        if (bf != null) emitExtractBitfield(bf);
        asm.emitInsn("pushq %rax");
        asm.emitInsn((p.op.equals("++") ? "addq" : "subq") + " $" + step + ", %rax");
        if (bf != null) {
            asm.emitInsn("movq 8(%rsp), %rcx");
            emitStoreBitfieldRaxToRcx(bf);
        } else {
            emitConvert(Type.LONG, p.type);
            asm.emitInsn("movq 8(%rsp), %rcx");
            emitStoreRaxToRcx(p.type);
        }
        asm.emitInsn("popq %rax");
        asm.emitInsn("addq $8, %rsp");
    }

    private void emitBinary(Expr.Binary b) {
        if (b.op.equals("&&") || b.op.equals("||")) {
            String fLbl = mangler.nextLocalLabel(b.op.equals("&&") ? "and0" : "or1");
            String eLbl = mangler.nextLocalLabel(b.op.equals("&&") ? "ande" : "ore");
            if (b.op.equals("&&")) {
                emitCondBranch(b.left, fLbl, false);
                emitCondBranch(b.right, fLbl, false);
                asm.emitInsn("movq $1, %rax");
                asm.emitInsn("jmp " + eLbl);
                asm.emitLabel(fLbl);
                asm.emitInsn("xorq %rax, %rax");
            } else {
                emitCondBranch(b.left, fLbl, true);
                emitCondBranch(b.right, fLbl, true);
                asm.emitInsn("xorq %rax, %rax");
                asm.emitInsn("jmp " + eLbl);
                asm.emitLabel(fLbl);
                asm.emitInsn("movq $1, %rax");
            }
            asm.emitLabel(eLbl);
            return;
        }

        Type lt = b.left.type.decay();
        Type rt = b.right.type.decay();

        if (b.op.equals("+") && (lt.isPointer() || rt.isPointer())) {
            Expr ptrE = lt.isPointer() ? b.left : b.right;
            Expr intE = lt.isPointer() ? b.right : b.left;
            int scale = Math.max(1, (lt.isPointer() ? lt : rt).getBase().getSize());
            emitExpr(ptrE);
            asm.emitInsn("pushq %rax");
            emitExpr(intE);
            emitScaleRax(scale);
            asm.emitInsn("popq %rcx");
            asm.emitInsn("addq %rcx, %rax");
            return;
        }
        if (b.op.equals("-") && lt.isPointer() && rt.isInteger()) {
            int scale = Math.max(1, lt.getBase().getSize());
            emitExpr(b.left);
            asm.emitInsn("pushq %rax");
            emitExpr(b.right);
            emitScaleRax(scale);
            asm.emitInsn("movq %rax, %rcx");
            asm.emitInsn("popq %rax");
            asm.emitInsn("subq %rcx, %rax");
            return;
        }
        if (b.op.equals("-") && lt.isPointer() && rt.isPointer()) {
            int scale = Math.max(1, lt.getBase().getSize());
            emitExpr(b.left);
            asm.emitInsn("pushq %rax");
            emitExpr(b.right);
            asm.emitInsn("movq %rax, %rcx");
            asm.emitInsn("popq %rax");
            asm.emitInsn("subq %rcx, %rax");
            if (scale > 1) {
                asm.emitInsn("movq %rax, %rdx");
                asm.emitInsn("sarq $63, %rdx");
                asm.emitInsn("movq $" + scale + ", %rcx");
                asm.emitInsn("idivq %rcx");
            }
            return;
        }

        if (b.op.equals("<<") || b.op.equals(">>")) {
            Type resT = b.type;
            boolean is32 = resT.getSize() <= 4;
            String op = b.op.equals("<<") ? "shl" : (resT.isSigned() ? "sar" : "shr");
            if (b.right instanceof Expr.IntLit) {
                long k = ((Expr.IntLit) b.right).value & (is32 ? 31 : 63);
                emitExpr(b.left);
                if (k > 0) {
                    if (is32) {
                        asm.emitInsn(op + "l $" + k + ", %eax");
                        emitConvert(resT, resT);
                    } else {
                        asm.emitInsn(op + "q $" + k + ", %rax");
                    }
                }
            } else {
                emitExpr(b.left);
                asm.emitInsn("pushq %rax");
                emitExpr(b.right);
                asm.emitInsn("movq %rax, %rcx");
                asm.emitInsn("popq %rax");
                if (is32) {
                    asm.emitInsn("andq $31, %rcx");
                    asm.emitInsn(op + "l %cl, %eax");
                    emitConvert(resT, resT);
                } else {
                    asm.emitInsn(op + "q %cl, %rax");
                }
            }
            return;
        }

        if (isComparisonOp(b.op)) {
            String tLbl = mangler.nextLocalLabel("cmp1");
            String eLbl = mangler.nextLocalLabel("cmpe");
            emitCompareAndJump(b.left, b.right, b.op, tLbl);
            asm.emitInsn("xorq %rax, %rax");
            asm.emitInsn("jmp " + eLbl);
            asm.emitLabel(tLbl);
            asm.emitInsn("movq $1, %rax");
            asm.emitLabel(eLbl);
            return;
        }

        Type common = b.type;
        if ((b.op.equals("+") || b.op.equals("-") || b.op.equals("&") || b.op.equals("|") || b.op.equals("^"))
                && b.right instanceof Expr.IntLit && fitsInt32(((Expr.IntLit) b.right).value)) {
            long imm = ((Expr.IntLit) b.right).value;
            emitExpr(b.left);
            emitConvert(lt, common);
            switch (b.op) {
                case "+": asm.emitInsn("addq $" + imm + ", %rax"); break;
                case "-": asm.emitInsn("subq $" + imm + ", %rax"); break;
                case "&": asm.emitInsn("andq $" + imm + ", %rax"); break;
                case "|": asm.emitInsn("orq $" + imm + ", %rax"); break;
                case "^": asm.emitInsn("xorq $" + imm + ", %rax"); break;
            }
            emitConvert(Type.LONG, common);
            return;
        }

        emitExpr(b.left);
        emitConvert(lt, common);
        asm.emitInsn("pushq %rax");
        emitExpr(b.right);
        emitConvert(rt, common);
        asm.emitInsn("movq %rax, %rcx");
        asm.emitInsn("popq %rax");
        emitCompoundOp(b.op, common, b.location);
        emitConvert(Type.LONG, common);
    }

    private void emitAssign(Expr.Assign a) {
        Type t = a.target.type;
        if (a.target instanceof Expr.Ident && ((Expr.Ident) a.target).symbol != null
                && ((Expr.Ident) a.target).symbol.vreg >= 0) {
            int vreg = ((Expr.Ident) a.target).symbol.vreg;
            if (a.op.equals("=")) {
                emitExpr(a.value);
                emitConvert(a.value.type.decay(), t);
                asm.emitInsn("movq %rax, %v" + vreg);
                return;
            }
            String binOp = a.op.substring(0, a.op.length() - 1);
            emitExpr(a.value);
            if ((binOp.equals("+") || binOp.equals("-")) && t.isPointer()) {
                emitScaleRax(Math.max(1, t.getBase().getSize()));
            }
            asm.emitInsn("movq %rax, %rcx");
            asm.emitInsn("movq %v" + vreg + ", %rax");
            emitCompoundOp(binOp, t, a.location);
            emitConvert(Type.LONG, t);
            asm.emitInsn("movq %rax, %v" + vreg);
            return;
        }

        Type.Field bf = getBitfieldTarget(a.target);
        if (a.op.equals("=")) {
            if (t.isStructOrUnion()) {
                emitAddr(a.target);
                asm.emitInsn("pushq %rax");
                emitAddr(a.value);
                asm.emitInsn("movq %rax, %rsi");
                asm.emitInsn("popq %rdi");
                emitMemcpyConst(t.getSize());
                asm.emitInsn("movq %rdi, %rax");
                return;
            }
            emitAddr(a.target);
            asm.emitInsn("pushq %rax");
            emitExpr(a.value);
            if (bf != null) {
                asm.emitInsn("popq %rcx");
                emitStoreBitfieldRaxToRcx(bf);
            } else {
                emitConvert(a.value.type.decay(), t);
                asm.emitInsn("popq %rcx");
                emitStoreRaxToRcx(t);
            }
            return;
        }

        String binOp = a.op.substring(0, a.op.length() - 1);
        emitAddr(a.target);
        asm.emitInsn("pushq %rax");
        emitLoadFromRax(t);
        if (bf != null) emitExtractBitfield(bf);
        asm.emitInsn("pushq %rax");
        emitExpr(a.value);
        if ((binOp.equals("+") || binOp.equals("-")) && t.isPointer()) {
            emitScaleRax(Math.max(1, t.getBase().getSize()));
        }
        asm.emitInsn("movq %rax, %rcx");
        asm.emitInsn("popq %rax");
        emitCompoundOp(binOp, t, a.location);
        if (bf != null) {
            asm.emitInsn("popq %rcx");
            emitStoreBitfieldRaxToRcx(bf);
        } else {
            emitConvert(Type.LONG, t);
            asm.emitInsn("popq %rcx");
            emitStoreRaxToRcx(t);
        }
    }

    private void emitCompoundOp(String binOp, Type t, SourceLocation loc) {
        switch (binOp) {
            case "+": asm.emitInsn("addq %rcx, %rax"); break;
            case "-": asm.emitInsn("subq %rcx, %rax"); break;
            case "&": asm.emitInsn("andq %rcx, %rax"); break;
            case "|": asm.emitInsn("orq %rcx, %rax"); break;
            case "^": asm.emitInsn("xorq %rcx, %rax"); break;
            case "<<": asm.emitInsn("shlq %cl, %rax"); break;
            case ">>": asm.emitInsn((t.isSigned() ? "sarq" : "shrq") + " %cl, %rax"); break;
            case "*": asm.emitInsn((t.isSigned() ? "imulq" : "mulq") + " %rcx"); break;
            case "/":
            case "%":
                if (t.isSigned()) {
                    asm.emitInsn("movq %rax, %rdx");
                    asm.emitInsn("sarq $63, %rdx");
                    asm.emitInsn("idivq %rcx");
                } else {
                    asm.emitInsn("xorq %rdx, %rdx");
                    asm.emitInsn("divq %rcx");
                }
                if (binOp.equals("%")) asm.emitInsn("movq %rdx, %rax");
                break;
            default:
                throw new CompileException(loc, "unhandled binary op: " + binOp);
        }
    }

    private void emitCall(Expr.Call call) {
        if (call.callee instanceof Expr.Ident) {
            String name = ((Expr.Ident) call.callee).name;
            if (builtinEmitter.tryEmitBuiltin(name, call, currentFn)) {
                return;
            }
        }

        int nArgs = call.args.size();
        for (int i = nArgs - 1; i >= 0; i--) {
            Expr arg = call.args.get(i);
            if (arg.type != null && arg.type.isStructOrUnion()) emitAddr(arg);
            else emitExpr(arg);
            asm.emitInsn("pushq %rax");
        }
        int regCount = Math.min(6, nArgs);
        for (int i = 0; i < regCount; i++) {
            asm.emitInsn("popq " + RegisterInfo.ARG_REGS_64[i]);
        }

        if (call.callee instanceof Expr.Ident && ((Expr.Ident) call.callee).symbol != null
                && ((Expr.Ident) call.callee).symbol.kind == Symbol.Kind.FUNCTION) {
            asm.emitInsn("callq " + ((Expr.Ident) call.callee).symbol.asmLabel);
        } else {
            for (int i = 0; i < regCount; i++) asm.emitInsn("pushq " + RegisterInfo.ARG_REGS_64[i]);
            emitExpr(call.callee);
            asm.emitInsn("movq %rax, %r10");
            for (int i = regCount - 1; i >= 0; i--) asm.emitInsn("popq " + RegisterInfo.ARG_REGS_64[i]);
            asm.emitInsn("callq *%r10");
        }

        int stackArgs = Math.max(0, nArgs - 6);
        if (stackArgs > 0) {
            asm.emitInsn("addq $" + (stackArgs * 8) + ", %rsp");
        }
    }

    // ---- Small Utilities ----

    private void emitScaleRax(int elemSize) {
        if (elemSize == 1) return;
        if ((elemSize & (elemSize - 1)) == 0) {
            asm.emitInsn("shlq $" + Integer.numberOfTrailingZeros(elemSize) + ", %rax");
        } else {
            asm.emitInsn("movq $" + elemSize + ", %rcx");
            asm.emitInsn("imulq %rcx");
        }
    }

    private void emitLoadImm64(long val, String dstReg) {
        if (fitsInt32(val)) {
            asm.emitInsn("movq $" + val + ", " + dstReg);
            return;
        }
        int hi = (int) (val >>> 32);
        long lo = val & 0xFFFFFFFFL;
        asm.emitInsn("movq $" + hi + ", " + dstReg);
        asm.emitInsn("shlq $32, " + dstReg);
        if (lo != 0) {
            long loHi = (lo >>> 16) & 0xFFFFL;
            long loLo = lo & 0xFFFFL;
            if (loHi != 0) {
                asm.emitInsn("movq $" + loHi + ", %r11");
                asm.emitInsn("shlq $16, %r11");
                asm.emitInsn("orq %r11, " + dstReg);
            }
            if (loLo != 0) {
                asm.emitInsn("orq $" + loLo + ", " + dstReg);
            }
        }
    }

    private static boolean isComparisonOp(String op) {
        return op.equals("==") || op.equals("!=") || op.equals("<") || op.equals("<=")
                || op.equals(">") || op.equals(">=");
    }

    private static String invertCmpOp(String op) {
        switch (op) {
            case "==": return "!=";
            case "!=": return "==";
            case "<":  return ">=";
            case "<=": return ">";
            case ">":  return "<=";
            case ">=": return "<";
            default:   throw new IllegalArgumentException(op);
        }
    }

    private static String pickJcc(String op, boolean unsigned) {
        switch (op) {
            case "==": return "jz";
            case "!=": return "jnz";
            case "<":  return unsigned ? "jb" : "jl";
            case "<=": return unsigned ? "jbe" : "jle";
            case ">":  return unsigned ? "ja" : "jg";
            case ">=": return unsigned ? "jae" : "jge";
            default:   throw new IllegalArgumentException(op);
        }
    }

    private static boolean fitsInt32(long v) {
        return v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE;
    }
}
