/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.frontend.ast;

import it.uniroma2.pellegrini.z64cc.frontend.SourceLocation;

import java.util.List;

/**
 * AST nodes for C11 statements.
 */
public abstract class Stmt {
    public final SourceLocation location;

    protected Stmt(SourceLocation location) {
        this.location = location;
    }

    public static final class Block extends Stmt {
        public final List<Stmt> items;
        public Block(SourceLocation loc, List<Stmt> items) {
            super(loc);
            this.items = items;
        }
    }

    public static final class DeclStmt extends Stmt {
        public final List<Decl> decls;
        public DeclStmt(SourceLocation loc, List<Decl> decls) {
            super(loc);
            this.decls = decls;
        }
    }

    public static final class ExprStmt extends Stmt {
        public final Expr expr; // nullable for empty statement ;
        public ExprStmt(SourceLocation loc, Expr expr) {
            super(loc);
            this.expr = expr;
        }
    }

    public static final class If extends Stmt {
        public final Expr cond;
        public final Stmt thenBranch;
        public final Stmt elseBranch; // nullable
        public If(SourceLocation loc, Expr cond, Stmt thenBranch, Stmt elseBranch) {
            super(loc);
            this.cond = cond;
            this.thenBranch = thenBranch;
            this.elseBranch = elseBranch;
        }
    }

    public static final class While extends Stmt {
        public final Expr cond;
        public final Stmt body;
        public While(SourceLocation loc, Expr cond, Stmt body) {
            super(loc);
            this.cond = cond;
            this.body = body;
        }
    }

    public static final class DoWhile extends Stmt {
        public final Stmt body;
        public final Expr cond;
        public DoWhile(SourceLocation loc, Stmt body, Expr cond) {
            super(loc);
            this.body = body;
            this.cond = cond;
        }
    }

    public static final class For extends Stmt {
        public final Stmt initStmt; // DeclStmt or ExprStmt or null
        public final Expr cond; // nullable
        public final Expr post; // nullable
        public final Stmt body;
        public For(SourceLocation loc, Stmt initStmt, Expr cond, Expr post, Stmt body) {
            super(loc);
            this.initStmt = initStmt;
            this.cond = cond;
            this.post = post;
            this.body = body;
        }
    }

    public static final class Switch extends Stmt {
        public final Expr expr;
        public final Stmt body;
        public List<Case> cases; // populated by SemanticAnalyzer
        public Default defaultCase;
        public Switch(SourceLocation loc, Expr expr, Stmt body) {
            super(loc);
            this.expr = expr;
            this.body = body;
        }
    }

    public static final class Case extends Stmt {
        public final Expr expr;
        public final Stmt stmt;
        public long resolvedValue;
        public String label;
        public Case(SourceLocation loc, Expr expr, Stmt stmt) {
            super(loc);
            this.expr = expr;
            this.stmt = stmt;
        }
    }

    public static final class Default extends Stmt {
        public final Stmt stmt;
        public String label;
        public Default(SourceLocation loc, Stmt stmt) {
            super(loc);
            this.stmt = stmt;
        }
    }

    public static final class Break extends Stmt {
        public Break(SourceLocation loc) { super(loc); }
    }

    public static final class Continue extends Stmt {
        public Continue(SourceLocation loc) { super(loc); }
    }

    public static final class Return extends Stmt {
        public final Expr expr; // nullable
        public Return(SourceLocation loc, Expr expr) {
            super(loc);
            this.expr = expr;
        }
    }

    public static final class Goto extends Stmt {
        public final String label;
        public Goto(SourceLocation loc, String label) {
            super(loc);
            this.label = label;
        }
    }

    public static final class Label extends Stmt {
        public final String name;
        public final Stmt stmt;
        public Label(SourceLocation loc, String name, Stmt stmt) {
            super(loc);
            this.name = name;
            this.stmt = stmt;
        }
    }

    public static final class AsmOperand {
        public final String constraint;
        public final Expr expr;
        public AsmOperand(String constraint, Expr expr) {
            this.constraint = constraint;
            this.expr = expr;
        }
    }

    public static final class InlineAsm extends Stmt {
        public final String template;
        public final boolean isVolatile;
        public final boolean isExtended;
        public final List<AsmOperand> outputs;
        public final List<AsmOperand> inputs;
        public final List<String> clobbers;

        public InlineAsm(SourceLocation loc, String template, boolean isVolatile, boolean isExtended,
                         List<AsmOperand> outputs, List<AsmOperand> inputs, List<String> clobbers) {
            super(loc);
            this.template = template;
            this.isVolatile = isVolatile;
            this.isExtended = isExtended;
            this.outputs = outputs;
            this.inputs = inputs;
            this.clobbers = clobbers;
        }
    }
}
