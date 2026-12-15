/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.frontend.ast;

import it.uniroma2.pellegrini.z64cc.frontend.SourceLocation;
import it.uniroma2.pellegrini.z64cc.sema.Type;

import java.util.List;

/**
 * AST nodes for C11 type specifiers and declarators.
 */
public abstract class TypeNode {
    public final SourceLocation location;
    public Type resolvedType;

    protected TypeNode(SourceLocation location) {
        this.location = location;
    }

    public static final class Primitive extends TypeNode {
        public final Type type;
        public Primitive(SourceLocation loc, Type type) {
            super(loc);
            this.type = type;
            this.resolvedType = type;
        }
    }

    public static final class TypedefRef extends TypeNode {
        public final String name;
        public TypedefRef(SourceLocation loc, String name) {
            super(loc);
            this.name = name;
        }
    }

    public static final class Pointer extends TypeNode {
        public final TypeNode base;
        public Pointer(SourceLocation loc, TypeNode base) {
            super(loc);
            this.base = base;
        }
    }

    public static final class Array extends TypeNode {
        public final TypeNode element;
        public final Expr lengthExpr; // nullable for []
        public Array(SourceLocation loc, TypeNode element, Expr lengthExpr) {
            super(loc);
            this.element = element;
            this.lengthExpr = lengthExpr;
        }
    }

    public static final class Function extends TypeNode {
        public final TypeNode returnType;
        public final List<Decl.Param> params;
        public final boolean variadic;
        public Function(SourceLocation loc, TypeNode returnType, List<Decl.Param> params, boolean variadic) {
            super(loc);
            this.returnType = returnType;
            this.params = params;
            this.variadic = variadic;
        }
    }

    public static final class StructField {
        public final SourceLocation location;
        public final String name; // null for anonymous struct/union or unnamed bitfield
        public final TypeNode type;
        public final int explicitAlign; // 0 if none
        public final Expr bitWidthExpr; // null if not a bitfield
        public StructField(SourceLocation loc, String name, TypeNode type, int explicitAlign) {
            this(loc, name, type, explicitAlign, null);
        }
        public StructField(SourceLocation loc, String name, TypeNode type, int explicitAlign, Expr bitWidthExpr) {
            this.location = loc;
            this.name = name;
            this.type = type;
            this.explicitAlign = explicitAlign;
            this.bitWidthExpr = bitWidthExpr;
        }
    }

    public static final class StructOrUnion extends TypeNode {
        public final boolean isUnion;
        public final String tag; // nullable
        public final List<StructField> fields; // null if forward ref / tag ref only
        public final boolean packed;
        public StructOrUnion(SourceLocation loc, boolean isUnion, String tag, List<StructField> fields) {
            this(loc, isUnion, tag, fields, false);
        }
        public StructOrUnion(SourceLocation loc, boolean isUnion, String tag, List<StructField> fields, boolean packed) {
            super(loc);
            this.isUnion = isUnion;
            this.tag = tag;
            this.fields = fields;
            this.packed = packed;
        }
    }

    public static final class Enumerator {
        public final SourceLocation location;
        public final String name;
        public final Expr valueExpr; // nullable
        public Enumerator(SourceLocation loc, String name, Expr valueExpr) {
            this.location = loc;
            this.name = name;
            this.valueExpr = valueExpr;
        }
    }

    public static final class EnumType extends TypeNode {
        public final String tag; // nullable
        public final List<Enumerator> enumerators; // null if tag ref only
        public EnumType(SourceLocation loc, String tag, List<Enumerator> enumerators) {
            super(loc);
            this.tag = tag;
            this.enumerators = enumerators;
        }
    }
}
