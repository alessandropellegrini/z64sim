/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import it.uniroma2.pellegrini.z64cc.frontend.CompileException;
import it.uniroma2.pellegrini.z64cc.sema.Type;

import java.io.ByteArrayOutputStream;
import java.util.*;

/**
 * Links one or more .z64o (ET_REL) relocatable objects into a flat .z64 (ET_EXEC)
 * real-mode executable honoring loadAddress (.org).
 */
public final class Z64Linker {

    private Z64Linker() {
    }

    public static Z64BinaryFormat.ExecFile link(List<Z64BinaryFormat.ObjectFile> objects, long loadAddress) {
        return link(objects, Collections.emptyList(), loadAddress);
    }

    /**
     * Links explicit object files together with static archives (.z64a), pulling in
     * only archive members that satisfy unresolved EXTERN symbol references (fixed-point).
     */
    public static Z64BinaryFormat.ExecFile link(List<Z64BinaryFormat.ObjectFile> objects,
                                                List<Z64Archive> archives,
                                                long loadAddress) {
        if (objects == null || objects.isEmpty()) {
            throw new CompileException("linker: no input object files");
        }
        List<Z64BinaryFormat.ObjectFile> resolved = resolveArchiveMembers(objects, archives);
        return linkResolved(resolved, loadAddress);
    }

    /**
     * Returns the list of object files after selectively extracting needed archive members.
     */
    public static List<Z64BinaryFormat.ObjectFile> resolveArchiveMembers(
            List<Z64BinaryFormat.ObjectFile> objects,
            List<Z64Archive> archives) {
        List<Z64BinaryFormat.ObjectFile> selected = new ArrayList<>(objects);
        if (archives == null || archives.isEmpty()) {
            return selected;
        }

        Set<String> definedGlobals = new HashSet<>();
        Set<String> unresolved = new LinkedHashSet<>();
        for (Z64BinaryFormat.ObjectFile obj : selected) {
            collectSymbols(obj, definedGlobals, unresolved);
        }
        unresolved.removeAll(definedGlobals);

        Set<Z64Archive.Member> pulled = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean progress = true;
        while (progress && !unresolved.isEmpty()) {
            progress = false;
            for (Z64Archive ar : archives) {
                for (Z64Archive.Member m : ar.getMembers()) {
                    if (pulled.contains(m)) continue;
                    if (providesAny(m.object, unresolved)) {
                        pulled.add(m);
                        selected.add(m.object);
                        collectSymbols(m.object, definedGlobals, unresolved);
                        unresolved.removeAll(definedGlobals);
                        progress = true;
                    }
                }
            }
        }
        return selected;
    }

    private static void collectSymbols(Z64BinaryFormat.ObjectFile obj,
                                       Set<String> definedGlobals,
                                       Set<String> unresolved) {
        for (Z64BinaryFormat.ObjSymbol s : obj.symbols) {
            if (s.section == Z64BinaryFormat.SEC_UNDEF && s.binding == Z64BinaryFormat.BIND_EXTERN) {
                unresolved.add(s.name);
            } else if (s.section != Z64BinaryFormat.SEC_UNDEF && s.binding == Z64BinaryFormat.BIND_GLOBAL) {
                definedGlobals.add(s.name);
            }
        }
    }

    private static boolean providesAny(Z64BinaryFormat.ObjectFile obj, Set<String> needed) {
        for (Z64BinaryFormat.ObjSymbol s : obj.symbols) {
            if (s.section != Z64BinaryFormat.SEC_UNDEF
                    && s.binding == Z64BinaryFormat.BIND_GLOBAL
                    && needed.contains(s.name)) {
                return true;
            }
        }
        return false;
    }

    private static Z64BinaryFormat.ExecFile linkResolved(List<Z64BinaryFormat.ObjectFile> objects, long loadAddress) {

        // Step 1: Layout all .data sections first, starting at loadAddress
        long[] dataBases = new long[objects.size()];
        ByteArrayOutputStream dataBuf = new ByteArrayOutputStream();
        long curAddr = loadAddress;
        for (int i = 0; i < objects.size(); i++) {
            Z64BinaryFormat.ObjectFile obj = objects.get(i);
            dataBases[i] = curAddr;
            int dLen = (int) obj.dataSize;
            if (dLen > 0) {
                dataBuf.write(obj.payload, 0, dLen);
                curAddr += dLen;
            }
        }
        // Align .text start to 8 bytes (matching z64sim Program.finalizeData())
        long alignedTextStart = Type.alignUp((int) curAddr, 8);
        while (curAddr < alignedTextStart) {
            dataBuf.write(0);
            curAddr++;
        }

        // Step 2: Layout all .text / .driver sections sequentially after .data
        long[] textBases = new long[objects.size()];
        ByteArrayOutputStream textBuf = new ByteArrayOutputStream();
        for (int i = 0; i < objects.size(); i++) {
            Z64BinaryFormat.ObjectFile obj = objects.get(i);
            textBases[i] = curAddr;
            int dLen = (int) obj.dataSize;
            int tLen = obj.payload.length - dLen;
            if (tLen > 0) {
                textBuf.write(obj.payload, dLen, tLen);
                curAddr += tLen;
            }
        }

        // Combine into final flat payload buffer
        byte[] dataBytes = dataBuf.toByteArray();
        byte[] textBytes = textBuf.toByteArray();
        byte[] payload = new byte[dataBytes.length + textBytes.length];
        System.arraycopy(dataBytes, 0, payload, 0, dataBytes.length);
        System.arraycopy(textBytes, 0, payload, dataBytes.length, textBytes.length);

        // Step 3: Build global symbol table and collect IDT patches
        Map<String, Long> globalSyms = new LinkedHashMap<>();
        List<Z64BinaryFormat.IdtPatch> idtPatches = new ArrayList<>();

        for (int i = 0; i < objects.size(); i++) {
            Z64BinaryFormat.ObjectFile obj = objects.get(i);
            for (Z64BinaryFormat.ObjSymbol s : obj.symbols) {
                if (s.section == Z64BinaryFormat.SEC_UNDEF) continue;
                long resolved = resolveSymbolAddress(s, dataBases[i], textBases[i]);
                if (s.section == Z64BinaryFormat.SEC_DRIVER) {
                    idtPatches.add(new Z64BinaryFormat.IdtPatch(s.ivn, resolved));
                }
                if (s.binding == Z64BinaryFormat.BIND_GLOBAL) {
                    if (globalSyms.containsKey(s.name)) {
                        throw new CompileException("linker: duplicate global symbol '" + s.name + "'");
                    }
                    globalSyms.put(s.name, resolved);
                }
            }
        }

        // Step 4: Apply all relocations
        for (int i = 0; i < objects.size(); i++) {
            Z64BinaryFormat.ObjectFile obj = objects.get(i);
            for (Z64BinaryFormat.ObjReloc r : obj.relocations) {
                Z64BinaryFormat.ObjSymbol targetSym = obj.symbols.get(r.symIndex);
                long symAddr;
                if (targetSym.section != Z64BinaryFormat.SEC_UNDEF) {
                    symAddr = resolveSymbolAddress(targetSym, dataBases[i], textBases[i]);
                } else {
                    Long g = globalSyms.get(targetSym.name);
                    if (g == null) {
                        throw new CompileException("linker: undefined symbol '" + targetSym.name + "'");
                    }
                    symAddr = g;
                }
                long finalVal = symAddr + r.addend;

                // Map object-local patchOffset to final payload offset
                int outOff;
                if (r.patchOffset < obj.dataSize) {
                    outOff = (int) ((dataBases[i] - loadAddress) + r.patchOffset);
                } else {
                    outOff = (int) ((textBases[i] - loadAddress) + (r.patchOffset - obj.dataSize));
                }

                switch (r.type) {
                    case Z64BinaryFormat.R_Z64_ABS64_DATA:
                    case Z64BinaryFormat.R_Z64_IMM64:
                        Z64BinaryFormat.putLE64(payload, outOff, finalVal);
                        break;
                    case Z64BinaryFormat.R_Z64_DISP32:
                        Z64BinaryFormat.putLE32(payload, outOff, (int) finalVal);
                        break;
                    default:
                        throw new CompileException("linker: unknown relocation type " + r.type);
                }
            }
        }

        // Step 5: Resolve entry point (__start preferred, else main)
        Long entry = globalSyms.get("__start");
        if (entry == null) entry = globalSyms.get("main");
        if (entry == null) {
            throw new CompileException("linker: no entry point ('__start' or 'main') found");
        }

        return new Z64BinaryFormat.ExecFile(loadAddress, entry, payload, idtPatches);
    }

    private static long resolveSymbolAddress(Z64BinaryFormat.ObjSymbol s, long dataBase, long textBase) {
        if (s.section == Z64BinaryFormat.SEC_DATA) {
            return dataBase + s.offset;
        }
        return textBase + s.offset;
    }
}
