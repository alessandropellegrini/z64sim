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
 * AST nodes for C11 declarations, initializers, and translation units.
 */
public abstract class Decl {
    public final SourceLocation location;

    protected Decl(SourceLocation location) {
        this.location = location;
    }

    public static final class TranslationUnit {
        public final String fileName;
        public final List<Decl> declarations;
        public TranslationUnit(String fileName, List<Decl> declarations) {
            this.fileName = fileName;
            this.declarations = declarations;
        }
    }

    public static final class Param {
        public final SourceLocation location;
        public final String name; // nullable in prototypes
        public final TypeNode type;
        public Symbol symbol;
        public Param(SourceLocation loc, String name, TypeNode type) {
            this.location = loc;
            this.name = name;
            this.type = type;
        }
    }

    public static final class Function extends Decl {
        public final String name;
        public final TypeNode returnType;
        public final List<Param> params;
        public final boolean variadic;
        public final boolean isStatic;
        public final boolean isExtern;
        public final boolean isInline;
        public final Integer interruptVector; // non-null for __attribute__((interrupt(ivn)))
        public final Stmt.Block body; // null for forward declaration/prototype
        public Type resolvedType;
        public Symbol symbol;
        public int frameSize; // computed by SemanticAnalyzer
        public boolean returnsViaHiddenPtr;

        public Function(SourceLocation loc, String name, TypeNode returnType, List<Param> params,
                        boolean variadic, boolean isStatic, boolean isExtern, boolean isInline,
                        Integer interruptVector, Stmt.Block body) {
            super(loc);
            this.name = name;
            this.returnType = returnType;
            this.params = params;
            this.variadic = variadic;
            this.isStatic = isStatic;
            this.isExtern = isExtern;
            this.isInline = isInline;
            this.interruptVector = interruptVector;
            this.body = body;
        }
    }

    public static final class Var extends Decl {
        public final String name;
        public final TypeNode type;
        public final Initializer init; // nullable
        public final boolean isStatic;
        public final boolean isExtern;
        public final int explicitAlign; // 0 if none
        public Symbol symbol;

        public Var(SourceLocation loc, String name, TypeNode type, Initializer init,
                   boolean isStatic, boolean isExtern, int explicitAlign) {
            super(loc);
            this.name = name;
            this.type = type;
            this.init = init;
            this.isStatic = isStatic;
            this.isExtern = isExtern;
            this.explicitAlign = explicitAlign;
        }
    }

    public static final class Typedef extends Decl {
        public final String name;
        public final TypeNode type;
        public Typedef(SourceLocation loc, String name, TypeNode type) {
            super(loc);
            this.name = name;
            this.type = type;
        }
    }

    public static final class TagOnly extends Decl {
        public final TypeNode type; // StructOrUnion or EnumType
        public TagOnly(SourceLocation loc, TypeNode type) {
            super(loc);
            this.type = type;
        }
    }

    public static final class StaticAssert extends Decl {
        public final Expr condition;
        public final String message;
        public StaticAssert(SourceLocation loc, Expr condition, String message) {
            super(loc);
            this.condition = condition;
            this.message = message;
        }
    }

    public abstract static class Initializer {
        public final SourceLocation location;
        protected Initializer(SourceLocation loc) { this.location = loc; }

        public static final class ExprInit extends Initializer {
            public final Expr expr;
            public ExprInit(SourceLocation loc, Expr expr) {
                super(loc);
                this.expr = expr;
            }
        }

        public static final class Designator {
            public final String fieldName; // non-null for .field
            public final Expr indexExpr;   // non-null for [index]
            public Designator(String fieldName, Expr indexExpr) {
                this.fieldName = fieldName;
                this.indexExpr = indexExpr;
            }
        }

        public static final class ListEntry {
            public final List<Designator> designators; // empty if positional
            public final Initializer value;
            public ListEntry(List<Designator> designators, Initializer value) {
                this.designators = designators;
                this.value = value;
            }
        }

        public static final class InitList extends Initializer {
            public final List<ListEntry> entries;
            public InitList(SourceLocation loc, List<ListEntry> entries) {
                super(loc);
                this.entries = entries;
            }
        }
    }
}
