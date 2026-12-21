/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Minimal static library archive format (.z64a) storing a collection of
 * named .z64o (ET_REL) object files for selective linking by Z64Linker.
 *
 * Layout (little-endian):
 *   0x00 (4B): magic   = "Z64A"
 *   0x04 (2B): version = 1
 *   0x06 (2B): flags   = 0
 *   0x08 (4B): member_count
 *   Repeated member_count times:
 *     uint16 name_len + utf8 name
 *     uint32 obj_len  + raw .z64o bytes
 */
public final class Z64Archive {

    public static final byte[] MAGIC = new byte[]{'Z', '6', '4', 'A'};
    public static final int VERSION = 1;

    public static final class Member {
        public final String name;
        public final Z64BinaryFormat.ObjectFile object;

        public Member(String name, Z64BinaryFormat.ObjectFile object) {
            this.name = name;
            this.object = object;
        }
    }

    private final List<Member> members;

    public Z64Archive(List<Member> members) {
        this.members = new ArrayList<>(members);
    }

    public List<Member> getMembers() {
        return Collections.unmodifiableList(members);
    }

    public static void write(Z64Archive archive, OutputStream out) throws IOException {
        out.write(MAGIC);
        writeLE16(out, VERSION);
        writeLE16(out, 0);
        writeLE32(out, archive.members.size());
        for (Member m : archive.members) {
            byte[] nameBytes = m.name.getBytes(StandardCharsets.UTF_8);
            ByteArrayOutputStream objBuf = new ByteArrayOutputStream();
            Z64BinaryFormat.writeObject(m.object, objBuf);
            byte[] objBytes = objBuf.toByteArray();

            writeLE16(out, nameBytes.length);
            out.write(nameBytes);
            writeLE32(out, objBytes.length);
            out.write(objBytes);
        }
        out.flush();
    }

    public static Z64Archive read(InputStream in) throws IOException {
        byte[] magic = readExact(in, 4);
        if (!Arrays.equals(magic, MAGIC)) {
            throw new IOException("Invalid Z64A archive magic");
        }
        int ver = readLE16(in);
        if (ver != VERSION) {
            throw new IOException("Unsupported Z64A archive version: " + ver);
        }
        readLE16(in); // flags
        int count = readLE32(in);
        List<Member> members = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int nameLen = readLE16(in);
            String name = new String(readExact(in, nameLen), StandardCharsets.UTF_8);
            int objLen = readLE32(in);
            byte[] objBytes = readExact(in, objLen);
            Z64BinaryFormat.ObjectFile obj = Z64BinaryFormat.readObject(new ByteArrayInputStream(objBytes));
            members.add(new Member(name, obj));
        }
        return new Z64Archive(members);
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

    private static int readByte(InputStream in) throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException("Unexpected EOF in .z64a archive");
        return b;
    }

    private static int readLE16(InputStream in) throws IOException {
        return readByte(in) | (readByte(in) << 8);
    }

    private static int readLE32(InputStream in) throws IOException {
        return readByte(in) | (readByte(in) << 8) | (readByte(in) << 16) | (readByte(in) << 24);
    }

    private static byte[] readExact(InputStream in, int len) throws IOException {
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int r = in.read(buf, off, len - off);
            if (r < 0) throw new EOFException("Unexpected EOF in .z64a archive");
            off += r;
        }
        return buf;
    }
}
