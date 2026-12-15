/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Unified 32-byte header and serialization for .z64 (ET_EXEC) executables
 * and .z64o (ET_REL) relocatable object files.
 *
 * Header layout (32 bytes, little-endian):
 *   0x00 (4B): magic        = "Z64\0"
 *   0x04 (2B): version      = 1
 *   0x06 (2B): file_type    = 1 (ET_EXEC) | 2 (ET_REL)
 *   0x08 (8B): load_address = .org physical load address (e.g. 0x0800)
 *   0x10 (8B): entry_point  = initial RIP (0 for ET_REL)
 *   0x18 (8B): image_size   = raw payload byte length
 */
public final class Z64BinaryFormat {

    public static final byte[] MAGIC = new byte[]{'Z', '6', '4', 0};
    public static final int VERSION = 1;
    public static final int HEADER_SIZE = 32;

    public static final int ET_EXEC = 1;
    public static final int ET_REL  = 2;

    public static final byte BIND_LOCAL  = 0;
    public static final byte BIND_GLOBAL = 1;
    public static final byte BIND_EXTERN = 2;

    public static final byte SEC_UNDEF  = 0;
    public static final byte SEC_DATA   = 1;
    public static final byte SEC_TEXT   = 2;
    public static final byte SEC_DRIVER = 3;

    public static final byte R_Z64_ABS64_DATA = 1;
    public static final byte R_Z64_IMM64      = 2;
    public static final byte R_Z64_DISP32     = 3;

    private Z64BinaryFormat() {
    }

    public static final class IdtPatch {
        public final int ivn;
        public final long handlerAddress;

        public IdtPatch(int ivn, long handlerAddress) {
            this.ivn = ivn;
            this.handlerAddress = handlerAddress;
        }
    }

    public static final class ExecFile {
        public final long loadAddress;
        public final long entryPoint;
        public final byte[] payload;
        public final List<IdtPatch> idtPatches;

        public ExecFile(long loadAddress, long entryPoint, byte[] payload, List<IdtPatch> idtPatches) {
            this.loadAddress = loadAddress;
            this.entryPoint = entryPoint;
            this.payload = payload;
            this.idtPatches = idtPatches != null ? idtPatches : new ArrayList<>();
        }
    }

    public static final class ObjSymbol {
        public final byte binding;
        public final byte section;
        public final int ivn;
        public final long offset; // section-relative offset
        public final String name;

        public ObjSymbol(byte binding, byte section, int ivn, long offset, String name) {
            this.binding = binding;
            this.section = section;
            this.ivn = ivn;
            this.offset = offset;
            this.name = name;
        }
    }

    public static final class ObjReloc {
        public final long patchOffset; // offset within payload
        public final byte type;
        public final int symIndex;
        public final long addend;

        public ObjReloc(long patchOffset, byte type, int symIndex, long addend) {
            this.patchOffset = patchOffset;
            this.type = type;
            this.symIndex = symIndex;
            this.addend = addend;
        }
    }

    public static final class ObjectFile {
        public final byte[] payload;
        public final long dataSize;
        public final List<ObjSymbol> symbols;
        public final List<ObjReloc> relocations;

        public ObjectFile(byte[] payload, long dataSize, List<ObjSymbol> symbols, List<ObjReloc> relocations) {
            this.payload = payload;
            this.dataSize = dataSize;
            this.symbols = symbols;
            this.relocations = relocations;
        }
    }

    // ---- Write / Read ET_EXEC (.z64) ----

    public static void writeExec(ExecFile exec, OutputStream out) throws IOException {
        writeHeader(out, ET_EXEC, exec.loadAddress, exec.entryPoint, exec.payload.length);
        out.write(exec.payload);
        writeLE16(out, exec.idtPatches.size());
        for (IdtPatch p : exec.idtPatches) {
            out.write(p.ivn & 0xFF);
            writeLE64(out, p.handlerAddress);
        }
        out.flush();
    }

    public static ExecFile readExec(InputStream in) throws IOException {
        long[] hdr = readHeader(in);
        if (hdr[0] != ET_EXEC) {
            throw new IOException("Expected ET_EXEC (1), got file_type=" + hdr[0]);
        }
        long loadAddress = hdr[1];
        long entryPoint = hdr[2];
        int imageSize = (int) hdr[3];
        byte[] payload = readExact(in, imageSize);
        int idtCount = readLE16(in);
        List<IdtPatch> patches = new ArrayList<>(idtCount);
        for (int i = 0; i < idtCount; i++) {
            int ivn = in.read();
            if (ivn < 0) throw new EOFException("Unexpected EOF in IDT patch table");
            long addr = readLE64(in);
            patches.add(new IdtPatch(ivn, addr));
        }
        return new ExecFile(loadAddress, entryPoint, payload, patches);
    }

    // ---- Write / Read ET_REL (.z64o) ----

    public static void writeObject(ObjectFile obj, OutputStream out) throws IOException {
        writeHeader(out, ET_REL, 0L, 0L, obj.payload.length);
        out.write(obj.payload);
        writeLE64(out, obj.dataSize);

        writeLE32(out, obj.symbols.size());
        for (ObjSymbol s : obj.symbols) {
            out.write(s.binding);
            out.write(s.section);
            writeLE16(out, s.ivn);
            writeLE64(out, s.offset);
            byte[] nameBytes = s.name.getBytes(StandardCharsets.UTF_8);
            writeLE16(out, nameBytes.length);
            out.write(nameBytes);
        }

        writeLE32(out, obj.relocations.size());
        for (ObjReloc r : obj.relocations) {
            writeLE64(out, r.patchOffset);
            out.write(r.type);
            writeLE32(out, r.symIndex);
            writeLE64(out, r.addend);
        }
        out.flush();
    }

    public static ObjectFile readObject(InputStream in) throws IOException {
        long[] hdr = readHeader(in);
        if (hdr[0] != ET_REL) {
            throw new IOException("Expected ET_REL (2), got file_type=" + hdr[0]);
        }
        int imageSize = (int) hdr[3];
        byte[] payload = readExact(in, imageSize);
        long dataSize = readLE64(in);

        int symCount = readLE32(in);
        List<ObjSymbol> syms = new ArrayList<>(symCount);
        for (int i = 0; i < symCount; i++) {
            byte binding = (byte) readByte(in);
            byte section = (byte) readByte(in);
            int ivn = readLE16(in);
            long offset = readLE64(in);
            int nameLen = readLE16(in);
            String name = new String(readExact(in, nameLen), StandardCharsets.UTF_8);
            syms.add(new ObjSymbol(binding, section, ivn, offset, name));
        }

        int relCount = readLE32(in);
        List<ObjReloc> rels = new ArrayList<>(relCount);
        for (int i = 0; i < relCount; i++) {
            long patchOff = readLE64(in);
            byte type = (byte) readByte(in);
            int symIdx = readLE32(in);
            long addend = readLE64(in);
            rels.add(new ObjReloc(patchOff, type, symIdx, addend));
        }

        return new ObjectFile(payload, dataSize, syms, rels);
    }

    // ---- Low-level LE helpers ----

    private static void writeHeader(OutputStream out, int fileType, long loadAddr, long entryPoint, long imageSize) throws IOException {
        out.write(MAGIC);
        writeLE16(out, VERSION);
        writeLE16(out, fileType);
        writeLE64(out, loadAddr);
        writeLE64(out, entryPoint);
        writeLE64(out, imageSize);
    }

    private static long[] readHeader(InputStream in) throws IOException {
        byte[] magic = readExact(in, 4);
        if (!Arrays.equals(magic, MAGIC)) {
            throw new IOException("Invalid Z64 magic header");
        }
        int version = readLE16(in);
        if (version != VERSION) {
            throw new IOException("Unsupported Z64 binary version: " + version);
        }
        int fileType = readLE16(in);
        long loadAddress = readLE64(in);
        long entryPoint = readLE64(in);
        long imageSize = readLE64(in);
        return new long[]{fileType, loadAddress, entryPoint, imageSize};
    }

    private static void writeLE16(OutputStream out, int v) throws IOException {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
    }

    private static void writeLE32(OutputStream out, int v) throws IOException {
        out.write(v & 0xFF);
        out.write((v >> 8) & 0xFF);
        out.write((v >> 16) & 0xFF);
        out.write((v >> 24) & 0xFF);
    }

    private static void writeLE64(OutputStream out, long v) throws IOException {
        for (int i = 0; i < 8; i++) {
            out.write((int) ((v >> (i * 8)) & 0xFF));
        }
    }

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException("Unexpected EOF");
        return b;
    }

    private static int readLE16(InputStream in) throws IOException {
        int b0 = readByte(in);
        int b1 = readByte(in);
        return b0 | (b1 << 8);
    }

    private static int readLE32(InputStream in) throws IOException {
        int b0 = readByte(in);
        int b1 = readByte(in);
        int b2 = readByte(in);
        int b3 = readByte(in);
        return b0 | (b1 << 8) | (b2 << 16) | (b3 << 24);
    }

    private static long readLE64(InputStream in) throws IOException {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            v |= ((long) readByte(in)) << (i * 8);
        }
        return v;
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r < 0) throw new EOFException("Unexpected EOF reading " + len + " bytes");
            off += r;
        }
        return buf;
    }

    public static void putLE32(byte[] buf, int off, int v) {
        buf[off]     = (byte) (v & 0xFF);
        buf[off + 1] = (byte) ((v >> 8) & 0xFF);
        buf[off + 2] = (byte) ((v >> 16) & 0xFF);
        buf[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    public static void putLE64(byte[] buf, int off, long v) {
        for (int i = 0; i < 8; i++) {
            buf[off + i] = (byte) ((v >> (i * 8)) & 0xFF);
        }
    }
}
