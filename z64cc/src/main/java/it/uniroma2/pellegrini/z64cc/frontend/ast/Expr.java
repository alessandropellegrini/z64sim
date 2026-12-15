/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.frontend.ast;

import it.uniroma2.pellegrini.z64cc.frontend.SourceLocation;
import it.uniroma2.pellegrini.z64cc.sema.Symbol;
import it.uniroma2.pellegrini.z64cc.sema.Type;

import java.util.List;

/**
 * AST nodes for C11 expressions.
 */
public abstract class Expr {
    public final SourceLocation location;
    public Type type; // populated by SemanticAnalyzer

    protected Expr(SourceLocation location) {
        this.location = location;
    }

    public static final class IntLit extends Expr {
        public final long value;
        public final boolean unsignedLit;
        public final boolean longLit;
        public IntLit(SourceLocation loc, long value, boolean unsignedLit, boolean longLit) {
            super(loc);
            this.value = value;
            this.unsignedLit = unsignedLit;
            this.longLit = longLit;
        }
    }

    public static final class StringLit extends Expr {
        public final byte[] bytes;
        public StringLit(SourceLocation loc, byte[] bytes) {
            super(loc);
            this.bytes = bytes;
        }
    }

    public static final class Ident extends Expr {
        public final String name;
        public Symbol symbol; // populated by SemanticAnalyzer
        public boolean isEnumConst;
        public long enumValue;
        public Ident(SourceLocation loc, String name) {
            super(loc);
            this.name = name;
        }
    }

    public static final class Unary extends Expr {
        public final String op; // +, -, ~, !, *, &, ++, --
        public final Expr operand;
        public Unary(SourceLocation loc, String op, Expr operand) {
            super(loc);
            this.op = op;
            this.operand = operand;
        }
    }

    public static final class PostIncDec extends Expr {
        public final String op; // ++ or --
        public final Expr operand;
        public PostIncDec(SourceLocation loc, String op, Expr operand) {
            super(loc);
            this.op = op;
            this.operand = operand;
        }
    }

    public static final class Binary extends Expr {
        public final String op;
        public final Expr left;
        public final Expr right;
        public Binary(SourceLocation loc, String op, Expr left, Expr right) {
            super(loc);
            this.op = op;
            this.left = left;
            this.right = right;
        }
    }

    public static final class Assign extends Expr {
        public final String op; // =, +=, -=, *=, /=, %=, <<=, >>=, &=, ^=, |=
        public final Expr target;
        public final Expr value;
        public Assign(SourceLocation loc, String op, Expr target, Expr value) {
            super(loc);
            this.op = op;
            this.target = target;
            this.value = value;
        }
    }

    public static final class Ternary extends Expr {
        public final Expr cond;
        public final Expr thenExpr;
        public final Expr elseExpr;
        public Ternary(SourceLocation loc, Expr cond, Expr thenExpr, Expr elseExpr) {
            super(loc);
            this.cond = cond;
            this.thenExpr = thenExpr;
            this.elseExpr = elseExpr;
        }
    }

    public static final class Comma extends Expr {
        public final Expr left;
        public final Expr right;
        public Comma(SourceLocation loc, Expr left, Expr right) {
            super(loc);
            this.left = left;
            this.right = right;
        }
    }

    public static final class Call extends Expr {
        public final Expr callee;
        public final List<Expr> args;
        public Call(SourceLocation loc, Expr callee, List<Expr> args) {
            super(loc);
            this.callee = callee;
            this.args = args;
        }
    }

    public static final class Cast extends Expr {
        public final TypeNode targetType;
        public final Expr expr;
        public Cast(SourceLocation loc, TypeNode targetType, Expr expr) {
            super(loc);
            this.targetType = targetType;
            this.expr = expr;
        }
    }

    public static final class SizeofType extends Expr {
        public final TypeNode targetType;
        public SizeofType(SourceLocation loc, TypeNode targetType) {
            super(loc);
            this.targetType = targetType;
        }
    }

    public static final class SizeofExpr extends Expr {
        public final Expr expr;
        public SizeofExpr(SourceLocation loc, Expr expr) {
            super(loc);
            this.expr = expr;
        }
    }

    public static final class AlignofType extends Expr {
        public final TypeNode targetType;
        public AlignofType(SourceLocation loc, TypeNode targetType) {
            super(loc);
            this.targetType = targetType;
        }
    }

    public static final class Member extends Expr {
        public final Expr base;
        public final String fieldName;
        public final boolean arrow; // true for ->, false for .
        public Type.Field resolvedField;
        public Member(SourceLocation loc, Expr base, String fieldName, boolean arrow) {
            super(loc);
            this.base = base;
            this.fieldName = fieldName;
            this.arrow = arrow;
        }
    }

    public static final class Index extends Expr {
        public final Expr array;
        public final Expr index;
        public Index(SourceLocation loc, Expr array, Expr index) {
            super(loc);
            this.array = array;
            this.index = index;
        }
    }

    public static final class CompoundLit extends Expr {
        public final TypeNode typeNode;
        public final Decl.Initializer initializer;
        public int stackOffset; // assigned by SemanticAnalyzer if local
        public CompoundLit(SourceLocation loc, TypeNode typeNode, Decl.Initializer initializer) {
            super(loc);
            this.typeNode = typeNode;
            this.initializer = initializer;
        }
    }

    public static final class GenericAssoc {
        public final TypeNode typeNode; // null for default:
        public final Expr expr;
        public GenericAssoc(TypeNode typeNode, Expr expr) {
            this.typeNode = typeNode;
            this.expr = expr;
        }
    }

    public static final class Generic extends Expr {
        public final Expr controlling;
        public final List<GenericAssoc> associations;
        public Expr selectedExpr; // resolved by SemanticAnalyzer
        public Generic(SourceLocation loc, Expr controlling, List<GenericAssoc> associations) {
            super(loc);
            this.controlling = controlling;
            this.associations = associations;
        }
    }

    public static final class VaArg extends Expr {
        public final Expr apExpr;
        public final TypeNode typeNode;
        public VaArg(SourceLocation loc, Expr apExpr, TypeNode typeNode) {
            super(loc);
            this.apExpr = apExpr;
            this.typeNode = typeNode;
        }
    }
}
