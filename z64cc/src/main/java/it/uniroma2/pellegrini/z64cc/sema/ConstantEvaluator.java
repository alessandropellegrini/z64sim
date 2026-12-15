/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.sema;

import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import it.uniroma2.pellegrini.z64cc.frontend.ast.Expr;

/**
 * Compile-time integer constant expression evaluator.
 */
public final class ConstantEvaluator {

    private ConstantEvaluator() {
    }

    public static long eval(Expr expr, SemanticAnalyzer sema) {
        if (expr instanceof Expr.IntLit) {
            return ((Expr.IntLit) expr).value;
        }
        if (expr instanceof Expr.Ident) {
            Expr.Ident id = (Expr.Ident) expr;
            Long ev = sema.getCurrentScope().lookupEnumConst(id.name);
            if (ev != null) return ev;
            throw new CompileException(expr.location, "not a compile-time constant: '" + id.name + "'");
        }
        if (expr instanceof Expr.SizeofType) {
            Type t = sema.resolveType(((Expr.SizeofType) expr).targetType);
            return t.getSize();
        }
        if (expr instanceof Expr.SizeofExpr) {
            Expr inner = ((Expr.SizeofExpr) expr).expr;
            sema.analyzeExpr(inner);
            return inner.type.getSize();
        }
        if (expr instanceof Expr.AlignofType) {
            Type t = sema.resolveType(((Expr.AlignofType) expr).targetType);
            return t.getAlignment();
        }
        if (expr instanceof Expr.Cast) {
            Expr.Cast c = (Expr.Cast) expr;
            Type target = sema.resolveType(c.targetType);
            // Support offsetof pattern: ((size_t)&(((type *)0)->member))
            long v = eval(c.expr, sema);
            return truncateToType(v, target);
        }
        if (expr instanceof Expr.Unary) {
            Expr.Unary u = (Expr.Unary) expr;
            if (u.op.equals("&") && u.operand instanceof Expr.Member) {
                return evalOffsetOf((Expr.Member) u.operand, sema);
            }
            long v = eval(u.operand, sema);
            switch (u.op) {
                case "+": return v;
                case "-": return -v;
                case "~": return ~v;
                case "!": return v == 0 ? 1L : 0L;
                default:
                    throw new CompileException(expr.location, "operator '" + u.op + "' not allowed in constant expression");
            }
        }
        if (expr instanceof Expr.Binary) {
            Expr.Binary b = (Expr.Binary) expr;
            long l = eval(b.left, sema);
            if (b.op.equals("&&")) return (l != 0 && eval(b.right, sema) != 0) ? 1L : 0L;
            if (b.op.equals("||")) return (l != 0 || eval(b.right, sema) != 0) ? 1L : 0L;
            long r = eval(b.right, sema);
            switch (b.op) {
                case "+": return l + r;
                case "-": return l - r;
                case "*": return l * r;
                case "/":
                    if (r == 0) throw new CompileException(expr.location, "division by zero in constant expression");
                    return l / r;
                case "%":
                    if (r == 0) throw new CompileException(expr.location, "modulo by zero in constant expression");
                    return l % r;
                case "<<": return l << r;
                case ">>": return l >> r;
                case "&": return l & r;
                case "|": return l | r;
                case "^": return l ^ r;
                case "==": return l == r ? 1L : 0L;
                case "!=": return l != r ? 1L : 0L;
                case "<": return l < r ? 1L : 0L;
                case "<=": return l <= r ? 1L : 0L;
                case ">": return l > r ? 1L : 0L;
                case ">=": return l >= r ? 1L : 0L;
                default:
                    throw new CompileException(expr.location, "unsupported operator in constant expression: " + b.op);
            }
        }
        if (expr instanceof Expr.Ternary) {
            Expr.Ternary t = (Expr.Ternary) expr;
            return eval(t.cond, sema) != 0 ? eval(t.thenExpr, sema) : eval(t.elseExpr, sema);
        }
        if (expr instanceof Expr.Generic) {
            sema.analyzeExpr(expr);
            return eval(((Expr.Generic) expr).selectedExpr, sema);
        }
        throw new CompileException(expr.location, "expression is not an integer constant expression");
    }

    private static long evalOffsetOf(Expr.Member m, SemanticAnalyzer sema) {
        long baseOff = 0;
        Type structType;
        if (m.arrow) {
            // Expect ((T *)0)->member
            if (m.base instanceof Expr.Cast) {
                Expr.Cast c = (Expr.Cast) m.base;
                Type ptr = sema.resolveType(c.targetType);
                if (!ptr.isPointer() || !ptr.getBase().isStructOrUnion()) {
                    throw new CompileException(m.location, "invalid offsetof base");
                }
                baseOff = eval(c.expr, sema);
                structType = ptr.getBase();
            } else {
                throw new CompileException(m.location, "not a constant address expression");
            }
        } else if (m.base instanceof Expr.Member) {
            Expr.Member inner = (Expr.Member) m.base;
            baseOff = evalOffsetOf(inner, sema);
            structType = inner.resolvedField.type;
        } else {
            throw new CompileException(m.location, "not a constant address expression");
        }
        Type.Field f = structType.findField(m.fieldName);
        if (f == null) {
            throw new CompileException(m.location, "no member '" + m.fieldName + "' in " + structType);
        }
        m.resolvedField = f;
        return baseOff + f.offset;
    }

    public static long truncateToType(long v, Type t) {
        if (t.isBool()) return v != 0 ? 1L : 0L;
        switch (t.getKind()) {
            case CHAR:  return t.isSigned() ? (byte) v : (v & 0xFFL);
            case SHORT: return t.isSigned() ? (short) v : (v & 0xFFFFL);
            case INT:   return t.isSigned() ? (int) v : (v & 0xFFFFFFFFL);
            default:    return v;
        }
    }
}
