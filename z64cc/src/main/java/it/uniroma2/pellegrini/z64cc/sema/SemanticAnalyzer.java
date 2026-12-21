/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.sema;

import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import it.uniroma2.pellegrini.z64cc.frontend.SourceLocation;
import it.uniroma2.pellegrini.z64cc.frontend.ast.*;

import java.util.*;

/**
 * Semantic analyzer, LP64 type checker, C11 _Static_assert / _Generic resolver,
 * stack frame allocator, and <threads.h> usage guard.
 */
public class SemanticAnalyzer {

    private static final Set<String> THREADS_H_SYMBOLS = new HashSet<>(Arrays.asList(
            "thrd_t", "mtx_t", "cnd_t", "tss_t", "once_flag", "thrd_start_t",
            "thrd_create", "thrd_join", "thrd_exit", "thrd_current", "thrd_yield",
            "mtx_init", "mtx_lock", "mtx_unlock", "mtx_destroy",
            "cnd_init", "cnd_wait", "cnd_signal", "cnd_broadcast", "cnd_destroy",
            "call_once"
    ));

    private Scope currentScope = new Scope(null);
    private Decl.Function currentFunction = null;
    private int currentStackBytes = 0;
    private final List<Symbol> currentFnLocals = new ArrayList<>();
    private int loopDepth = 0;
    private final Deque<Stmt.Switch> switchStack = new ArrayDeque<>();
    private final List<Decl.Var> staticLocals = new ArrayList<>();
    private int staticLocalCounter = 0;

    private boolean suppressThreadsGuard = false;

    public Scope getCurrentScope() {
        return currentScope;
    }

    public List<Decl.Var> getStaticLocals() {
        return staticLocals;
    }

    public void analyze(Decl.TranslationUnit tu) {
        for (Decl d : tu.declarations) {
            analyzeTopLevelDecl(d);
        }
    }

    private void pushScope() {
        currentScope = new Scope(currentScope);
    }

    private void popScope() {
        currentScope = currentScope.getParent();
    }

    // ---- Type resolution ----

    public Type resolveType(TypeNode tn) {
        if (tn == null) return Type.VOID;
        if (tn.resolvedType != null) return tn.resolvedType;

        if (tn instanceof TypeNode.Primitive) {
            tn.resolvedType = ((TypeNode.Primitive) tn).type;
            return tn.resolvedType;
        }
        if (tn instanceof TypeNode.TypedefRef) {
            TypeNode.TypedefRef ref = (TypeNode.TypedefRef) tn;
            if (THREADS_H_SYMBOLS.contains(ref.name) && !suppressThreadsGuard && !isThreadsHeaderLoc(ref.location)) {
                throw new CompileException(ref.location,
                        "C11 <threads.h> type '" + ref.name + "' is recognized but not yet supported (planned for future standard library)");
            }
            Type t = currentScope.lookupTypedef(ref.name);
            if (t == null) {
                throw new CompileException(ref.location, "unknown type name '" + ref.name + "'");
            }
            tn.resolvedType = t;
            return t;
        }
        if (tn instanceof TypeNode.Pointer) {
            Type base = resolveType(((TypeNode.Pointer) tn).base);
            tn.resolvedType = Type.pointerTo(base);
            return tn.resolvedType;
        }
        if (tn instanceof TypeNode.Array) {
            TypeNode.Array arr = (TypeNode.Array) tn;
            Type elem = resolveType(arr.element);
            int len = -1;
            if (arr.lengthExpr != null) {
                long v = ConstantEvaluator.eval(arr.lengthExpr, this);
                if (v < 0) throw new CompileException(arr.location, "negative array size: " + v);
                len = (int) v;
            }
            tn.resolvedType = Type.arrayOf(elem, len);
            return tn.resolvedType;
        }
        if (tn instanceof TypeNode.Function) {
            TypeNode.Function fn = (TypeNode.Function) tn;
            Type ret = resolveType(fn.returnType);
            List<Type> pTypes = new ArrayList<>();
            for (Decl.Param p : fn.params) {
                Type pt = resolveType(p.type);
                // C parameter adjustment: array -> pointer, function -> function pointer
                if (pt.isArray() || pt.isFunction()) pt = pt.decay();
                pTypes.add(pt);
            }
            tn.resolvedType = Type.function(ret, pTypes, fn.variadic);
            return tn.resolvedType;
        }
        if (tn instanceof TypeNode.StructOrUnion) {
            TypeNode.StructOrUnion su = (TypeNode.StructOrUnion) tn;
            Type t = null;
            if (su.tag != null) {
                t = (su.fields != null) ? currentScope.lookupTagLocal(su.tag) : currentScope.lookupTag(su.tag);
            }
            if (t == null) {
                t = Type.incompleteStruct(su.tag, su.isUnion);
                if (su.tag != null) {
                    currentScope.defineTag(su.tag, t);
                }
            }
            if (su.fields != null) {
                List<Type.Field> resolvedFields = new ArrayList<>();
                int maxExplicitAlign = 1;
                for (TypeNode.StructField f : su.fields) {
                    Type ft = resolveType(f.type);
                    if (!ft.isComplete()) {
                        throw new CompileException(f.location, "field '" + f.name + "' has incomplete type " + ft);
                    }
                    if (f.explicitAlign > maxExplicitAlign) maxExplicitAlign = f.explicitAlign;
                    if (f.bitWidthExpr != null) {
                        if (!ft.isInteger()) {
                            throw new CompileException(f.location, "bitfield must have integer type, got " + ft);
                        }
                        int bw = (int) ConstantEvaluator.eval(f.bitWidthExpr, this);
                        if (bw < 0 || bw > ft.getSize() * 8) {
                            throw new CompileException(f.location,
                                    "bitfield width " + bw + " out of range for type " + ft);
                        }
                        resolvedFields.add(new Type.Field(f.name, ft, 0, bw, 0));
                    } else {
                        resolvedFields.add(new Type.Field(f.name, ft, 0));
                    }
                }
                t.defineFields(resolvedFields, maxExplicitAlign, su.packed);
            }
            tn.resolvedType = t;
            return t;
        }
        if (tn instanceof TypeNode.EnumType) {
            TypeNode.EnumType en = (TypeNode.EnumType) tn;
            if (en.enumerators != null) {
                long nextVal = 0;
                for (TypeNode.Enumerator e : en.enumerators) {
                    if (e.valueExpr != null) {
                        nextVal = ConstantEvaluator.eval(e.valueExpr, this);
                    }
                    currentScope.defineEnumConst(e.name, nextVal);
                    nextVal++;
                }
            }
            tn.resolvedType = Type.INT;
            return Type.INT;
        }
        throw new CompileException(tn.location, "unsupported type node: " + tn.getClass().getSimpleName());
    }

    private boolean isThreadsHeaderLoc(SourceLocation loc) {
        return loc != null && loc.getFile() != null && loc.getFile().endsWith("threads.h");
    }

    // ---- Declarations ----

    private void analyzeTopLevelDecl(Decl d) {
        if (d instanceof Decl.StaticAssert) {
            checkStaticAssert((Decl.StaticAssert) d);
        } else if (d instanceof Decl.Typedef) {
            Decl.Typedef td = (Decl.Typedef) d;
            Type t = resolveType(td.type);
            currentScope.defineTypedef(td.name, t);
        } else if (d instanceof Decl.TagOnly) {
            resolveType(((Decl.TagOnly) d).type);
        } else if (d instanceof Decl.Var) {
            analyzeGlobalVar((Decl.Var) d);
        } else if (d instanceof Decl.Function) {
            analyzeFunction((Decl.Function) d);
        }
    }

    private void checkStaticAssert(Decl.StaticAssert sa) {
        long val = ConstantEvaluator.eval(sa.condition, this);
        if (val == 0) {
            String msg = sa.message == null || sa.message.isEmpty() ? "static assertion failed" : "static assertion failed: " + sa.message;
            throw new CompileException(sa.location, msg);
        }
    }

    private void analyzeGlobalVar(Decl.Var v) {
        Type t = resolveType(v.type);
        t = inferArrayLengthFromInit(t, v.init, v.location);
        v.type.resolvedType = t;

        Symbol existing = currentScope.lookupSymbolLocal(v.name);
        Symbol sym;
        if (existing != null) {
            sym = existing;
            if (!v.isExtern) sym.defined = true;
            if (sym.type.isArray() && !sym.type.isComplete() && t.isComplete()) {
                sym.type = t;
            }
        } else {
            sym = new Symbol(v.name, Symbol.Kind.GLOBAL_VAR, t, v.location, v.isStatic, v.isExtern);
            sym.defined = !v.isExtern;
            sym.explicitAlign = v.explicitAlign;
            currentScope.defineSymbol(v.name, sym);
        }
        v.symbol = sym;

        if (v.init != null) {
            sym.defined = true;
            analyzeInitializer(v.init, t);
        }
    }

    private void analyzeFunction(Decl.Function fn) {
        boolean prevSuppress = suppressThreadsGuard;
        if (fn.body == null && THREADS_H_SYMBOLS.contains(fn.name)) {
            suppressThreadsGuard = true;
        }
        try {
            analyzeFunctionInner(fn);
        } finally {
            suppressThreadsGuard = prevSuppress;
        }
    }

    private void analyzeFunctionInner(Decl.Function fn) {
        Type retType = resolveType(fn.returnType);
        List<Type> paramTypes = new ArrayList<>();
        for (Decl.Param p : fn.params) {
            Type pt = resolveType(p.type);
            if (pt.isArray() || pt.isFunction()) pt = pt.decay();
            p.type.resolvedType = pt;
            paramTypes.add(pt);
        }
        Type fnType = Type.function(retType, paramTypes, fn.variadic);
        fn.resolvedType = fnType;
        fn.returnsViaHiddenPtr = retType.isStructOrUnion() && retType.getSize() > 8;

        Symbol sym = currentScope.lookupSymbolLocal(fn.name);
        if (sym == null) {
            sym = new Symbol(fn.name, Symbol.Kind.FUNCTION, fnType, fn.location, fn.isStatic, fn.isExtern);
            sym.interruptVector = fn.interruptVector;
            currentScope.defineSymbol(fn.name, sym);
        }
        if (fn.body != null) {
            sym.defined = true;
            if (fn.interruptVector != null) sym.interruptVector = fn.interruptVector;
        }
        fn.symbol = sym;

        if (fn.body == null) return;

        // Analyze function body
        Decl.Function prevFn = currentFunction;
        int prevStack = currentStackBytes;
        List<Symbol> prevLocals = new ArrayList<>(currentFnLocals);
        currentFnLocals.clear();
        currentFunction = fn;
        currentStackBytes = 0;

        pushScope();
        int regArgCount = fn.returnsViaHiddenPtr ? 5 : 6;
        if (fn.variadic) {
            // Contiguous 48-byte register save area at -48(%rbp)..-8(%rbp) for %rdi..%r9
            allocStackSlot(48, 8);
        } else if (fn.returnsViaHiddenPtr) {
            allocStackSlot(8, 8);
        }
        String[] argRegs = {"%rdi", "%rsi", "%rdx", "%rcx", "%r8", "%r9"};
        for (int i = 0; i < fn.params.size(); i++) {
            Decl.Param p = fn.params.get(i);
            Type pt = p.type.resolvedType;
            String pname = p.name != null ? p.name : ("__param_" + i);
            Symbol psym = new Symbol(pname, Symbol.Kind.PARAM, pt, p.location, false, false);
            if (fn.variadic && i < regArgCount) {
                int regSlot = fn.returnsViaHiddenPtr ? (i + 1) : i;
                psym.stackOffset = -48 + regSlot * 8;
                psym.addressTaken = true;
            } else if (i < regArgCount && !pt.isStructOrUnion()) {
                psym.stackOffset = allocStackSlot(Math.max(8, pt.getSize()), Math.max(8, pt.getAlignment()));
                int regSlot = fn.returnsViaHiddenPtr ? (i + 1) : i;
                psym.preferredReg = argRegs[regSlot];
            } else if (i < regArgCount) {
                psym.stackOffset = allocStackSlot(pt.getSize(), Math.max(8, pt.getAlignment()));
                psym.addressTaken = true;
            } else {
                // Passed on stack above saved %rbp and return address: 16(%rbp), 24(%rbp), ...
                psym.stackOffset = 16 + (i - regArgCount) * 8;
                psym.addressTaken = true;
            }
            p.symbol = psym;
            currentFnLocals.add(psym);
            if (p.name != null) {
                currentScope.defineSymbol(p.name, psym);
            }
        }

        analyzeBlockItems(fn.body.items);

        // Promote non-address-taken scalar params & locals to virtual registers
        if (!fn.variadic && fn.interruptVector == null) {
            int nextVreg = 0;
            for (Symbol localSym : currentFnLocals) {
                if (!localSym.addressTaken && localSym.stackOffset < 0
                        && localSym.type != null && localSym.type.isScalar() && localSym.explicitAlign == 0) {
                    localSym.vreg = nextVreg++;
                }
            }
        }

        popScope();
        fn.frameSize = Type.alignUp(currentStackBytes, 8);
        currentFunction = prevFn;
        currentStackBytes = prevStack;
        currentFnLocals.clear();
        currentFnLocals.addAll(prevLocals);
    }

    private int allocStackSlot(int size, int align) {
        int a = Math.max(align, 8);
        int s = Math.max(size, 8);
        currentStackBytes = Type.alignUp(currentStackBytes + s, a);
        return -currentStackBytes;
    }

    private Type inferArrayLengthFromInit(Type t, Decl.Initializer init, SourceLocation loc) {
        if (!t.isArray() || t.getArrayLength() >= 0 || init == null) return t;
        if (init instanceof Decl.Initializer.ExprInit) {
            Expr e = ((Decl.Initializer.ExprInit) init).expr;
            if (e instanceof Expr.StringLit && t.getBase().getKind() == Type.Kind.CHAR) {
                return Type.arrayOf(t.getBase(), ((Expr.StringLit) e).bytes.length + 1);
            }
        }
        if (init instanceof Decl.Initializer.InitList) {
            Decl.Initializer.InitList list = (Decl.Initializer.InitList) init;
            int maxIdx = 0;
            int curIdx = 0;
            for (Decl.Initializer.ListEntry entry : list.entries) {
                if (!entry.designators.isEmpty() && entry.designators.get(0).indexExpr != null) {
                    curIdx = (int) ConstantEvaluator.eval(entry.designators.get(0).indexExpr, this);
                }
                curIdx++;
                if (curIdx > maxIdx) maxIdx = curIdx;
            }
            return Type.arrayOf(t.getBase(), maxIdx);
        }
        return t;
    }

    private void analyzeInitializer(Decl.Initializer init, Type targetType) {
        if (init instanceof Decl.Initializer.ExprInit) {
            analyzeExpr(((Decl.Initializer.ExprInit) init).expr);
        } else if (init instanceof Decl.Initializer.InitList) {
            Decl.Initializer.InitList list = (Decl.Initializer.InitList) init;
            int idx = 0;
            for (Decl.Initializer.ListEntry entry : list.entries) {
                Type elemType = targetType;
                if (!entry.designators.isEmpty()) {
                    for (Decl.Initializer.Designator des : entry.designators) {
                        if (des.fieldName != null) {
                            if (!elemType.isStructOrUnion()) {
                                throw new CompileException(init.location, "field designator on non-struct type " + elemType);
                            }
                            Type.Field f = elemType.findField(des.fieldName);
                            if (f == null) {
                                throw new CompileException(init.location, "no field '" + des.fieldName + "' in " + elemType);
                            }
                            elemType = f.type;
                        } else if (des.indexExpr != null) {
                            ConstantEvaluator.eval(des.indexExpr, this);
                            if (!elemType.isArray()) {
                                throw new CompileException(init.location, "index designator on non-array type " + elemType);
                            }
                            elemType = elemType.getBase();
                        }
                    }
                } else {
                    if (targetType.isArray()) {
                        elemType = targetType.getBase();
                    } else if (targetType.isStructOrUnion() && targetType.getFields() != null && idx < targetType.getFields().size()) {
                        elemType = targetType.getFields().get(idx).type;
                    }
                }
                analyzeInitializer(entry.value, elemType);
                idx++;
            }
        }
    }

    // ---- Statements ----

    private void analyzeBlockItems(List<Stmt> items) {
        for (Stmt s : items) {
            analyzeStmt(s);
        }
    }

    private void analyzeStmt(Stmt s) {
        if (s == null) return;
        if (s instanceof Stmt.Block) {
            pushScope();
            analyzeBlockItems(((Stmt.Block) s).items);
            popScope();
        } else if (s instanceof Stmt.DeclStmt) {
            for (Decl d : ((Stmt.DeclStmt) s).decls) {
                if (d instanceof Decl.StaticAssert) {
                    checkStaticAssert((Decl.StaticAssert) d);
                } else if (d instanceof Decl.Typedef) {
                    Decl.Typedef td = (Decl.Typedef) d;
                    currentScope.defineTypedef(td.name, resolveType(td.type));
                } else if (d instanceof Decl.TagOnly) {
                    resolveType(((Decl.TagOnly) d).type);
                } else if (d instanceof Decl.Var) {
                    analyzeLocalVar((Decl.Var) d);
                } else if (d instanceof Decl.Function) {
                    analyzeFunction((Decl.Function) d);
                }
            }
        } else if (s instanceof Stmt.ExprStmt) {
            Expr e = ((Stmt.ExprStmt) s).expr;
            if (e != null) analyzeExpr(e);
        } else if (s instanceof Stmt.If) {
            Stmt.If ifs = (Stmt.If) s;
            analyzeExpr(ifs.cond);
            analyzeStmt(ifs.thenBranch);
            analyzeStmt(ifs.elseBranch);
        } else if (s instanceof Stmt.While) {
            Stmt.While ws = (Stmt.While) s;
            analyzeExpr(ws.cond);
            loopDepth++;
            analyzeStmt(ws.body);
            loopDepth--;
        } else if (s instanceof Stmt.DoWhile) {
            Stmt.DoWhile dw = (Stmt.DoWhile) s;
            loopDepth++;
            analyzeStmt(dw.body);
            loopDepth--;
            analyzeExpr(dw.cond);
        } else if (s instanceof Stmt.For) {
            Stmt.For fs = (Stmt.For) s;
            pushScope();
            analyzeStmt(fs.initStmt);
            if (fs.cond != null) analyzeExpr(fs.cond);
            if (fs.post != null) analyzeExpr(fs.post);
            loopDepth++;
            analyzeStmt(fs.body);
            loopDepth--;
            popScope();
        } else if (s instanceof Stmt.Switch) {
            Stmt.Switch sw = (Stmt.Switch) s;
            analyzeExpr(sw.expr);
            sw.cases = new ArrayList<>();
            switchStack.push(sw);
            analyzeStmt(sw.body);
            switchStack.pop();
        } else if (s instanceof Stmt.Case) {
            Stmt.Case cs = (Stmt.Case) s;
            if (switchStack.isEmpty()) {
                throw new CompileException(cs.location, "'case' statement not inside switch");
            }
            cs.resolvedValue = ConstantEvaluator.eval(cs.expr, this);
            Stmt.Switch sw = switchStack.peek();
            for (Stmt.Case prev : sw.cases) {
                if (prev.resolvedValue == cs.resolvedValue) {
                    throw new CompileException(cs.location, "duplicate case value: " + cs.resolvedValue);
                }
            }
            sw.cases.add(cs);
            analyzeStmt(cs.stmt);
        } else if (s instanceof Stmt.Default) {
            Stmt.Default ds = (Stmt.Default) s;
            if (switchStack.isEmpty()) {
                throw new CompileException(ds.location, "'default' statement not inside switch");
            }
            Stmt.Switch sw = switchStack.peek();
            if (sw.defaultCase != null) {
                throw new CompileException(ds.location, "duplicate 'default' label in switch");
            }
            sw.defaultCase = ds;
            analyzeStmt(ds.stmt);
        } else if (s instanceof Stmt.Break) {
            if (loopDepth == 0 && switchStack.isEmpty()) {
                throw new CompileException(s.location, "'break' statement not within loop or switch");
            }
        } else if (s instanceof Stmt.Continue) {
            if (loopDepth == 0) {
                throw new CompileException(s.location, "'continue' statement not within loop");
            }
        } else if (s instanceof Stmt.Return) {
            Stmt.Return rs = (Stmt.Return) s;
            if (rs.expr != null) analyzeExpr(rs.expr);
        } else if (s instanceof Stmt.Label) {
            analyzeStmt(((Stmt.Label) s).stmt);
        } else if (s instanceof Stmt.InlineAsm) {
            Stmt.InlineAsm ia = (Stmt.InlineAsm) s;
            for (Stmt.AsmOperand op : ia.outputs) {
                analyzeExpr(op.expr);
                markAddressTaken(op.expr);
            }
            for (Stmt.AsmOperand op : ia.inputs) {
                analyzeExpr(op.expr);
                if (op.constraint.contains("m")) {
                    markAddressTaken(op.expr);
                }
            }
        }
    }

    private void analyzeLocalVar(Decl.Var v) {
        Type t = resolveType(v.type);
        t = inferArrayLengthFromInit(t, v.init, v.location);
        v.type.resolvedType = t;

        if (v.isStatic) {
            Symbol sym = new Symbol(v.name, Symbol.Kind.STATIC_LOCAL_VAR, t, v.location, true, false);
            sym.defined = true;
            sym.explicitAlign = v.explicitAlign;
            sym.asmLabel = ".z64_sl_" + (staticLocalCounter++);
            v.symbol = sym;
            currentScope.defineSymbol(v.name, sym);
            if (v.init != null) analyzeInitializer(v.init, t);
            staticLocals.add(v);
            return;
        }

        Symbol sym = new Symbol(v.name, Symbol.Kind.LOCAL_VAR, t, v.location, false, v.isExtern);
        sym.defined = true;
        sym.explicitAlign = v.explicitAlign;
        int align = Math.max(t.getAlignment(), v.explicitAlign);
        sym.stackOffset = allocStackSlot(t.getSize(), align);
        if (!t.isScalar()) sym.addressTaken = true;
        v.symbol = sym;
        currentFnLocals.add(sym);
        currentScope.defineSymbol(v.name, sym);

        if (v.init != null) {
            analyzeInitializer(v.init, t);
        }
    }

    // ---- Expressions ----

    public Type analyzeExpr(Expr expr) {
        if (expr instanceof Expr.IntLit) {
            Expr.IntLit lit = (Expr.IntLit) expr;
            if (lit.longLit) {
                expr.type = lit.unsignedLit ? Type.ULONG : Type.LONG;
            } else if (lit.unsignedLit) {
                expr.type = (lit.value < 0 || lit.value > 0xFFFFFFFFL) ? Type.ULONG : Type.UINT;
            } else {
                expr.type = (lit.value > Integer.MAX_VALUE || lit.value < Integer.MIN_VALUE) ? Type.LONG : Type.INT;
            }
            return expr.type;
        }
        if (expr instanceof Expr.StringLit) {
            Expr.StringLit sl = (Expr.StringLit) expr;
            expr.type = Type.arrayOf(Type.CHAR, sl.bytes.length + 1);
            return expr.type;
        }
        if (expr instanceof Expr.Ident) {
            Expr.Ident id = (Expr.Ident) expr;
            if (THREADS_H_SYMBOLS.contains(id.name) && !isThreadsHeaderLoc(id.location)) {
                throw new CompileException(id.location,
                        "C11 <threads.h> construct '" + id.name + "' is recognized but not yet supported (planned for future standard library)");
            }
            Long ev = currentScope.lookupEnumConst(id.name);
            if (ev != null) {
                id.isEnumConst = true;
                id.enumValue = ev;
                expr.type = Type.INT;
                return Type.INT;
            }
            Symbol sym = currentScope.lookupSymbol(id.name);
            if (sym == null) {
                throw new CompileException(id.location, "undeclared identifier '" + id.name + "'");
            }
            id.symbol = sym;
            expr.type = sym.type;
            return sym.type;
        }
        if (expr instanceof Expr.Unary) {
            Expr.Unary u = (Expr.Unary) expr;
            Type ot = analyzeExpr(u.operand);
            switch (u.op) {
                case "&":
                    if (u.operand instanceof Expr.Member && ((Expr.Member) u.operand).resolvedField != null
                            && ((Expr.Member) u.operand).resolvedField.isBitfield()) {
                        throw new CompileException(u.location, "cannot take address of bitfield");
                    }
                    markAddressTaken(u.operand);
                    expr.type = Type.pointerTo(ot);
                    return expr.type;
                case "*": {
                    Type decayed = ot.decay();
                    if (!decayed.isPointer()) {
                        throw new CompileException(u.location, "cannot dereference non-pointer type " + ot);
                    }
                    expr.type = decayed.getBase();
                    return expr.type;
                }
                case "+":
                case "-":
                case "~":
                    expr.type = Type.integerPromote(ot);
                    return expr.type;
                case "!":
                    expr.type = Type.INT;
                    return Type.INT;
                case "++":
                case "--":
                    expr.type = ot;
                    return ot;
                default:
                    throw new CompileException(u.location, "unknown unary operator: " + u.op);
            }
        }
        if (expr instanceof Expr.PostIncDec) {
            Expr.PostIncDec p = (Expr.PostIncDec) expr;
            expr.type = analyzeExpr(p.operand);
            return expr.type;
        }
        if (expr instanceof Expr.Binary) {
            Expr.Binary b = (Expr.Binary) expr;
            Type lt = analyzeExpr(b.left).decay();
            Type rt = analyzeExpr(b.right).decay();
            switch (b.op) {
                case "+":
                    if (lt.isPointer() && rt.isInteger()) { expr.type = lt; return lt; }
                    if (lt.isInteger() && rt.isPointer()) { expr.type = rt; return rt; }
                    expr.type = Type.usualArithmeticConversion(lt, rt);
                    return expr.type;
                case "-":
                    if (lt.isPointer() && rt.isInteger()) { expr.type = lt; return lt; }
                    if (lt.isPointer() && rt.isPointer()) { expr.type = Type.LONG; return Type.LONG; }
                    expr.type = Type.usualArithmeticConversion(lt, rt);
                    return expr.type;
                case "*": case "/": case "%": case "&": case "|": case "^":
                    expr.type = Type.usualArithmeticConversion(lt, rt);
                    return expr.type;
                case "<<": case ">>":
                    expr.type = Type.integerPromote(lt);
                    return expr.type;
                case "==": case "!=": case "<": case "<=": case ">": case ">=":
                case "&&": case "||":
                    expr.type = Type.INT;
                    return Type.INT;
                default:
                    throw new CompileException(b.location, "unknown binary operator: " + b.op);
            }
        }
        if (expr instanceof Expr.Assign) {
            Expr.Assign a = (Expr.Assign) expr;
            Type lt = analyzeExpr(a.target);
            analyzeExpr(a.value);
            expr.type = lt;
            return lt;
        }
        if (expr instanceof Expr.Ternary) {
            Expr.Ternary t = (Expr.Ternary) expr;
            analyzeExpr(t.cond);
            Type tt = analyzeExpr(t.thenExpr).decay();
            Type et = analyzeExpr(t.elseExpr).decay();
            if (tt.isVoid() || et.isVoid()) expr.type = Type.VOID;
            else if (tt.isPointer()) expr.type = tt;
            else if (et.isPointer()) expr.type = et;
            else if (tt.isStructOrUnion()) expr.type = tt;
            else expr.type = Type.usualArithmeticConversion(tt, et);
            return expr.type;
        }
        if (expr instanceof Expr.Comma) {
            Expr.Comma c = (Expr.Comma) expr;
            analyzeExpr(c.left);
            expr.type = analyzeExpr(c.right).decay();
            return expr.type;
        }
        if (expr instanceof Expr.Cast) {
            Expr.Cast c = (Expr.Cast) expr;
            Type target = resolveType(c.targetType);
            analyzeExpr(c.expr);
            expr.type = target;
            return target;
        }
        if (expr instanceof Expr.SizeofType) {
            resolveType(((Expr.SizeofType) expr).targetType);
            expr.type = Type.ULONG;
            return Type.ULONG;
        }
        if (expr instanceof Expr.SizeofExpr) {
            analyzeExpr(((Expr.SizeofExpr) expr).expr);
            expr.type = Type.ULONG;
            return Type.ULONG;
        }
        if (expr instanceof Expr.AlignofType) {
            resolveType(((Expr.AlignofType) expr).targetType);
            expr.type = Type.ULONG;
            return Type.ULONG;
        }
        if (expr instanceof Expr.Index) {
            Expr.Index idx = (Expr.Index) expr;
            Type at = analyzeExpr(idx.array).decay();
            Type it = analyzeExpr(idx.index).decay();
            if (at.isPointer()) {
                expr.type = at.getBase();
            } else if (it.isPointer()) {
                expr.type = it.getBase();
            } else {
                throw new CompileException(idx.location, "subscripted value is neither array nor pointer");
            }
            return expr.type;
        }
        if (expr instanceof Expr.Member) {
            Expr.Member m = (Expr.Member) expr;
            Type bt = analyzeExpr(m.base).decay();
            Type structType;
            if (m.arrow) {
                if (!bt.isPointer() || !bt.getBase().isStructOrUnion()) {
                    throw new CompileException(m.location, "'->' requires pointer to struct or union, got " + bt);
                }
                structType = bt.getBase();
            } else {
                if (!bt.isStructOrUnion()) {
                    throw new CompileException(m.location, "'.' requires struct or union, got " + bt);
                }
                structType = bt;
            }
            Type.Field f = structType.findField(m.fieldName);
            if (f == null) {
                throw new CompileException(m.location, "no member named '" + m.fieldName + "' in " + structType);
            }
            m.resolvedField = f;
            expr.type = f.type;
            return f.type;
        }
        if (expr instanceof Expr.Call) {
            Expr.Call call = (Expr.Call) expr;
            // Handle compiler builtins
            if (call.callee instanceof Expr.Ident) {
                String name = ((Expr.Ident) call.callee).name;
                if (THREADS_H_SYMBOLS.contains(name)) {
                    throw new CompileException(call.location,
                            "C11 <threads.h> function '" + name + "' is recognized but not yet supported (planned for future standard library)");
                }
                Type builtinRet = checkBuiltinCall(name, call);
                if (builtinRet != null) {
                    expr.type = builtinRet;
                    return builtinRet;
                }
            }
            Type ct = analyzeExpr(call.callee).decay();
            for (Expr arg : call.args) {
                analyzeExpr(arg);
            }
            if (!ct.isPointer() || !ct.getBase().isFunction()) {
                throw new CompileException(call.location, "called object is not a function or function pointer: " + ct);
            }
            Type fnType = ct.getBase();
            expr.type = fnType.getBase();
            return expr.type;
        }
        if (expr instanceof Expr.CompoundLit) {
            Expr.CompoundLit cl = (Expr.CompoundLit) expr;
            Type t = resolveType(cl.typeNode);
            t = inferArrayLengthFromInit(t, cl.initializer, cl.location);
            cl.typeNode.resolvedType = t;
            analyzeInitializer(cl.initializer, t);
            if (currentFunction != null) {
                cl.stackOffset = allocStackSlot(t.getSize(), t.getAlignment());
            }
            expr.type = t;
            return t;
        }
        if (expr instanceof Expr.Generic) {
            Expr.Generic g = (Expr.Generic) expr;
            Type ctrlType = analyzeExpr(g.controlling).decay();
            Expr matched = null;
            Expr defaultExpr = null;
            for (Expr.GenericAssoc a : g.associations) {
                if (a.typeNode == null) {
                    defaultExpr = a.expr;
                } else {
                    Type assocType = resolveType(a.typeNode);
                    if (ctrlType.sameType(assocType)) {
                        matched = a.expr;
                    }
                }
            }
            g.selectedExpr = matched != null ? matched : defaultExpr;
            if (g.selectedExpr == null) {
                throw new CompileException(g.location, "no matching association in _Generic for type " + ctrlType);
            }
            expr.type = analyzeExpr(g.selectedExpr);
            return expr.type;
        }
        if (expr instanceof Expr.VaArg) {
            Expr.VaArg va = (Expr.VaArg) expr;
            analyzeExpr(va.apExpr);
            Type target = resolveType(va.typeNode);
            expr.type = target;
            return target;
        }
        throw new CompileException(expr.location, "unhandled expression node: " + expr.getClass().getSimpleName());
    }

    private void markAddressTaken(Expr e) {
        if (e instanceof Expr.Ident && ((Expr.Ident) e).symbol != null) {
            ((Expr.Ident) e).symbol.addressTaken = true;
        } else if (e instanceof Expr.Member) {
            markAddressTaken(((Expr.Member) e).base);
        }
    }

    private Type checkBuiltinCall(String name, Expr.Call call) {
        switch (name) {
            case "__builtin_inb":
                for (Expr a : call.args) analyzeExpr(a);
                return Type.UCHAR;
            case "__builtin_inw":
                for (Expr a : call.args) analyzeExpr(a);
                return Type.USHORT;
            case "__builtin_inl":
                for (Expr a : call.args) analyzeExpr(a);
                return Type.UINT;
            case "__builtin_inq":
                for (Expr a : call.args) analyzeExpr(a);
                return Type.ULONG;
            case "__builtin_outb":
            case "__builtin_outw":
            case "__builtin_outl":
            case "__builtin_outq":
            case "__builtin_hlt":
            case "__builtin_cli":
            case "__builtin_sti":
            case "__builtin_int":
            case "__builtin_va_start":
                for (Expr a : call.args) analyzeExpr(a);
                return Type.VOID;
            case "__builtin_atomic_exchange":
            case "__builtin_atomic_fetch_add":
            case "__builtin_atomic_fetch_sub":
            case "__builtin_atomic_fetch_or":
            case "__builtin_atomic_fetch_xor":
            case "__builtin_atomic_fetch_and": {
                for (Expr a : call.args) analyzeExpr(a);
                Type ptrT = call.args.get(0).type.decay();
                return ptrT.isPointer() ? ptrT.getBase() : Type.LONG;
            }
            case "__builtin_atomic_cas":
                for (Expr a : call.args) analyzeExpr(a);
                return Type.BOOL;
            default:
                return null;
        }
    }
}
