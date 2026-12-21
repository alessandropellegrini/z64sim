/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import it.uniroma2.pellegrini.z64cc.frontend.ast.Decl;
import it.uniroma2.pellegrini.z64cc.frontend.ast.Expr;
import it.uniroma2.pellegrini.z64cc.sema.ConstantEvaluator;
import it.uniroma2.pellegrini.z64cc.sema.SemanticAnalyzer;
import it.uniroma2.pellegrini.z64cc.sema.Type;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Emits .data section entries: global/static variables, aggregate & bitfield
 * byte initializers, global pointer relocations, and interned .ascii strings.
 */
final class DataEmitter {
    private final SemanticAnalyzer sema;
    private final AsmBuilder asm;
    private final LabelMangler mangler;
    private final Map<String, String> stringPool = new LinkedHashMap<>();

    DataEmitter(SemanticAnalyzer sema, AsmBuilder asm, LabelMangler mangler) {
        this.sema = sema;
        this.asm = asm;
        this.mangler = mangler;
    }

    String internString(byte[] bytes) {
        String key = AsmBuilder.formatAsciiLiteral(bytes);
        String existing = stringPool.get(key);
        if (existing != null) return existing;
        String lbl = mangler.nextStringLabel();
        stringPool.put(key, lbl);
        asm.emitData("  " + lbl + ": .ascii " + key);
        return lbl;
    }

    void emitGlobalVar(Decl.Var v) {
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
                asm.emitData("  " + label + ": .ascii " + AsmBuilder.formatAsciiLiteral(bytes));
                int pad = arrLen - (bytes.length + 1);
                if (pad > 0) {
                    asm.emitData("  .comm " + mangler.nextLocalLabel("pad") + ", " + pad);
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

        int offset = 0;
        boolean first = true;
        while (offset < totalSize) {
            if (ptrRelocs.containsKey(offset)) {
                String symExpr = ptrRelocs.get(offset);
                String lblPrefix = first ? label : mangler.nextLocalLabel("d");
                asm.emitData("  " + lblPrefix + ": .quad " + symExpr);
                first = false;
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
                String lblPrefix = first ? label : mangler.nextLocalLabel("d");
                asm.emitData("  " + lblPrefix + ": .byte " + sb);
                first = false;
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
            if (id.symbol != null && id.symbol.asmLabel != null
                    && (id.symbol.type.isArray() || id.symbol.type.isFunction())) {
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
}
