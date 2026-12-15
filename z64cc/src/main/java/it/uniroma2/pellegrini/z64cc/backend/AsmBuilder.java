/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import java.util.ArrayList;
import java.util.List;

/**
 * Structured z64 assembly builder separating .org, .data, .text, and .driver sections.
 */
public class AsmBuilder {
    private final long orgAddress;
    private final boolean verboseAsm;
    private final List<String> dataLines = new ArrayList<>();
    private final List<String> textLines = new ArrayList<>();
    private final List<DriverBlock> drivers = new ArrayList<>();

    private List<String> activeTarget = textLines;

    public static final class DriverBlock {
        public final int ivn;
        public final List<String> lines = new ArrayList<>();

        public DriverBlock(int ivn) {
            this.ivn = ivn;
        }
    }

    public AsmBuilder(long orgAddress, boolean verboseAsm) {
        this.orgAddress = orgAddress;
        this.verboseAsm = verboseAsm;
    }

    public void emitData(String line) {
        dataLines.add(line);
    }

    public void emitText(String line) {
        activeTarget.add(line);
    }

    public void emitComment(String comment) {
        if (verboseAsm) {
            activeTarget.add("    # " + comment);
        }
    }

    public void emitLabel(String label) {
        activeTarget.add(label + ":");
    }

    public void emitInsn(String insn) {
        activeTarget.add("    " + insn);
    }

    public List<String> captureInto(List<String> buffer) {
        List<String> prev = activeTarget;
        activeTarget = buffer;
        return prev;
    }

    public void restoreTarget(List<String> prev) {
        activeTarget = prev;
    }

    public void addDriver(int ivn, List<String> lines) {
        DriverBlock db = new DriverBlock(ivn);
        db.lines.addAll(lines);
        drivers.add(db);
    }

    public List<String> getTextLines() {
        return textLines;
    }

    public List<DriverBlock> getDrivers() {
        return drivers;
    }

    /**
     * Formats bytes as a valid z64 .ascii string literal (using Phase 0 escape support).
     */
    public static String formatAsciiLiteral(byte[] bytes) {
        StringBuilder sb = new StringBuilder("\"");
        for (byte b : bytes) {
            int c = b & 0xFF;
            switch (c) {
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\\': sb.append("\\\\"); break;
                case '\"': sb.append("\\\""); break;
                case '\'': sb.append("\\'"); break;
                default:
                    if (c >= 0x20 && c < 0x7F) {
                        sb.append((char) c);
                    } else {
                        sb.append(String.format("\\x%02x", c));
                    }
                    break;
            }
        }
        sb.append('"');
        return sb.toString();
    }

    public String build() {
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(".org 0x%x\n", orgAddress));
        if (!dataLines.isEmpty()) {
            sb.append(".data\n");
            for (String l : dataLines) {
                sb.append(l).append('\n');
            }
        }
        sb.append(".text\n");
        for (String l : textLines) {
            sb.append(l).append('\n');
        }
        for (DriverBlock db : drivers) {
            sb.append(".driver ").append(db.ivn).append('\n');
            for (String l : db.lines) {
                sb.append(l).append('\n');
            }
        }
        return sb.toString();
    }
}
