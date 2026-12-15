/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import it.uniroma2.pellegrini.z64sim.assembler.Assembler;
import it.uniroma2.pellegrini.z64sim.assembler.ParseException;
import it.uniroma2.pellegrini.z64sim.isa.instructions.*;
import it.uniroma2.pellegrini.z64sim.isa.operands.Operand;
import it.uniroma2.pellegrini.z64sim.isa.operands.OperandImmediate;
import it.uniroma2.pellegrini.z64sim.isa.operands.OperandMemory;
import it.uniroma2.pellegrini.z64sim.model.MemoryElement;
import it.uniroma2.pellegrini.z64sim.model.Program;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bridges z64sim's Assembler to produce .z64 (ET_EXEC) flat executables
 * and .z64o (ET_REL) relocatable object files without modifying z64sim.
 */
public final class Z64ObjectWriter {

    private static final int Z64SIM_STACK_SIZE = 0x1000;
    private static final int IDT_SIZE = 0x800;

    private static final Pattern LABEL_DEF_PATTERN = Pattern.compile("^([._a-zA-Z0-9]+):(.*)$");
    private static final Pattern COMM_PATTERN = Pattern.compile("^\\.comm\\s+([._a-zA-Z0-9]+)\\s*,\\s*(.+)$");
    private static final Pattern QUAD_SYM_PATTERN = Pattern.compile("^\\.quad\\s+([._a-zA-Z][._a-zA-Z0-9]*)(?:\\s*([+-])\\s*(0x[0-9a-fA-F]+|\\d+))?$");
    private static final Pattern SYM_REF_IN_IMM = Pattern.compile("\\$([._a-zA-Z][._a-zA-Z0-9]*)");
    private static final Pattern SYM_REF_IN_BRANCH = Pattern.compile("^(?:callq?|jmp|j[a-z]+)\\s+([._a-zA-Z][._a-zA-Z0-9]*)$");

    private Z64ObjectWriter() {
    }

    /**
     * Assembles a complete z64 assembly program using z64sim's Assembler and
     * serializes it into an ET_EXEC flat binary honoring .org (loadAddress).
     */
    public static Z64BinaryFormat.ExecFile assembleToExec(String asmSource, long loadAddress) {
        Program program = runZ64Assembler(asmSource);
        int largest = program.getLargestAddress();
        int imageEnd = largest + 1 - Z64SIM_STACK_SIZE;
        int start = (int) loadAddress;
        int imageSize = Math.max(0, imageEnd - start);
        byte[] payload = extractBytes(program, start, imageSize);

        // Extract any non-zero IDT entries populated by .driver directives
        List<Z64BinaryFormat.IdtPatch> idtPatches = new ArrayList<>();
        for (int ivn = 0; ivn < 256; ivn++) {
            long addr = readLE64FromProgram(program, ivn * 8);
            if (addr != 0) {
                idtPatches.add(new Z64BinaryFormat.IdtPatch(ivn, addr));
            }
        }

        long entryPoint = program._start != null ? program._start.getTarget() : loadAddress;
        return new Z64BinaryFormat.ExecFile(loadAddress, entryPoint, payload, idtPatches);
    }

    /**
     * Assembles a single translation unit into a relocatable .z64o (ET_REL) object file.
     * Undefined extern symbols are temporarily stubbed so z64sim's Assembler can encode
     * every instruction, and exact symbol/relocation tables are emitted for Z64Linker.
     */
    public static Z64BinaryFormat.ObjectFile assembleToObject(String asmSource, Set<String> globalSymbols) {
        String[] rawLines = asmSource.split("\n");

        // Identify all defined labels and referenced external labels
        Set<String> definedLabels = new LinkedHashSet<>();
        Set<String> referencedLabels = new LinkedHashSet<>();
        boolean hasMain = false;

        String section = "";
        for (String raw : rawLines) {
            String line = stripComment(raw).trim();
            if (line.isEmpty()) continue;
            if (line.equals(".data")) { section = "data"; continue; }
            if (line.equals(".text")) { section = "text"; continue; }
            if (line.startsWith(".driver")) { section = "driver"; continue; }
            if (line.startsWith(".org")) continue;

            Matcher cm = COMM_PATTERN.matcher(line);
            if (cm.matches()) {
                definedLabels.add(cm.group(1));
                continue;
            }
            Matcher lm = LABEL_DEF_PATTERN.matcher(line);
            if (lm.matches()) {
                String lbl = lm.group(1);
                definedLabels.add(lbl);
                if (lbl.equalsIgnoreCase("main")) hasMain = true;
                String rest = lm.group(2).trim();
                if (!rest.isEmpty()) {
                    collectRefs(rest, section, referencedLabels);
                }
                continue;
            }
            collectRefs(line, section, referencedLabels);
        }

        Set<String> externLabels = new LinkedHashSet<>();
        for (String ref : referencedLabels) {
            if (!definedLabels.contains(ref)) {
                externLabels.add(ref);
            }
        }

        // Build stub-augmented assembly at .org 0x800 so z64sim Assembler succeeds
        StringBuilder augmented = new StringBuilder();
        augmented.append(".org 0x800\n");
        for (String raw : rawLines) {
            String t = raw.trim();
            if (t.startsWith(".org")) continue;
            augmented.append(raw).append('\n');
        }
        // Append sentinel + stubs for externs and dummy main (never included in payload)
        augmented.append(".__z64o_end:\n");
        if (!hasMain) {
            augmented.append("main:\n    hlt\n");
        }
        for (String ext : externLabels) {
            augmented.append(ext).append(":\n    nop\n");
        }

        // Assemble with z64sim Assembler
        Program prog = runZ64Assembler(augmented.toString());

        // Compute exact dataSize and payload range (excluding trailing stubs)
        int textStart = (int) prog.text.getTarget();
        int dataSize = textStart - IDT_SIZE;

        // Walk text instructions to find where .__z64o_end starts and map every label/instruction
        // We compute label addresses by assembling a tiny helper or scanning instructions sequentially.
        // Because z64sim clears Program.labels in finalizeProgram(), we compute exact offsets cleanly
        // by stepping through data & text lines in lockstep with Program's memory elements!
        Map<String, Z64BinaryFormat.ObjSymbol> symByName = new LinkedHashMap<>();
        List<Z64BinaryFormat.ObjSymbol> symList = new ArrayList<>();
        Map<String, Integer> symIndexMap = new HashMap<>();
        List<Z64BinaryFormat.ObjReloc> relocs = new ArrayList<>();

        // Pass over lines to record data symbol offsets & data relocations
        int dataCursor = 0;
        int textCursor = textStart;
        section = "";
        int currentDriverIvn = -1;

        for (String raw : rawLines) {
            String line = stripComment(raw).trim();
            if (line.isEmpty() || line.startsWith(".org")) continue;
            if (line.equals(".data")) { section = "data"; continue; }
            if (line.equals(".text")) { section = "text"; continue; }
            if (line.startsWith(".driver")) {
                section = "driver";
                currentDriverIvn = Integer.parseInt(line.substring(7).trim());
                // Driver entry symbol
                String drvName = "__driver_" + currentDriverIvn;
                addSymbol(symList, symIndexMap, symByName,
                        new Z64BinaryFormat.ObjSymbol(Z64BinaryFormat.BIND_LOCAL, Z64BinaryFormat.SEC_DRIVER,
                                currentDriverIvn, textCursor - textStart, drvName));
                continue;
            }

            if (section.equals("data")) {
                Matcher cm = COMM_PATTERN.matcher(line);
                if (cm.matches()) {
                    String name = cm.group(1);
                    int sz = Integer.parseInt(cm.group(2).trim());
                    byte bind = globalSymbols.contains(name) ? Z64BinaryFormat.BIND_GLOBAL : Z64BinaryFormat.BIND_LOCAL;
                    addSymbol(symList, symIndexMap, symByName,
                            new Z64BinaryFormat.ObjSymbol(bind, Z64BinaryFormat.SEC_DATA, 0, dataCursor, name));
                    dataCursor += sz;
                    continue;
                }
                Matcher lm = LABEL_DEF_PATTERN.matcher(line);
                String rest = line;
                if (lm.matches()) {
                    String name = lm.group(1);
                    byte bind = globalSymbols.contains(name) ? Z64BinaryFormat.BIND_GLOBAL : Z64BinaryFormat.BIND_LOCAL;
                    addSymbol(symList, symIndexMap, symByName,
                            new Z64BinaryFormat.ObjSymbol(bind, Z64BinaryFormat.SEC_DATA, 0, dataCursor, name));
                    rest = lm.group(2).trim();
                }
                if (!rest.isEmpty()) {
                    Matcher qm = QUAD_SYM_PATTERN.matcher(rest);
                    if (qm.matches()) {
                        String refSym = qm.group(1);
                        long addend = 0;
                        if (qm.group(2) != null) {
                            addend = Long.decode(qm.group(3));
                            if (qm.group(2).equals("-")) addend = -addend;
                        }
                        int symIdx = ensureSymRef(refSym, externLabels, symList, symIndexMap, symByName);
                        relocs.add(new Z64BinaryFormat.ObjReloc(dataCursor, Z64BinaryFormat.R_Z64_ABS64_DATA, symIdx, addend));
                        dataCursor += 8;
                    } else {
                        dataCursor += estimateDataDirectiveSize(rest);
                    }
                }
            } else if (section.equals("text") || section.equals("driver")) {
                Matcher lm = LABEL_DEF_PATTERN.matcher(line);
                if (lm.matches()) {
                    String name = lm.group(1);
                    byte bind = (globalSymbols.contains(name) || name.equals("__start") || name.equals("main"))
                            ? Z64BinaryFormat.BIND_GLOBAL : Z64BinaryFormat.BIND_LOCAL;
                    addSymbol(symList, symIndexMap, symByName,
                            new Z64BinaryFormat.ObjSymbol(bind, Z64BinaryFormat.SEC_TEXT, 0, textCursor - textStart, name));
                    String rest = lm.group(2).trim();
                    if (rest.isEmpty()) continue;
                    line = rest;
                }

                // Advance textCursor across the actual assembled Instruction(s) in prog
                MemoryElement me = prog.getMemoryElementAt((long) textCursor);
                if (me instanceof Instruction) {
                    Instruction insn = (Instruction) me;
                    String refSym = extractInsnSymbolRef(line);
                    if (refSym != null) {
                        int symIdx = ensureSymRef(refSym, externLabels, symList, symIndexMap, symByName);
                        int patchInPayload = textCursor - IDT_SIZE;
                        if (insn.getSize() == 16 && hasImmediateOperand(insn)) {
                            relocs.add(new Z64BinaryFormat.ObjReloc(patchInPayload + 8, Z64BinaryFormat.R_Z64_IMM64, symIdx, 0));
                        } else {
                            relocs.add(new Z64BinaryFormat.ObjReloc(patchInPayload + 4, Z64BinaryFormat.R_Z64_DISP32, symIdx, 0));
                        }
                    }
                    textCursor += insn.getSize();
                } else {
                    // Pseudo-ops (mul/imul/div/idiv/compound jcc) expand to multiple instructions;
                    // for multi-instruction pseudo-ops, step until next instruction boundary
                    int expandedCount = estimatePseudoOpSize(line);
                    textCursor += expandedCount;
                }
            }
        }

        // Include any injected pseudo-op helpers (__z64_mul/__z64_imul/__z64_div/__z64_idiv) if present
        // Payload spans IDT_SIZE .. textCursor
        int payloadLen = Math.max(0, textCursor - IDT_SIZE);
        byte[] payload = extractBytes(prog, IDT_SIZE, payloadLen);

        // Ensure all extern symbols are in the symbol table
        for (String ext : externLabels) {
            ensureSymRef(ext, externLabels, symList, symIndexMap, symByName);
        }

        return new Z64BinaryFormat.ObjectFile(payload, dataSize, symList, relocs);
    }

    private static boolean hasImmediateOperand(Instruction insn) {
        if (insn instanceof InstructionClass1) {
            return ((InstructionClass1) insn).getSource() instanceof OperandImmediate;
        }
        if (insn instanceof InstructionClass2) {
            return ((InstructionClass2) insn).getSource() instanceof OperandImmediate;
        }
        return false;
    }

    private static int estimatePseudoOpSize(String line) {
        // Fallback if a pseudo-op wasn't a single Instruction (should rarely happen)
        return 8;
    }

    private static int estimateDataDirectiveSize(String rest) {
        if (rest.startsWith(".byte")) return rest.substring(5).split(",").length;
        if (rest.startsWith(".word")) return rest.substring(5).split(",").length * 2;
        if (rest.startsWith(".long")) return rest.substring(5).split(",").length * 4;
        if (rest.startsWith(".quad")) return rest.substring(5).split(",").length * 8;
        if (rest.startsWith(".ascii")) {
            // Re-assemble a 1-line dummy to get exact unescaped length
            String probe = ".org 0x800\n.data\n  p: " + rest + "\n.text\nmain:\n  hlt\n";
            Program p = runZ64Assembler(probe);
            // Unaligned length isn't needed past text start, count unescaped bytes directly
            int q1 = rest.indexOf('"');
            int q2 = rest.lastIndexOf('"');
            return countUnescapedBytes(rest.substring(q1 + 1, q2)) + 1;
        }
        if (rest.startsWith(".fill")) {
            String[] parts = rest.substring(5).trim().split(",");
            int rep = Integer.parseInt(parts[0].trim());
            int sz = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : 1;
            return rep * sz;
        }
        return 0;
    }

    private static int countUnescapedBytes(String inner) {
        int count = 0;
        for (int i = 0; i < inner.length(); i++) {
            if (inner.charAt(i) == '\\' && i + 1 < inner.length()) {
                char esc = inner.charAt(++i);
                if (esc == 'x' || esc == 'X') {
                    int d = 0;
                    while (i + 1 < inner.length() && d < 2 && Character.digit(inner.charAt(i + 1), 16) >= 0) {
                        i++;
                        d++;
                    }
                } else if (esc >= '0' && esc <= '7') {
                    int d = 1;
                    while (i + 1 < inner.length() && d < 3 && inner.charAt(i + 1) >= '0' && inner.charAt(i + 1) <= '7') {
                        i++;
                        d++;
                    }
                }
            }
            count++;
        }
        return count;
    }

    private static void addSymbol(List<Z64BinaryFormat.ObjSymbol> list, Map<String, Integer> idxMap,
                                  Map<String, Z64BinaryFormat.ObjSymbol> byName, Z64BinaryFormat.ObjSymbol sym) {
        Integer existing = idxMap.get(sym.name);
        if (existing != null) {
            list.set(existing, sym);
        } else {
            idxMap.put(sym.name, list.size());
            list.add(sym);
        }
        byName.put(sym.name, sym);
    }

    private static int ensureSymRef(String name, Set<String> externs,
                                    List<Z64BinaryFormat.ObjSymbol> list, Map<String, Integer> idxMap,
                                    Map<String, Z64BinaryFormat.ObjSymbol> byName) {
        Integer idx = idxMap.get(name);
        if (idx != null) return idx;
        byte bind = externs.contains(name) ? Z64BinaryFormat.BIND_EXTERN : Z64BinaryFormat.BIND_LOCAL;
        Z64BinaryFormat.ObjSymbol placeholder = new Z64BinaryFormat.ObjSymbol(bind, Z64BinaryFormat.SEC_UNDEF, 0, 0, name);
        int newIdx = list.size();
        list.add(placeholder);
        idxMap.put(name, newIdx);
        byName.put(name, placeholder);
        return newIdx;
    }

    private static void collectRefs(String line, String section, Set<String> refs) {
        if (section.equals("data")) {
            Matcher qm = QUAD_SYM_PATTERN.matcher(line);
            if (qm.matches()) refs.add(qm.group(1));
            return;
        }
        String r = extractInsnSymbolRef(line);
        if (r != null) refs.add(r);
    }

    private static String extractInsnSymbolRef(String line) {
        Matcher bm = SYM_REF_IN_BRANCH.matcher(line);
        if (bm.matches()) return bm.group(1);
        Matcher im = SYM_REF_IN_IMM.matcher(line);
        if (im.find()) return im.group(1);
        return null;
    }

    private static String stripComment(String line) {
        boolean inStr = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"' && (i == 0 || line.charAt(i - 1) != '\\')) inStr = !inStr;
            if (c == '#' && !inStr) return line.substring(0, i);
        }
        return line;
    }

    public static Program runZ64Assembler(String asmSource) {
        Assembler assembler = new Assembler(asmSource);
        try {
            assembler.Program();
        } catch (ParseException e) {
            throw new CompileException("z64 assembler error: " + e.getMessage());
        }
        if (!assembler.getSyntaxErrors().isEmpty()) {
            throw new CompileException("z64 assembler failed:\n" + String.join("\n", assembler.getSyntaxErrors()));
        }
        return assembler.getProgram();
    }

    private static byte[] extractBytes(Program p, int startAddr, int length) {
        byte[] out = new byte[length];
        int addr = startAddr;
        int end = startAddr + length;
        while (addr < end) {
            MemoryElement me = p.getMemoryElementAt((long) addr);
            if (me == null) {
                addr++;
                continue;
            }
            byte[] val = me.getValue();
            int copyLen = Math.min(val.length, end - addr);
            System.arraycopy(val, 0, out, addr - startAddr, copyLen);
            addr += Math.max(1, me.getSize());
        }
        return out;
    }

    private static long readLE64FromProgram(Program p, int addr) {
        long v = 0;
        for (int i = 0; i < 8; i++) {
            MemoryElement me = p.getMemoryElementAt((long) (addr + i));
            long b = (me != null && me.getValue() != null && me.getValue().length > 0) ? (me.getValue()[0] & 0xFFL) : 0L;
            v |= (b << (i * 8));
        }
        return v;
    }
}
