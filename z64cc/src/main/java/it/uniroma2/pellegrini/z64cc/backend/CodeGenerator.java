/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import it.uniroma2.pellegrini.z64cc.frontend.ast.*;
import it.uniroma2.pellegrini.z64cc.sema.ConstantEvaluator;
import it.uniroma2.pellegrini.z64cc.sema.SemanticAnalyzer;
import it.uniroma2.pellegrini.z64cc.sema.Symbol;
import it.uniroma2.pellegrini.z64cc.sema.Type;

import java.util.*;

/**
 * Generates clean z64 assembly from a semantically analyzed C11 AST.
 */
public class CodeGenerator {

    private static final String[] ARG_REGS_64 = {"%rdi", "%rsi", "%rdx", "%rcx", "%r8", "%r9"};
    private static final String[] ARG_REGS_32 = {"%edi", "%esi", "%edx", "%ecx", "%r8d", "%r9d"};
    private static final String[] ARG_REGS_16 = {"%di", "%si", "%dx", "%cx", "%r8w", "%r9w"};
    private static final String[] ARG_REGS_8  = {"%dil", "%sil", "%dl", "%cl", "%r8b", "%r9b"};

    private static final String[] ALL_CALLER_SAVED = {
            "%rax", "%rcx", "%rdx", "%rsi", "%rdi", "%r8", "%r9", "%r10", "%r11"
    };

    private static final Map<String, String> SUBREG_TO_64 = new HashMap<>();

    static {
        String[][] table = {
                {"%al", "%ax", "%eax", "%rax"},
                {"%cl", "%cx", "%ecx", "%rcx"},
                {"%dl", "%dx", "%edx", "%rdx"},
                {"%bl", "%bx", "%ebx", "%rbx"},
                {"%spl", "%sp", "%esp", "%rsp"},
                {"%bpl", "%bp", "%ebp", "%rbp"},
                {"%sil", "%si", "%esi", "%rsi"},
                {"%dil", "%di", "%edi", "%rdi"},
                {"%r8b", "%r8w", "%r8d", "%r8"},
                {"%r9b", "%r9w", "%r9d", "%r9"},
                {"%r10b", "%r10w", "%r10d", "%r10"},
                {"%r11b", "%r11w", "%r11d", "%r11"},
                {"%r12b", "%r12w", "%r12d", "%r12"},
                {"%r13b", "%r13w", "%r13d", "%r13"},
                {"%r14b", "%r14w", "%r14d", "%r14"},
                {"%r15b", "%r15w", "%r15d", "%r15"}
        };
        for (String[] row : table) {
            for (String r : row) {
                SUBREG_TO_64.put(r, row[3]);
            }
        }
    }

    private final SemanticAnalyzer sema;
    private final AsmBuilder asm;
    private final LabelMangler mangler = new LabelMangler();
    private final boolean emitStartStub;
    private final boolean optimize;
    private final int tuIndex;

    private final Map<String, String> stringPool = new LinkedHashMap<>();
    private final Deque<String> breakLabels = new ArrayDeque<>();
    private final Deque<String> continueLabels = new ArrayDeque<>();
    private Decl.Function currentFn;
    private String currentFnLabel;
    private String currentRetLabel;

    public CodeGenerator(SemanticAnalyzer sema, long orgAddress, boolean emitStartStub,
                         boolean optimize, boolean verboseAsm, int tuIndex) {
        this.sema = sema;
        this.asm = new AsmBuilder(orgAddress, verboseAsm);
        this.emitStartStub = emitStartStub;
        this.optimize = optimize;
        this.tuIndex = tuIndex;
    }

    public AsmBuilder generate(Decl.TranslationUnit tu) {
        // Pass 1: assign assembly labels to all top-level symbols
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

        // Pass 2: emit global variables and static locals into .data
        Set<String> emittedGlobals = new HashSet<>();
        for (Decl d : tu.declarations) {
            if (d instanceof Decl.Var) {
                Decl.Var v = (Decl.Var) d;
                if (v.isExtern && v.init == null) continue;
                if (emittedGlobals.add(v.symbol.asmLabel)) {
                    emitGlobalVar(v);
                }
            }
        }
        for (Decl.Var sl : sema.getStaticLocals()) {
            if (emittedGlobals.add(sl.symbol.asmLabel)) {
                emitGlobalVar(sl);
            }
        }

        // Pass 3: emit __start / main trampoline if requested and main() is defined
        if (emitStartStub && hasMain) {
            asm.emitLabel("__start");
            asm.emitLabel("main");
            asm.emitInsn("callq c_main");
            asm.emitInsn("hlt");
        }

        // Pass 4: emit all defined functions (normal functions -> .text, ISRs -> .driver)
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

        if (optimize) {
            PeepholeOptimizer.optimize(asm);
        }
        return asm;
    }

    // ---- Global & Static Data Emission ----

    private void emitGlobalVar(Decl.Var v) {
        Type t = v.symbol.type;
        String label = v.symbol.asmLabel;
        if (v.init == null) {
            int sz = Math.max(1, t.getSize());
            asm.emitData("  .comm " + label + ", " + sz);
            return;
        }
        // Special case: char array initialized from string literal -> clean .ascii
        if (t.isArray() && t.getBase().getKind() == Type.Kind.CHAR && v.init instanceof Decl.Initializer.ExprInit) {
            Expr e = ((Decl.Initializer.ExprInit) v.init).expr;
            if (e instanceof Expr.StringLit) {
                byte[] bytes = ((Expr.StringLit) e).bytes;
                int arrLen = t.getArrayLength();
                if (arrLen <= bytes.length + 1) {
                    asm.emitData("  " + label + ": .ascii " + AsmBuilder.formatAsciiLiteral(bytes));
                } else {
                    asm.emitData("  " + label + ": .ascii " + AsmBuilder.formatAsciiLiteral(bytes));
                    int pad = arrLen - (bytes.length + 1);
                    if (pad > 0) {
                        asm.emitData("  .comm " + mangler.nextLocalLabel("pad") + ", " + pad);
                    }
                }
                return;
            }
        }

        if (t.isScalar() && v.init instanceof Decl.Initializer.ExprInit) {
            Expr e = ((Decl.Initializer.ExprInit) v.init).expr;
            String valStr = evalGlobalScalarInit(e, t);
            asm.emitData("  " + label + ": " + dataDirective(t.getSize()) + " " + valStr);
            return;
        }

        // Aggregate initializer (array/struct/union): flatten into byte/symbol slots
        int totalSize = Math.max(1, t.getSize());
        byte[] rawBytes = new byte[totalSize];
        Map<Integer, String> ptrRelocs = new TreeMap<>();
        fillGlobalAggregate(v.init, t, 0, rawBytes, ptrRelocs);

        // Emit bytes and 8-byte symbol relocations
        int offset = 0;
        boolean first = true;
        while (offset < totalSize) {
            if (ptrRelocs.containsKey(offset)) {
                String symExpr = ptrRelocs.get(offset);
                if (first) {
                    asm.emitData("  " + label + ": .quad " + symExpr);
                    first = false;
                } else {
                    asm.emitData("  " + mangler.nextLocalLabel("d") + ": .quad " + symExpr);
                }
                offset += 8;
            } else {
                StringBuilder sb = new StringBuilder();
                int count = 0;
                while (offset < totalSize && !ptrRelocs.containsKey(offset) && count < 16) {
                    if (count > 0) sb.append(", ");
                    sb.append(rawBytes[offset] & 0xFF);
                    offset++;
                    count++;
                }
                if (first) {
                    asm.emitData("  " + label + ": .byte " + sb);
                    first = false;
                } else {
                    asm.emitData("  " + mangler.nextLocalLabel("d") + ": .byte " + sb);
                }
            }
        }
    }

    private void fillGlobalAggregate(Decl.Initializer init, Type t, int baseOffset,
                                     byte[] buf, Map<Integer, String> ptrRelocs) {
        if (init instanceof Decl.Initializer.ExprInit) {
            Expr e = ((Decl.Initializer.ExprInit) init).expr;
            if (t.isArray() && t.getBase().getKind() == Type.Kind.CHAR && e instanceof Expr.StringLit) {
                byte[] sb = ((Expr.StringLit) e).bytes;
                int len = Math.min(sb.length, t.getSize());
                System.arraycopy(sb, 0, buf, baseOffset, len);
                return;
            }
            if (t.isPointer()) {
                String symExpr = tryGlobalAddressExpr(e);
                if (symExpr != null) {
                    ptrRelocs.put(baseOffset, symExpr);
                    return;
                }
            }
            long val = ConstantEvaluator.eval(e, sema);
            writeLittleEndian(buf, baseOffset, t.getSize(), val);
            return;
        }
        if (init instanceof Decl.Initializer.InitList) {
            Decl.Initializer.InitList list = (Decl.Initializer.InitList) init;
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
                        long val = ConstantEvaluator.eval(((Decl.Initializer.ExprInit) entry.value).expr, sema);
                        writeBitfieldLE(buf, curOff, lastField, val);
                    } else {
                        fillGlobalAggregate(entry.value, curT, curOff, buf, ptrRelocs);
                    }
                } else {
                    if (t.isArray()) {
                        fillGlobalAggregate(entry.value, t.getBase(), baseOffset + idx * t.getBase().getSize(), buf, ptrRelocs);
                    } else if (t.isStructOrUnion() && t.getFields() != null && idx < t.getFields().size()) {
                        Type.Field f = t.getFields().get(idx);
                        if (f.isBitfield() && entry.value instanceof Decl.Initializer.ExprInit) {
                            long val = ConstantEvaluator.eval(((Decl.Initializer.ExprInit) entry.value).expr, sema);
                            writeBitfieldLE(buf, baseOffset + f.offset, f, val);
                        } else {
                            fillGlobalAggregate(entry.value, f.type, baseOffset + f.offset, buf, ptrRelocs);
                        }
                    }
                }
                idx++;
            }
        }
    }

    private String evalGlobalScalarInit(Expr e, Type t) {
        if (t.isPointer()) {
            String addr = tryGlobalAddressExpr(e);
            if (addr != null) return addr;
        }
        long val = ConstantEvaluator.eval(e, sema);
        return String.valueOf(ConstantEvaluator.truncateToType(val, t));
    }

    private String tryGlobalAddressExpr(Expr e) {
        if (e instanceof Expr.StringLit) {
            return internString(((Expr.StringLit) e).bytes);
        }
        if (e instanceof Expr.Cast) {
            return tryGlobalAddressExpr(((Expr.Cast) e).expr);
        }
        if (e instanceof Expr.Ident) {
            Expr.Ident id = (Expr.Ident) e;
            if (id.symbol != null && id.symbol.asmLabel != null && (id.symbol.type.isArray() || id.symbol.type.isFunction())) {
                return id.symbol.asmLabel;
            }
        }
        if (e instanceof Expr.Unary && ((Expr.Unary) e).op.equals("&")) {
            Expr inner = ((Expr.Unary) e).operand;
            if (inner instanceof Expr.Ident && ((Expr.Ident) inner).symbol != null) {
                return ((Expr.Ident) inner).symbol.asmLabel;
            }
        }
        if (e instanceof Expr.Binary && (((Expr.Binary) e).op.equals("+") || ((Expr.Binary) e).op.equals("-"))) {
            Expr.Binary b = (Expr.Binary) e;
            String base = tryGlobalAddressExpr(b.left);
            if (base != null) {
                long off = ConstantEvaluator.eval(b.right, sema);
                Type bt = b.left.type.decay();
                int scale = bt.isPointer() ? Math.max(1, bt.getBase().getSize()) : 1;
                long byteOff = off * scale;
                return base + (b.op.equals("+") ? " + " : " - ") + byteOff;
            }
        }
        return null;
    }

    private static String dataDirective(int size) {
        switch (size) {
            case 1: return ".byte";
            case 2: return ".word";
            case 4: return ".long";
            default: return ".quad";
        }
    }

    private static void writeLittleEndian(byte[] buf, int off, int size, long val) {
        for (int i = 0; i < size && off + i < buf.length; i++) {
            buf[off + i] = (byte) ((val >> (i * 8)) & 0xFF);
        }
    }

    private static void writeBitfieldLE(byte[] buf, int off, Type.Field f, long val) {
        int size = f.type.getSize();
        long existing = 0;
        for (int i = 0; i < size && off + i < buf.length; i++) {
            existing |= ((long) (buf[off + i] & 0xFF)) << (i * 8);
        }
        long valMask = (f.bitWidth == 64) ? -1L : ((1L << f.bitWidth) - 1L);
        long updated = (existing & ~(valMask << f.bitOffset)) | ((val & valMask) << f.bitOffset);
        writeLittleEndian(buf, off, size, updated);
    }

    private String internString(byte[] bytes) {
        String key = AsmBuilder.formatAsciiLiteral(bytes);
        String existing = stringPool.get(key);
        if (existing != null) return existing;
        String lbl = mangler.nextStringLabel();
        stringPool.put(key, lbl);
        asm.emitData("  " + lbl + ": .ascii " + key);
        return lbl;
    }

    // ---- Function & ISR Emission ----

    private void emitFunction(Decl.Function fn) {
        currentFn = fn;
        currentFnLabel = fn.symbol.asmLabel;
        currentRetLabel = mangler.nextLocalLabel("ret_" + currentFnLabel);

        asm.emitComment("function " + fn.name);
        asm.emitLabel(currentFnLabel);
        asm.emitInsn("pushq %rbp");
        asm.emitInsn("movq %rsp, %rbp");
        if (fn.frameSize > 0) {
            asm.emitInsn("subq $" + fn.frameSize + ", %rsp");
        }

        // Spill register arguments to their stack frame slots
        if (fn.variadic) {
            for (int r = 0; r < 6; r++) {
                asm.emitInsn("movq " + ARG_REGS_64[r] + ", " + (-48 + r * 8) + "(%rbp)");
            }
        } else {
            int regIdx = 0;
            if (fn.returnsViaHiddenPtr) {
                asm.emitInsn("movq %rdi, -8(%rbp)");
                regIdx = 1;
            }
            for (Decl.Param p : fn.params) {
                if (regIdx >= 6) break;
                if (p.symbol.stackOffset < 0) {
                    Type pt = p.symbol.type;
                    if (pt.isStructOrUnion()) {
                        emitCopyStructFromRegToFrame(ARG_REGS_64[regIdx], p.symbol.stackOffset, pt.getSize());
                    } else {
                        storeRegToFrame(regIdx, p.symbol.stackOffset, pt.getSize());
                    }
                }
                regIdx++;
            }
        }

        emitStmt(fn.body);

        asm.emitLabel(currentRetLabel);
        asm.emitInsn("movq %rbp, %rsp");
        asm.emitInsn("popq %rbp");
        asm.emitInsn("retq");
    }

    /**
     * Emits a .driver <ivn> interrupt handler that saves/restores ONLY the
     * registers actually clobbered by the ISR body.
     */
    private void emitInterruptHandler(Decl.Function fn) {
        currentFn = fn;
        currentFnLabel = fn.symbol.asmLabel;
        currentRetLabel = mangler.nextLocalLabel("iret_" + currentFnLabel);

        // Capture ISR body instructions into a temporary buffer
        List<String> bodyBuf = new ArrayList<>();
        List<String> prevTarget = asm.captureInto(bodyBuf);
        emitStmt(fn.body);
        asm.emitLabel(currentRetLabel);
        asm.restoreTarget(prevTarget);

        // Run peephole optimization on body before clobber analysis
        if (optimize) {
            AsmBuilder tmp = new AsmBuilder(0x800, false);
            tmp.getTextLines().addAll(bodyBuf);
            PeepholeOptimizer.optimize(tmp);
            bodyBuf = new ArrayList<>(tmp.getTextLines());
        }

        // Detect exact set of clobbered general-purpose registers
        LinkedHashSet<String> clobbered = detectClobberedRegisters(bodyBuf);
        boolean needsFrame = fn.frameSize > 0 || usesRegister(bodyBuf, "%rbp");
        if (needsFrame) {
            clobbered.remove("%rbp"); // handled explicitly in frame setup
        }
        clobbered.remove("%rsp");

        List<String> driverLines = new ArrayList<>();
        List<String> savedList = new ArrayList<>(clobbered);

        // Save only clobbered registers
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
        // Restore clobbered registers in reverse order
        for (int i = savedList.size() - 1; i >= 0; i--) {
            driverLines.add("    popq " + savedList.get(i));
        }
        driverLines.add("    iretq");

        asm.addDriver(fn.interruptVector, driverLines);
    }

    private static boolean usesRegister(List<String> lines, String reg64) {
        for (String l : lines) {
            if (l.contains(reg64)) return true;
        }
        return false;
    }

    private static LinkedHashSet<String> detectClobberedRegisters(List<String> lines) {
        LinkedHashSet<String> clobbered = new LinkedHashSet<>();
        for (String raw : lines) {
            String s = raw.trim();
            if (s.isEmpty() || s.startsWith("#") || s.endsWith(":")) continue;

            int sp = s.indexOf(' ');
            String mnemonic = (sp < 0 ? s : s.substring(0, sp)).toLowerCase();
            String operands = sp < 0 ? "" : s.substring(sp + 1).trim();

            if (mnemonic.startsWith("call")) {
                clobbered.addAll(Arrays.asList(ALL_CALLER_SAVED));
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
            // Unary write instructions: pop, neg, not, shift with 1 operand
            if (mnemonic.startsWith("pop") || mnemonic.startsWith("neg") || mnemonic.startsWith("not")) {
                String dst = normalizeReg(operands);
                if (dst != null) clobbered.add(dst);
                continue;
            }
            // Two-operand instructions: destination is after the last top-level comma
            int lastComma = findTopLevelComma(operands);
            if (lastComma >= 0) {
                String dstOp = operands.substring(lastComma + 1).trim();
                String dstReg = normalizeReg(dstOp);
                if (dstReg != null) {
                    clobbered.add(dstReg);
                }
            } else {
                // Single-operand shift (e.g. shlq %rax)
                String dstReg = normalizeReg(operands);
                if (dstReg != null) {
                    clobbered.add(dstReg);
                }
            }
        }
        return clobbered;
    }

    private static int findTopLevelComma(String s) {
        int depth = 0;
        int last = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) last = i;
        }
        return last;
    }

    private static String normalizeReg(String op) {
        if (op == null) return null;
        String t = op.trim().toLowerCase();
        return SUBREG_TO_64.get(t);
    }

    private void storeRegToFrame(int regIdx, int offset, int size) {
        switch (size) {
            case 1: asm.emitInsn("movb " + ARG_REGS_8[regIdx] + ", " + offset + "(%rbp)"); break;
            case 2: asm.emitInsn("movw " + ARG_REGS_16[regIdx] + ", " + offset + "(%rbp)"); break;
            case 4: asm.emitInsn("movl " + ARG_REGS_32[regIdx] + ", " + offset + "(%rbp)"); break;
            default: asm.emitInsn("movq " + ARG_REGS_64[regIdx] + ", " + offset + "(%rbp)"); break;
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
                    if (!v.isStatic && !v.isExtern && v.init != null) {
                        emitLocalInit(v.init, v.symbol.type, v.symbol.stackOffset);
                    }
                }
            }
        } else if (s instanceof Stmt.ExprStmt) {
            Expr e = ((Stmt.ExprStmt) s).expr;
            if (e != null) emitExpr(e);
        } else if (s instanceof Stmt.If) {
            Stmt.If ifs = (Stmt.If) s;
            String elseLbl = mangler.nextLocalLabel("else");
            String endLbl = mangler.nextLocalLabel("endif");
            emitBranchIfFalse(ifs.cond, ifs.elseBranch != null ? elseLbl : endLbl);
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
            emitBranchIfFalse(ws.cond, endLbl);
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
            emitBranchIfTrue(dw.cond, startLbl);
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
            if (fs.cond != null) {
                emitBranchIfFalse(fs.cond, endLbl);
            }
            emitStmt(fs.body);
            asm.emitLabel(contLbl);
            if (fs.post != null) emitExpr(fs.post);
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
            emitInlineAsm((Stmt.InlineAsm) s);
        }
    }

    private void emitLocalInit(Decl.Initializer init, Type t, int frameOffset) {
        if (init instanceof Decl.Initializer.ExprInit) {
            Expr e = ((Decl.Initializer.ExprInit) init).expr;
            if (t.isArray() && t.getBase().getKind() == Type.Kind.CHAR && e instanceof Expr.StringLit) {
                // Zero-fill then copy string bytes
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
            // C11: unspecified elements in an aggregate initializer are zero-initialized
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
        // %rsi = src, %rdi = dst; copy byte-by-byte / qword-by-qword using %r10
        int off = 0;
        while (off + 8 <= size) {
            asm.emitInsn("movq " + off + "(%rsi), %r10");
            asm.emitInsn("movq %r10, " + off + "(%rdi)");
            off += 8;
        }
        while (off < size) {
            asm.emitInsn("movb " + off + "(%rsi), %r10b");
            asm.emitInsn("movb %r10b, " + off + "(%rdi)");
            off++;
        }
    }

    // ---- Conditional branching helpers ----

    private void emitBranchIfFalse(Expr cond, String target) {
        emitExpr(cond);
        asm.emitInsn("cmpq $0, %rax");
        asm.emitInsn("jz " + target);
    }

    private void emitBranchIfTrue(Expr cond, String target) {
        emitExpr(cond);
        asm.emitInsn("cmpq $0, %rax");
        asm.emitInsn("jnz " + target);
    }

    // ---- Expressions (result in %rax) ----

    private void emitExpr(Expr expr) {
        if (expr instanceof Expr.IntLit) {
            long val = ((Expr.IntLit) expr).value;
            emitLoadImm64(val, "%rax");
            return;
        }
        if (expr instanceof Expr.StringLit) {
            String lbl = internString(((Expr.StringLit) expr).bytes);
            asm.emitInsn("movq $" + lbl + ", %rax");
            return;
        }
        if (expr instanceof Expr.Ident) {
            Expr.Ident id = (Expr.Ident) expr;
            if (id.isEnumConst) {
                asm.emitInsn("movq $" + id.enumValue + ", %rax");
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
            if (!c.type.isVoid()) {
                emitConvert(c.expr.type.decay(), c.type);
            }
            return;
        }
        if (expr instanceof Expr.CompoundLit) {
            Expr.CompoundLit cl = (Expr.CompoundLit) expr;
            emitLocalInit(cl.initializer, cl.type, cl.stackOffset);
            asm.emitInsn("leaq " + cl.stackOffset + "(%rbp), %rax");
            if (!cl.type.isArray() && !cl.type.isStructOrUnion()) {
                emitLoadFromRax(cl.type);
            }
            return;
        }
        if (expr instanceof Expr.Unary) {
            emitUnary((Expr.Unary) expr);
            return;
        }
        if (expr instanceof Expr.PostIncDec) {
            emitPostIncDec((Expr.PostIncDec) expr);
            return;
        }
        if (expr instanceof Expr.Binary) {
            emitBinary((Expr.Binary) expr);
            return;
        }
        if (expr instanceof Expr.Assign) {
            emitAssign((Expr.Assign) expr);
            return;
        }
        if (expr instanceof Expr.Ternary) {
            Expr.Ternary t = (Expr.Ternary) expr;
            String elseLbl = mangler.nextLocalLabel("tern_else");
            String endLbl = mangler.nextLocalLabel("tern_end");
            emitBranchIfFalse(t.cond, elseLbl);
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
            if (!expr.type.isArray() && !expr.type.isStructOrUnion()) {
                emitLoadFromRax(expr.type);
            }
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
            emitVaArg((Expr.VaArg) expr);
            return;
        }
        if (expr instanceof Expr.Call) {
            emitCall((Expr.Call) expr);
            return;
        }
        throw new CompileException(expr.location, "unsupported expression in codegen: " + expr.getClass().getSimpleName());
    }

    private void emitAddr(Expr expr) {
        if (expr instanceof Expr.Ident) {
            Expr.Ident id = (Expr.Ident) expr;
            Symbol sym = id.symbol;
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
            if (elemSize > 1) {
                emitScaleRax(elemSize);
            }
            asm.emitInsn("popq %rcx");
            asm.emitInsn("addq %rcx, %rax");
            return;
        }
        if (expr instanceof Expr.Member) {
            Expr.Member m = (Expr.Member) expr;
            if (m.arrow) {
                emitExpr(m.base);
            } else {
                emitAddr(m.base);
            }
            if (m.resolvedField.offset != 0) {
                asm.emitInsn("addq $" + m.resolvedField.offset + ", %rax");
            }
            return;
        }
        if (expr instanceof Expr.CompoundLit) {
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

    private void emitScaleRax(int elemSize) {
        if (elemSize == 1) return;
        if ((elemSize & (elemSize - 1)) == 0) {
            int shift = Integer.numberOfTrailingZeros(elemSize);
            asm.emitInsn("shlq $" + shift + ", %rax");
        } else {
            asm.emitInsn("movq $" + elemSize + ", %rcx");
            asm.emitInsn("imulq %rcx");
        }
    }

    private void emitLoadFromRax(Type t) {
        switch (t.getKind()) {
            case BOOL:
                asm.emitInsn("movzbq (%rax), %rax");
                break;
            case CHAR:
                asm.emitInsn((t.isSigned() ? "movsbq" : "movzbq") + " (%rax), %rax");
                break;
            case SHORT:
                asm.emitInsn((t.isSigned() ? "movswq" : "movzwq") + " (%rax), %rax");
                break;
            case INT:
                asm.emitInsn((t.isSigned() ? "movslq" : "movzlq") + " (%rax), %rax");
                break;
            default:
                asm.emitInsn("movq (%rax), %rax");
                break;
        }
    }

    private void emitStoreRaxToRcx(Type t) {
        switch (t.getSize()) {
            case 1: asm.emitInsn("movb %al, (%rcx)"); break;
            case 2: asm.emitInsn("movw %ax, (%rcx)"); break;
            case 4: asm.emitInsn("movl %eax, (%rcx)"); break;
            default: asm.emitInsn("movq %rax, (%rcx)"); break;
        }
    }

    private void emitExtractBitfield(Type.Field f) {
        if (f.bitWidth >= 64) return;
        int leftShift = 64 - f.bitOffset - f.bitWidth;
        int rightShift = 64 - f.bitWidth;
        if (leftShift > 0) {
            asm.emitInsn("shlq $" + leftShift + ", %rax");
        }
        if (rightShift > 0) {
            asm.emitInsn((f.type.isSigned() ? "sarq" : "shrq") + " $" + rightShift + ", %rax");
        }
        if (f.type.isBool()) {
            emitConvert(Type.ULONG, Type.BOOL);
        }
    }

    /**
     * Stores %rax into bitfield f at address %rcx, leaving the truncated/extended
     * bitfield value in %rax.
     */
    private void emitStoreBitfieldRaxToRcx(Type.Field f) {
        long valMask = (f.bitWidth == 64) ? -1L : ((1L << f.bitWidth) - 1L);
        long clearMask = ~(valMask << f.bitOffset);

        // Mask incoming value into %rax and prepare shifted bits in %r10
        emitLoadImm64(valMask, "%r11");
        asm.emitInsn("andq %r11, %rax");
        asm.emitInsn("movq %rax, %r10");
        if (f.bitOffset > 0) {
            asm.emitInsn("shlq $" + f.bitOffset + ", %r10");
        }

        // Load existing storage unit from (%rcx) into %rdx, clear target bits, OR in %r10, store back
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

        // Sign-extend returned value if bitfield is signed
        if (f.type.isSigned() && f.bitWidth < 64) {
            int s = 64 - f.bitWidth;
            asm.emitInsn("shlq $" + s + ", %rax");
            asm.emitInsn("sarq $" + s + ", %rax");
        }
    }

    private Type.Field getBitfieldTarget(Expr target) {
        if (target instanceof Expr.Member) {
            Expr.Member m = (Expr.Member) target;
            if (m.resolvedField != null && m.resolvedField.isBitfield()) {
                return m.resolvedField;
            }
        }
        return null;
    }

    private void emitConvert(Type from, Type to) {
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
            case CHAR:
                asm.emitInsn((to.isSigned() ? "movsbq" : "movzbq") + " %al, %rax");
                break;
            case SHORT:
                asm.emitInsn((to.isSigned() ? "movswq" : "movzwq") + " %ax, %rax");
                break;
            case INT:
                asm.emitInsn((to.isSigned() ? "movslq" : "movzlq") + " %eax, %rax");
                break;
            default:
                break;
        }
    }

    private void emitUnary(Expr.Unary u) {
        switch (u.op) {
            case "&":
                emitAddr(u.operand);
                break;
            case "*":
                emitExpr(u.operand);
                if (!u.type.isArray() && !u.type.isStructOrUnion() && !u.type.isFunction()) {
                    emitLoadFromRax(u.type);
                }
                break;
            case "+":
                emitExpr(u.operand);
                break;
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
                Type.Field bf = getBitfieldTarget(u.operand);
                int step = u.type.isPointer() ? Math.max(1, u.type.getBase().getSize()) : 1;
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
        Type.Field bf = getBitfieldTarget(p.operand);
        int step = p.type.isPointer() ? Math.max(1, p.type.getBase().getSize()) : 1;
        emitAddr(p.operand);
        asm.emitInsn("pushq %rax");
        emitLoadFromRax(p.type);
        if (bf != null) emitExtractBitfield(bf);
        asm.emitInsn("pushq %rax"); // save old value
        asm.emitInsn((p.op.equals("++") ? "addq" : "subq") + " $" + step + ", %rax");
        if (bf != null) {
            asm.emitInsn("movq 8(%rsp), %rcx");
            emitStoreBitfieldRaxToRcx(bf);
        } else {
            emitConvert(Type.LONG, p.type);
            asm.emitInsn("movq 8(%rsp), %rcx");
            emitStoreRaxToRcx(p.type);
        }
        asm.emitInsn("popq %rax"); // return old value
        asm.emitInsn("addq $8, %rsp");
    }

    private void emitBinary(Expr.Binary b) {
        // Short-circuit logical operators
        if (b.op.equals("&&")) {
            String fLbl = mangler.nextLocalLabel("and0");
            String eLbl = mangler.nextLocalLabel("ande");
            emitBranchIfFalse(b.left, fLbl);
            emitBranchIfFalse(b.right, fLbl);
            asm.emitInsn("movq $1, %rax");
            asm.emitInsn("jmp " + eLbl);
            asm.emitLabel(fLbl);
            asm.emitInsn("xorq %rax, %rax");
            asm.emitLabel(eLbl);
            return;
        }
        if (b.op.equals("||")) {
            String tLbl = mangler.nextLocalLabel("or1");
            String eLbl = mangler.nextLocalLabel("ore");
            emitBranchIfTrue(b.left, tLbl);
            emitBranchIfTrue(b.right, tLbl);
            asm.emitInsn("xorq %rax, %rax");
            asm.emitInsn("jmp " + eLbl);
            asm.emitLabel(tLbl);
            asm.emitInsn("movq $1, %rax");
            asm.emitLabel(eLbl);
            return;
        }

        Type lt = b.left.type.decay();
        Type rt = b.right.type.decay();

        // Pointer arithmetic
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

        // Shifts: immediate fast path OR native %cl variable shift (Phase 0!)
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

        // Comparisons
        if (b.op.equals("==") || b.op.equals("!=") || b.op.equals("<") || b.op.equals("<=")
                || b.op.equals(">") || b.op.equals(">=")) {
            Type common = (lt.isPointer() || rt.isPointer())
                    ? Type.ULONG
                    : Type.usualArithmeticConversion(lt, rt);
            emitExpr(b.left);
            emitConvert(lt, common);
            asm.emitInsn("pushq %rax");
            emitExpr(b.right);
            emitConvert(rt, common);
            asm.emitInsn("popq %rcx"); // %rcx = left, %rax = right

            boolean unsignedCmp = !common.isSigned();
            if (unsignedCmp && common.getSize() == 8 && !b.op.equals("==") && !b.op.equals("!=")) {
                // Flip sign bit so signed comparison gives exact 64-bit unsigned ordering
                asm.emitInsn("movq $1, %r10");
                asm.emitInsn("shlq $63, %r10");
                asm.emitInsn("xorq %r10, %rcx");
                asm.emitInsn("xorq %r10, %rax");
                unsignedCmp = false;
            }
            asm.emitInsn("cmpq %rax, %rcx"); // flags = left - right
            String jcc = pickJcc(b.op, unsignedCmp);
            String tLbl = mangler.nextLocalLabel("cmp1");
            String eLbl = mangler.nextLocalLabel("cmpe");
            asm.emitInsn(jcc + " " + tLbl);
            asm.emitInsn("xorq %rax, %rax");
            asm.emitInsn("jmp " + eLbl);
            asm.emitLabel(tLbl);
            asm.emitInsn("movq $1, %rax");
            asm.emitLabel(eLbl);
            return;
        }

        // Standard binary arithmetic / bitwise
        Type common = b.type;
        emitExpr(b.left);
        emitConvert(lt, common);
        asm.emitInsn("pushq %rax");
        emitExpr(b.right);
        emitConvert(rt, common);
        asm.emitInsn("movq %rax, %rcx"); // right
        asm.emitInsn("popq %rax");       // left

        switch (b.op) {
            case "+": asm.emitInsn("addq %rcx, %rax"); break;
            case "-": asm.emitInsn("subq %rcx, %rax"); break;
            case "&": asm.emitInsn("andq %rcx, %rax"); break;
            case "|": asm.emitInsn("orq %rcx, %rax"); break;
            case "^": asm.emitInsn("xorq %rcx, %rax"); break;
            case "*":
                asm.emitInsn((common.isSigned() ? "imulq" : "mulq") + " %rcx");
                break;
            case "/":
            case "%":
                if (common.isSigned()) {
                    asm.emitInsn("movq %rax, %rdx");
                    asm.emitInsn("sarq $63, %rdx");
                    asm.emitInsn("idivq %rcx");
                } else {
                    asm.emitInsn("xorq %rdx, %rdx");
                    asm.emitInsn("divq %rcx");
                }
                if (b.op.equals("%")) {
                    asm.emitInsn("movq %rdx, %rax");
                }
                break;
            default:
                throw new CompileException(b.location, "unhandled binary op: " + b.op);
        }
        emitConvert(Type.LONG, common);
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

    private void emitAssign(Expr.Assign a) {
        Type t = a.target.type;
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

        // Compound assignment: +=, -=, *=, /=, %=, <<=, >>=, &=, ^=, |=
        String binOp = a.op.substring(0, a.op.length() - 1);
        emitAddr(a.target);
        asm.emitInsn("pushq %rax"); // save address
        emitLoadFromRax(t);
        if (bf != null) emitExtractBitfield(bf);
        asm.emitInsn("pushq %rax"); // save left value
        emitExpr(a.value);
        if ((binOp.equals("+") || binOp.equals("-")) && t.isPointer()) {
            emitScaleRax(Math.max(1, t.getBase().getSize()));
        }
        asm.emitInsn("movq %rax, %rcx"); // right
        asm.emitInsn("popq %rax");       // left

        switch (binOp) {
            case "+": asm.emitInsn("addq %rcx, %rax"); break;
            case "-": asm.emitInsn("subq %rcx, %rax"); break;
            case "&": asm.emitInsn("andq %rcx, %rax"); break;
            case "|": asm.emitInsn("orq %rcx, %rax"); break;
            case "^": asm.emitInsn("xorq %rcx, %rax"); break;
            case "<<":
                asm.emitInsn("shlq %cl, %rax");
                break;
            case ">>":
                asm.emitInsn((t.isSigned() ? "sarq" : "shrq") + " %cl, %rax");
                break;
            case "*":
                asm.emitInsn((t.isSigned() ? "imulq" : "mulq") + " %rcx");
                break;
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
                throw new CompileException(a.location, "unhandled compound assignment: " + a.op);
        }
        if (bf != null) {
            asm.emitInsn("popq %rcx"); // address
            emitStoreBitfieldRaxToRcx(bf);
        } else {
            emitConvert(Type.LONG, t);
            asm.emitInsn("popq %rcx"); // address
            emitStoreRaxToRcx(t);
        }
    }

    // ---- Function Calls & Builtins ----

    private void emitCall(Expr.Call call) {
        if (call.callee instanceof Expr.Ident) {
            String name = ((Expr.Ident) call.callee).name;
            if (tryEmitBuiltin(name, call)) {
                return;
            }
        }

        // Evaluate arguments right-to-left onto stack, then pop first 6 into arg regs
        int nArgs = call.args.size();
        for (int i = nArgs - 1; i >= 0; i--) {
            Expr arg = call.args.get(i);
            if (arg.type != null && arg.type.isStructOrUnion()) {
                emitAddr(arg);
            } else {
                emitExpr(arg);
            }
            asm.emitInsn("pushq %rax");
        }
        int regCount = Math.min(6, nArgs);
        for (int i = 0; i < regCount; i++) {
            asm.emitInsn("popq " + ARG_REGS_64[i]);
        }

        // Direct call if callee is a function identifier; indirect call for function pointers
        if (call.callee instanceof Expr.Ident && ((Expr.Ident) call.callee).symbol != null
                && ((Expr.Ident) call.callee).symbol.kind == Symbol.Kind.FUNCTION) {
            asm.emitInsn("callq " + ((Expr.Ident) call.callee).symbol.asmLabel);
        } else {
            // Save arg regs across indirect callee evaluation if needed
            for (int i = 0; i < regCount; i++) asm.emitInsn("pushq " + ARG_REGS_64[i]);
            emitExpr(call.callee);
            asm.emitInsn("movq %rax, %r10");
            for (int i = regCount - 1; i >= 0; i--) asm.emitInsn("popq " + ARG_REGS_64[i]);
            asm.emitInsn("callq *%r10");
        }

        int stackArgs = Math.max(0, nArgs - 6);
        if (stackArgs > 0) {
            asm.emitInsn("addq $" + (stackArgs * 8) + ", %rsp");
        }
    }

    private boolean tryEmitBuiltin(String name, Expr.Call call) {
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
                emitExpr(call.args.get(0));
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

    private void emitPortIn(Expr portExpr, String insn, String dstReg, int size) {
        asm.emitInsn("xorq %rax, %rax");
        Long constPort = tryConst(portExpr);
        if (constPort != null) {
            asm.emitInsn(insn + " $" + constPort + ", " + dstReg);
        } else {
            emitExpr(portExpr);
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
            emitExpr(valExpr);
            asm.emitInsn(insn + " " + srcReg + ", $" + constPort);
        } else {
            emitExpr(portExpr);
            asm.emitInsn("pushq %rax");
            emitExpr(valExpr);
            asm.emitInsn("popq %rdx");
            asm.emitInsn(insn + " " + srcReg + ", %dx");
        }
    }

    private void emitAtomicRmw(Expr ptrExpr, Expr valExpr, String op) {
        Type elemT = ptrExpr.type.decay().getBase();
        emitExpr(ptrExpr);
        asm.emitInsn("pushq %rax"); // obj ptr
        emitExpr(valExpr);
        asm.emitInsn("pushq %rax"); // new/delta val
        asm.emitInsn("movq 8(%rsp), %rax");
        emitLoadFromRax(elemT);     // %rax = old value
        asm.emitInsn("pushq %rax"); // save old value to return
        asm.emitInsn("movq 8(%rsp), %rcx"); // val
        if (op == null) {
            asm.emitInsn("movq %rcx, %rax");
        } else {
            asm.emitInsn(op + " %rcx, %rax");
        }
        emitConvert(Type.LONG, elemT);
        asm.emitInsn("movq 16(%rsp), %rcx"); // obj ptr
        emitStoreRaxToRcx(elemT);
        asm.emitInsn("popq %rax"); // old value
        asm.emitInsn("addq $16, %rsp");
    }

    private void emitAtomicCas(Expr objExpr, Expr expExpr, Expr desExpr) {
        Type elemT = objExpr.type.decay().getBase();
        String failLbl = mangler.nextLocalLabel("cas_fail");
        String endLbl = mangler.nextLocalLabel("cas_end");
        emitExpr(objExpr);
        asm.emitInsn("pushq %rax"); // 16(%rsp): obj
        emitExpr(expExpr);
        asm.emitInsn("pushq %rax"); // 8(%rsp): exp ptr
        emitExpr(desExpr);
        asm.emitInsn("pushq %rax"); // 0(%rsp): desired

        asm.emitInsn("movq 16(%rsp), %rax");
        emitLoadFromRax(elemT);
        asm.emitInsn("movq %rax, %r10"); // current = *obj
        asm.emitInsn("movq 8(%rsp), %rax");
        emitLoadFromRax(elemT);          // expected = *exp
        asm.emitInsn("cmpq %rax, %r10");
        asm.emitInsn("jnz " + failLbl);
        // Match: *obj = desired, return 1
        asm.emitInsn("movq (%rsp), %rax");
        asm.emitInsn("movq 16(%rsp), %rcx");
        emitStoreRaxToRcx(elemT);
        asm.emitInsn("movq $1, %rax");
        asm.emitInsn("jmp " + endLbl);
        // Mismatch: *exp = current, return 0
        asm.emitLabel(failLbl);
        asm.emitInsn("movq %r10, %rax");
        asm.emitInsn("movq 8(%rsp), %rcx");
        emitStoreRaxToRcx(elemT);
        asm.emitInsn("xorq %rax, %rax");
        asm.emitLabel(endLbl);
        asm.emitInsn("addq $24, %rsp");
    }

    private void emitVaArg(Expr.VaArg va) {
        String stackLbl = mangler.nextLocalLabel("va_stk");
        String doneLbl = mangler.nextLocalLabel("va_done");

        emitAddr(va.apExpr);              // %rax = &ap
        asm.emitInsn("movq (%rax), %rcx");   // %rcx = __gp_idx
        asm.emitInsn("movq 8(%rax), %rdx");  // %rdx = __rbp
        asm.emitInsn("movq %rcx, %r10");
        asm.emitInsn("addq $1, %r10");
        asm.emitInsn("movq %r10, (%rax)");   // ap.__gp_idx++

        asm.emitInsn("cmpq $6, %rcx");
        asm.emitInsn("jge " + stackLbl);

        // Register save area: savedRbp - 48 + idx * 8
        asm.emitInsn("shlq $3, %rcx");
        asm.emitInsn("movq %rdx, %rax");
        asm.emitInsn("subq $48, %rax");
        asm.emitInsn("addq %rcx, %rax");
        asm.emitInsn("jmp " + doneLbl);

        // Stack arguments: savedRbp + 16 + (idx - 6) * 8
        asm.emitLabel(stackLbl);
        asm.emitInsn("subq $6, %rcx");
        asm.emitInsn("shlq $3, %rcx");
        asm.emitInsn("movq %rdx, %rax");
        asm.emitInsn("addq $16, %rax");
        asm.emitInsn("addq %rcx, %rax");

        asm.emitLabel(doneLbl);
        if (!va.type.isStructOrUnion()) {
            emitLoadFromRax(va.type);
        }
    }

    // ---- Inline Assembly (basic & GCC-style extended) ----

    private static final String[] ASM_REG_POOL = {
            "%rax", "%rcx", "%rdx", "%rsi", "%rdi", "%r8", "%r9", "%r10", "%r11", "%rbx"
    };

    private void emitInlineAsm(Stmt.InlineAsm ia) {
        if (!ia.isExtended) {
            emitRawAsmLines(ia.template);
            return;
        }

        int nOut = ia.outputs.size();
        int nIn = ia.inputs.size();
        int totalOps = nOut + nIn;

        String[] assignedRegs = new String[totalOps]; // null for "i"/"n" immediates
        String[] immStrings = new String[totalOps];
        boolean[] isMemOp = new boolean[totalOps];
        boolean[] isReadWrite = new boolean[nOut];

        Set<String> usedRegs = new HashSet<>();
        Set<String> clobberedSet = new HashSet<>();
        for (String c : ia.clobbers) {
            String norm = normalizeClobberReg(c);
            if (norm != null) clobberedSet.add(norm);
        }

        // First pass: assign fixed-register constraints (a, b, c, d, S, D) and immediates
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

        // Second pass: assign matching digit constraints ("0".."9") and generic "r"/"m"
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

        // Push addresses of output operands first, then values of read-write outputs & inputs
        List<Integer> loadOpIndices = new ArrayList<>();
        for (int i = 0; i < nOut; i++) {
            emitAddr(ia.outputs.get(i).expr);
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

        // Evaluate all input/rw values onto stack, then pop into their assigned registers
        for (int opIdx : loadOpIndices) {
            boolean isOut = opIdx < nOut;
            Stmt.AsmOperand op = isOut ? ia.outputs.get(opIdx) : ia.inputs.get(opIdx - nOut);
            if (isMemOp[opIdx]) {
                emitAddr(op.expr);
            } else {
                emitExpr(op.expr);
            }
            asm.emitInsn("pushq %rax");
        }
        for (int k = loadOpIndices.size() - 1; k >= 0; k--) {
            int opIdx = loadOpIndices.get(k);
            asm.emitInsn("popq " + assignedRegs[opIdx]);
        }

        // Expand template placeholders (%0, %b0, %w0, %k0, %q0, %%) and emit
        String expanded = expandAsmTemplate(ia, assignedRegs, immStrings, isMemOp, nOut);
        emitRawAsmLines(expanded);

        // Save all non-memory output registers onto stack before popping output addresses
        // (avoids clobbering output registers while storing earlier outputs)
        List<Integer> storeOutIndices = new ArrayList<>();
        for (int i = 0; i < nOut; i++) {
            if (!isMemOp[i]) {
                asm.emitInsn("pushq " + assignedRegs[i]);
                storeOutIndices.add(i);
            }
        }
        // Stack top has storeOutIndices (last pushed on top), below that are nOut addresses (nOut-1 on top)
        int numPushedVals = storeOutIndices.size();
        for (int idx = numPushedVals - 1; idx >= 0; idx--) {
            int outIdx = storeOutIndices.get(idx);
            // Distance from current %rsp to output[outIdx]'s saved address
            int addrStackPos = (idx + 1) * 8 + (nOut - 1 - outIdx) * 8;
            asm.emitInsn("popq %rax");
            asm.emitInsn("movq " + (addrStackPos - 8) + "(%rsp), %rcx");
            emitStoreRaxToRcx(ia.outputs.get(outIdx).expr.type);
        }
        if (nOut > 0) {
            asm.emitInsn("addq $" + (nOut * 8) + ", %rsp");
        }
        if (saveRbx) {
            asm.emitInsn("popq %rbx");
        }
    }

    private void emitRawAsmLines(String text) {
        String[] lines = text.split("\n");
        for (String raw : lines) {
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
                        sb.append(formatSizedReg(regs[opIdx], size));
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

    private static String formatSizedReg(String reg64, int size) {
        String[][] table = {
                {"%al", "%ax", "%eax", "%rax"},
                {"%cl", "%cx", "%ecx", "%rcx"},
                {"%dl", "%dx", "%edx", "%rdx"},
                {"%bl", "%bx", "%ebx", "%rbx"},
                {"%sil", "%si", "%esi", "%rsi"},
                {"%dil", "%di", "%edi", "%rdi"},
                {"%r8b", "%r8w", "%r8d", "%r8"},
                {"%r9b", "%r9w", "%r9d", "%r9"},
                {"%r10b", "%r10w", "%r10d", "%r10"},
                {"%r11b", "%r11w", "%r11d", "%r11"}
        };
        int col = (size == 1) ? 0 : (size == 2) ? 1 : (size == 4) ? 2 : 3;
        for (String[] row : table) {
            if (row[3].equals(reg64)) return row[col];
        }
        return reg64;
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
        return SUBREG_TO_64.get(s);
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

    private void emitLoadImm64(long val, String dstReg) {
        // z64parser.jj decodes integer literals via 32-bit signed Integer.decode;
        // synthesize 64-bit constants outside [-2^31, 2^31-1] via shift+or.
        if (val >= Integer.MIN_VALUE && val <= Integer.MAX_VALUE) {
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

    private Long tryConst(Expr e) {
        try {
            return ConstantEvaluator.eval(e, sema);
        } catch (CompileException ex) {
            return null;
        }
    }
}
