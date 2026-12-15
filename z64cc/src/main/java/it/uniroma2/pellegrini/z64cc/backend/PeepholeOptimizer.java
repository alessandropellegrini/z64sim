/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import java.util.ArrayList;
import java.util.List;

/**
 * Peephole optimizer (-O1) operating on emitted z64 assembly lines.
 */
public final class PeepholeOptimizer {

    private PeepholeOptimizer() {
    }

    public static void optimize(AsmBuilder asm) {
        optimizeLines(asm.getTextLines());
        for (AsmBuilder.DriverBlock db : asm.getDrivers()) {
            optimizeLines(db.lines);
        }
    }

    private static void optimizeLines(List<String> lines) {
        boolean changed = true;
        while (changed) {
            changed = false;
            List<String> out = new ArrayList<>(lines.size());
            for (int i = 0; i < lines.size(); i++) {
                String cur = lines.get(i).trim();

                // Eliminate redundant self-moves: movq %r, %r
                if (cur.startsWith("movq ")) {
                    String[] parts = cur.substring(5).split(",");
                    if (parts.length == 2 && parts[0].trim().equals(parts[1].trim())) {
                        changed = true;
                        continue;
                    }
                }

                // Eliminate addq $0, %r and subq $0, %r
                if (cur.startsWith("addq $0, ") || cur.startsWith("subq $0, ")) {
                    changed = true;
                    continue;
                }

                // Eliminate pushq %r1 immediately followed by popq %r2
                if (i + 1 < lines.size() && cur.startsWith("pushq %")) {
                    String next = lines.get(i + 1).trim();
                    if (next.startsWith("popq %")) {
                        String r1 = cur.substring(6).trim();
                        String r2 = next.substring(5).trim();
                        if (!r1.equals(r2)) {
                            out.add("    movq " + r1 + ", " + r2);
                        }
                        i++;
                        changed = true;
                        continue;
                    }
                }

                // Eliminate movq $imm, %rax; pushq %rax; movq ..., %rax; popq %rcx -> keep clean when trivial
                // Eliminate jmp L immediately followed by L:
                if (i + 1 < lines.size() && cur.startsWith("jmp ")) {
                    String target = cur.substring(4).trim();
                    String next = lines.get(i + 1).trim();
                    if (next.equals(target + ":")) {
                        changed = true;
                        continue;
                    }
                }

                out.add(lines.get(i));
            }
            if (changed) {
                lines.clear();
                lines.addAll(out);
            }
        }
    }
}
