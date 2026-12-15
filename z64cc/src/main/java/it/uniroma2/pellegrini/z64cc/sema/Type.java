/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.sema;

import java.util.*;

/**
 * LP64 C11 type representation for the 64-bit z64 target.
 */
public final class Type {

    public enum Kind {
        VOID,
        BOOL,
        CHAR,
        SHORT,
        INT,
        LONG,
        POINTER,
        ARRAY,
        STRUCT,
        UNION,
        FUNCTION
    }

    public static final class Field {
        public final String name; // may be null for anonymous struct/union or unnamed bitfield
        public final Type type;
        public final int offset;
        public final int bitWidth;  // -1 if not a bitfield
        public final int bitOffset; // bit offset within storage unit at offset

        public Field(String name, Type type, int offset) {
            this(name, type, offset, -1, 0);
        }

        public Field(String name, Type type, int offset, int bitWidth, int bitOffset) {
            this.name = name;
            this.type = type;
            this.offset = offset;
            this.bitWidth = bitWidth;
            this.bitOffset = bitOffset;
        }

        public boolean isBitfield() {
            return bitWidth >= 0;
        }
    }

    public static final Type VOID   = new Type(Kind.VOID, 0, 1, false);
    public static final Type BOOL   = new Type(Kind.BOOL, 1, 1, false);
    public static final Type CHAR   = new Type(Kind.CHAR, 1, 1, true);
    public static final Type UCHAR  = new Type(Kind.CHAR, 1, 1, false);
    public static final Type SHORT  = new Type(Kind.SHORT, 2, 2, true);
    public static final Type USHORT = new Type(Kind.SHORT, 2, 2, false);
    public static final Type INT    = new Type(Kind.INT, 4, 4, true);
    public static final Type UINT   = new Type(Kind.INT, 4, 4, false);
    public static final Type LONG   = new Type(Kind.LONG, 8, 8, true);
    public static final Type ULONG  = new Type(Kind.LONG, 8, 8, false);

    private final Kind kind;
    private int size;
    private int alignment;
    private final boolean signed;

    // For POINTER / ARRAY / FUNCTION return type
    private final Type base;
    // For ARRAY (-1 = incomplete)
    private final int arrayLength;
    // For FUNCTION
    private final List<Type> paramTypes;
    private final boolean variadic;
    // For STRUCT / UNION
    private final String tag;
    private List<Field> fields;
    private boolean complete;

    private Type(Kind kind, int size, int alignment, boolean signed) {
        this.kind = kind;
        this.size = size;
        this.alignment = alignment;
        this.signed = signed;
        this.base = null;
        this.arrayLength = -1;
        this.paramTypes = null;
        this.variadic = false;
        this.tag = null;
        this.fields = null;
        this.complete = (kind != Kind.VOID);
    }

    private Type(Kind kind, int size, int alignment, boolean signed, Type base, int arrayLength,
                 List<Type> paramTypes, boolean variadic, String tag, List<Field> fields, boolean complete) {
        this.kind = kind;
        this.size = size;
        this.alignment = alignment;
        this.signed = signed;
        this.base = base;
        this.arrayLength = arrayLength;
        this.paramTypes = paramTypes;
        this.variadic = variadic;
        this.tag = tag;
        this.fields = fields;
        this.complete = complete;
    }

    public static Type pointerTo(Type base) {
        return new Type(Kind.POINTER, 8, 8, false, base, -1, null, false, null, null, true);
    }

    public static Type arrayOf(Type elem, int length) {
        int sz = length >= 0 ? elem.getSize() * length : 0;
        return new Type(Kind.ARRAY, sz, elem.getAlignment(), false, elem, length, null, false, null, null, length >= 0);
    }

    public static Type function(Type returnType, List<Type> params, boolean variadic) {
        return new Type(Kind.FUNCTION, 8, 8, false, returnType, -1,
                Collections.unmodifiableList(new ArrayList<>(params)), variadic, null, null, true);
    }

    public static Type incompleteStruct(String tag, boolean isUnion) {
        return new Type(isUnion ? Kind.UNION : Kind.STRUCT, 0, 1, false, null, -1, null, false, tag, new ArrayList<>(), false);
    }

    public void defineFields(List<Field> rawFields, int explicitAlign) {
        defineFields(rawFields, explicitAlign, false);
    }

    public void defineFields(List<Field> rawFields, int explicitAlign, boolean packed) {
        List<Field> laid = new ArrayList<>();
        int align = Math.max(1, explicitAlign);
        int offset = 0;
        int maxSize = 0;

        boolean inBitUnit = false;
        int unitOffset = 0;
        int unitSize = 0;
        int unitBitPos = 0;

        for (Field f : rawFields) {
            int fAlign = packed ? 1 : Math.max(1, f.type.getAlignment());
            if (!packed && fAlign > align) align = fAlign;

            if (this.kind == Kind.STRUCT) {
                if (f.isBitfield()) {
                    int w = f.bitWidth;
                    int typeBits = f.type.getSize() * 8;
                    if (w == 0) {
                        // Zero-width bitfield forces alignment to next storage unit boundary
                        inBitUnit = false;
                        offset = alignUp(offset, fAlign);
                        continue;
                    }
                    if (inBitUnit && unitSize == f.type.getSize() && unitBitPos + w <= typeBits) {
                        laid.add(new Field(f.name, f.type, unitOffset, w, unitBitPos));
                        unitBitPos += w;
                    } else {
                        unitOffset = alignUp(offset, fAlign);
                        unitSize = f.type.getSize();
                        unitBitPos = w;
                        inBitUnit = true;
                        laid.add(new Field(f.name, f.type, unitOffset, w, 0));
                        offset = unitOffset + unitSize;
                    }
                } else {
                    inBitUnit = false;
                    offset = alignUp(offset, fAlign);
                    laid.add(new Field(f.name, f.type, offset));
                    offset += f.type.getSize();
                }
            } else {
                if (f.isBitfield()) {
                    if (f.bitWidth > 0) {
                        laid.add(new Field(f.name, f.type, 0, f.bitWidth, 0));
                        if (f.type.getSize() > maxSize) maxSize = f.type.getSize();
                    }
                } else {
                    laid.add(new Field(f.name, f.type, 0));
                    if (f.type.getSize() > maxSize) maxSize = f.type.getSize();
                }
            }
        }
        this.alignment = align;
        this.size = this.kind == Kind.STRUCT ? alignUp(offset, align) : alignUp(maxSize, align);
        this.fields = laid;
        this.complete = true;
    }

    public static int alignUp(int value, int align) {
        if (align <= 1) return value;
        return (value + align - 1) & ~(align - 1);
    }

    public Field findField(String name) {
        if (fields == null) return null;
        for (Field f : fields) {
            if (name.equals(f.name)) {
                return f;
            }
            // Anonymous struct/union member lookup (C11)
            if (f.name == null && !f.isBitfield() && (f.type.kind == Kind.STRUCT || f.type.kind == Kind.UNION)) {
                Field nested = f.type.findField(name);
                if (nested != null) {
                    return new Field(nested.name, nested.type, f.offset + nested.offset, nested.bitWidth, nested.bitOffset);
                }
            }
        }
        return null;
    }

    public Kind getKind() { return kind; }
    public int getSize() { return size; }
    public int getAlignment() { return alignment; }
    public boolean isSigned() { return signed; }
    public Type getBase() { return base; }
    public int getArrayLength() { return arrayLength; }
    public List<Type> getParamTypes() { return paramTypes; }
    public boolean isVariadic() { return variadic; }
    public String getTag() { return tag; }
    public List<Field> getFields() { return fields; }
    public boolean isComplete() { return complete; }

    public boolean isVoid() { return kind == Kind.VOID; }
    public boolean isBool() { return kind == Kind.BOOL; }
    public boolean isInteger() {
        return kind == Kind.BOOL || kind == Kind.CHAR || kind == Kind.SHORT || kind == Kind.INT || kind == Kind.LONG;
    }
    public boolean isPointer() { return kind == Kind.POINTER; }
    public boolean isArray() { return kind == Kind.ARRAY; }
    public boolean isStructOrUnion() { return kind == Kind.STRUCT || kind == Kind.UNION; }
    public boolean isFunction() { return kind == Kind.FUNCTION; }
    public boolean isScalar() { return isInteger() || isPointer(); }

    public Type decay() {
        if (kind == Kind.ARRAY) return pointerTo(base);
        if (kind == Kind.FUNCTION) return pointerTo(this);
        return this;
    }

    public static Type integerPromote(Type t) {
        if (t.kind == Kind.BOOL || t.kind == Kind.CHAR || t.kind == Kind.SHORT) {
            return INT;
        }
        return t;
    }

    public static Type usualArithmeticConversion(Type a, Type b) {
        a = integerPromote(a);
        b = integerPromote(b);
        if (a.kind == b.kind && a.signed == b.signed) return a;
        if (a.size > b.size) return a;
        if (b.size > a.size) return b;
        // Same size, one unsigned -> unsigned wins
        return a.signed ? b : a;
    }

    public boolean sameType(Type other) {
        if (this == other) return true;
        if (other == null || this.kind != other.kind) return false;
        switch (kind) {
            case VOID:
            case BOOL:
                return true;
            case CHAR:
            case SHORT:
            case INT:
            case LONG:
                return this.signed == other.signed;
            case POINTER:
                return this.base.sameType(other.base);
            case ARRAY:
                return this.arrayLength == other.arrayLength && this.base.sameType(other.base);
            case STRUCT:
            case UNION:
                return this == other;
            case FUNCTION:
                if (!this.base.sameType(other.base) || this.paramTypes.size() != other.paramTypes.size()
                        || this.variadic != other.variadic) return false;
                for (int i = 0; i < this.paramTypes.size(); i++) {
                    if (!this.paramTypes.get(i).sameType(other.paramTypes.get(i))) return false;
                }
                return true;
            default:
                return false;
        }
    }

    @Override
    public String toString() {
        switch (kind) {
            case VOID: return "void";
            case BOOL: return "_Bool";
            case CHAR: return signed ? "char" : "unsigned char";
            case SHORT: return signed ? "short" : "unsigned short";
            case INT: return signed ? "int" : "unsigned int";
            case LONG: return signed ? "long" : "unsigned long";
            case POINTER: return base + " *";
            case ARRAY: return base + "[" + (arrayLength >= 0 ? arrayLength : "") + "]";
            case STRUCT: return "struct " + (tag != null ? tag : "<anon>");
            case UNION: return "union " + (tag != null ? tag : "<anon>");
            case FUNCTION: return base + "(" + paramTypes + ")";
            default: return kind.name();
        }
    }
}
