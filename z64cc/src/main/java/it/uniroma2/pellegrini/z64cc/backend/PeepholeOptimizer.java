/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Always-on peephole optimizer operating on emitted z64 assembly lines.
 */
public final class PeepholeOptimizer {

    private static final Pattern LEA_RBP_PATTERN =
            Pattern.compile("^leaq\\s+(-?\\d+\\(%rbp\\)),\\s*(%r[a-z0-9]+)$");
    private static final Pattern LOAD_IND_PATTERN =
            Pattern.compile("^(movq|movl|movw|movb|movsbq|movzbq|movswq|movzwq|movslq|movzlq)\\s+\\((%r[a-z0-9]+)\\),\\s*(%r[a-z0-9]+)$");
    private static final Pattern STORE_IND_PATTERN =
            Pattern.compile("^(movq|movl|movw|movb)\\s+([^,]+),\\s*\\((%r[a-z0-9]+)\\)$");
    private static final Pattern REDUNDANT_EXT_PATTERN =
            Pattern.compile("^(movsbq|movzbq|movswq|movzwq|movslq|movzlq)\\s+%[a-z0-9]+,\\s*%rax$");

    private PeepholeOptimizer() {
    }

    public static void optimize(AsmBuilder asm) {
        optimizeLines(asm.getTextLines());
        for (AsmBuilder.DriverBlock db : asm.getDrivers()) {
            optimizeLines(db.lines);
        }
    }

    public static void optimizeLines(List<String> lines) {
        boolean changed = true;
        while (changed) {
            changed = false;
            List<String> out = new ArrayList<>(lines.size());
            for (int i = 0; i < lines.size(); i++) {
                String cur = lines.get(i).trim();

                // 1. Eliminate redundant self-moves: movq %r, %r
                if (cur.startsWith("movq ")) {
                    String[] parts = cur.substring(5).split(",");
                    if (parts.length == 2 && parts[0].trim().equals(parts[1].trim())) {
                        changed = true;
                        continue;
                    }
                }

                // 2. Eliminate addq $0, %r and subq $0, %r
                if (cur.startsWith("addq $0, ") || cur.startsWith("subq $0, ")) {
                    changed = true;
                    continue;
                }

                // 3. Fold leaq off(%rbp), %reg + load/store (%reg) -> direct off(%rbp) access
                if (i + 1 < lines.size() && cur.startsWith("leaq ")) {
                    Matcher lm = LEA_RBP_PATTERN.matcher(cur);
                    if (lm.matches()) {
                        String mem = lm.group(1);
                        String addrReg = lm.group(2);
                        String next = lines.get(i + 1).trim();

                        Matcher loadM = LOAD_IND_PATTERN.matcher(next);
                        if (loadM.matches() && loadM.group(2).equals(addrReg) && loadM.group(3).equals(addrReg)) {
                            out.add("    " + loadM.group(1) + " " + mem + ", " + loadM.group(3));
                            i++;
                            changed = true;
                            continue;
                        }

                        Matcher storeM = STORE_IND_PATTERN.matcher(next);
                        if (addrReg.equals("%rcx") && storeM.matches() && storeM.group(3).equals(addrReg)
                                && !storeM.group(2).trim().equals(addrReg)) {
                            out.add("    " + storeM.group(1) + " " + storeM.group(2).trim() + ", " + mem);
                            i++;
                            changed = true;
                            continue;
                        }
                    }
                }

                // 4. Fold movq <op1>, %rax; pushq %rax; movq <op2>, %rax; popq %rcx -> movq <op1>, %rcx; movq <op2>, %rax
                if (i + 3 < lines.size() && cur.startsWith("movq ") && cur.endsWith(", %rax")) {
                    String n1 = lines.get(i + 1).trim();
                    String n2 = lines.get(i + 2).trim();
                    String n3 = lines.get(i + 3).trim();
                    if (n1.equals("pushq %rax") && n2.startsWith("movq ") && n2.endsWith(", %rax")
                            && n3.equals("popq %rcx")) {
                        String op1 = cur.substring(5, cur.length() - 6).trim();
                        String op2 = n2.substring(5, n2.length() - 6).trim();
                        if (!op2.contains("%rax") && !op2.contains("%rcx")) {
                            out.add("    movq " + op1 + ", %rcx");
                            out.add("    movq " + op2 + ", %rax");
                            i += 3;
                            changed = true;
                            continue;
                        }
                    }
                }

                // 4b. Fold pushq %r1 immediately followed by popq %r2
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

                // 5. Eliminate duplicate consecutive extensions into %rax (e.g. movsbq ... %rax; movsbq %al, %rax)
                if (i + 1 < lines.size() && (cur.startsWith("movsbq ") || cur.startsWith("movzbq ")
                        || cur.startsWith("movswq ") || cur.startsWith("movzwq ")
                        || cur.startsWith("movslq ") || cur.startsWith("movzlq "))
                        && cur.endsWith(", %rax")) {
                    String next = lines.get(i + 1).trim();
                    if (REDUNDANT_EXT_PATTERN.matcher(next).matches()) {
                        String curOp = cur.substring(0, 6);
                        String nextOp = next.substring(0, 6);
                        if (curOp.equals(nextOp)
                                || ((curOp.equals("movsbq") || curOp.equals("movzbq")) && nextOp.equals("movslq"))
                                || ((curOp.equals("movswq") || curOp.equals("movzwq")) && nextOp.equals("movslq"))) {
                            out.add(lines.get(i));
                            i++;
                            changed = true;
                            continue;
                        }
                    }
                }

                // 6. Eliminate movq $0, %rax followed by sign/zero extension of %rax
                if (i + 1 < lines.size() && cur.equals("movq $0, %rax")) {
                    String next = lines.get(i + 1).trim();
                    if (REDUNDANT_EXT_PATTERN.matcher(next).matches()) {
                        out.add(lines.get(i));
                        i++;
                        changed = true;
                        continue;
                    }
                }

                // 7. Eliminate jmp L immediately followed by L:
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
