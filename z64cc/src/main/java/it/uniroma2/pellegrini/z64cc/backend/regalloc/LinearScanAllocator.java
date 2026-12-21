/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend.regalloc;

import it.uniroma2.pellegrini.z64cc.backend.RegisterInfo;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Backward dataflow liveness analysis + Poletto & Sarkar linear-scan register allocator
 * operating on virtual-register z64 function IR (%v0, %v1, ...).
 *
 * Physical register partitioning:
 *   - Scratch (reserved for expression evaluation): %rax, %rcx, %r10, %r11
 *   - Caller-saved allocatable pool: %rdi, %rsi, %rdx, %r8, %r9
 *   - Callee-saved allocatable pool: %r12, %r13, %r14, %r15, %rbx
 */
public final class LinearScanAllocator {

    private static final String[] CALLER_SAVED_POOL = {"%rdi", "%rsi", "%rdx", "%r8", "%r9"};
    private static final String[] CALLEE_SAVED_POOL = {"%r12", "%r13", "%r14", "%r15", "%rbx"};
    private static final Set<String> CALLEE_SAVED_SET = new HashSet<>(Arrays.asList(CALLEE_SAVED_POOL));

    private static final Pattern VREG_PATTERN = Pattern.compile("%v(\\d+)");
    private static final Pattern PHYS_REG_PATTERN = Pattern.compile("%(r(?:1[0-5]|[89]|[a-ds][xi]|bp|sp)[bwdl]?|[a-ds][ilx]|e[a-ds][xi])");

    public static final class Result {
        public final List<String> lines;
        public final List<String> usedCalleeSaved;
        public final boolean anySpilled;

        public Result(List<String> lines, List<String> usedCalleeSaved, boolean anySpilled) {
            this.lines = lines;
            this.usedCalleeSaved = usedCalleeSaved;
            this.anySpilled = anySpilled;
        }
    }

    private LinearScanAllocator() {
    }

    public static Result allocate(List<String> irLines,
                                  Map<Integer, String> preferredRegs,
                                  Map<Integer, Integer> spillOffsets) {
        int n = irLines.size();
        if (n == 0 || spillOffsets.isEmpty()) {
            return new Result(new ArrayList<>(irLines), Collections.emptyList(), false);
        }

        // ---- Step 1: Parse instructions, labels, uses, defs, and physical clobbers ----
        Map<String, Integer> labelToIdx = new HashMap<>();
        @SuppressWarnings("unchecked")
        Set<Integer>[] uses = new Set[n];
        @SuppressWarnings("unchecked")
        Set<Integer>[] defs = new Set[n];
        @SuppressWarnings("unchecked")
        Set<String>[] physTouched = new Set[n];
        boolean[] isCall = new boolean[n];
        String[] jumpTarget = new String[n];
        boolean[] isUncondJump = new boolean[n];
        boolean[] isRet = new boolean[n];

        for (int i = 0; i < n; i++) {
            uses[i] = new HashSet<>();
            defs[i] = new HashSet<>();
            physTouched[i] = new HashSet<>();
            String s = irLines.get(i).trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            if (s.endsWith(":")) {
                labelToIdx.put(s.substring(0, s.length() - 1), i);
                continue;
            }
            int sp = s.indexOf(' ');
            String mn = (sp < 0 ? s : s.substring(0, sp)).toLowerCase();
            String ops = sp < 0 ? "" : s.substring(sp + 1).trim();

            if (mn.equals("ret") || mn.equals("retq") || mn.equals("iret") || mn.equals("iretq")) {
                isRet[i] = true;
            } else if (mn.equals("jmp")) {
                isUncondJump[i] = true;
                if (!ops.startsWith("*")) jumpTarget[i] = ops;
            } else if (mn.startsWith("j")) {
                if (!ops.startsWith("*")) jumpTarget[i] = ops;
            } else if (mn.startsWith("call")) {
                isCall[i] = true;
                physTouched[i].addAll(Arrays.asList(CALLER_SAVED_POOL));
            } else if (mn.startsWith("movs") && ops.isEmpty()) {
                physTouched[i].add("%rdi");
                physTouched[i].add("%rsi");
                physTouched[i].add("%rcx");
            } else if (mn.startsWith("stos")) {
                physTouched[i].add("%rdi");
                physTouched[i].add("%rcx");
            } else if (mn.startsWith("mul") || mn.startsWith("imul") || mn.startsWith("div") || mn.startsWith("idiv")) {
                physTouched[i].add("%rdx");
            }

            // Collect physical registers explicitly mentioned on this line
            Matcher pm = PHYS_REG_PATTERN.matcher(ops);
            while (pm.find()) {
                String norm = RegisterInfo.normalizeReg(pm.group(0));
                if (norm != null) {
                    physTouched[i].add(norm);
                }
            }

            // Determine vreg uses and defs
            int comma = RegisterInfo.findTopLevelComma(ops);
            if (comma >= 0) {
                String src = ops.substring(0, comma).trim();
                String dst = ops.substring(comma + 1).trim();
                collectVregs(src, uses[i]);
                if (mn.startsWith("mov") || mn.startsWith("lea")) {
                    // Pure write to dst if dst is a bare %vN; otherwise memory deref uses %vN
                    Integer dstV = exactVreg(dst);
                    if (dstV != null) {
                        defs[i].add(dstV);
                    } else {
                        collectVregs(dst, uses[i]);
                    }
                } else if (mn.startsWith("cmp") || mn.startsWith("test")) {
                    collectVregs(dst, uses[i]);
                } else {
                    // Read-modify-write (add, sub, and, or, xor, ...)
                    Integer dstV = exactVreg(dst);
                    if (dstV != null) {
                        uses[i].add(dstV);
                        defs[i].add(dstV);
                    } else {
                        collectVregs(dst, uses[i]);
                    }
                }
            } else if (!ops.isEmpty()) {
                Integer v = exactVreg(ops);
                if (v != null && (mn.startsWith("pop") || mn.startsWith("neg") || mn.startsWith("not"))) {
                    if (!mn.startsWith("pop")) uses[i].add(v);
                    defs[i].add(v);
                } else {
                    collectVregs(ops, uses[i]);
                }
            }
        }

        // ---- Step 2: Backward dataflow liveness analysis ----
        @SuppressWarnings("unchecked")
        Set<Integer>[] liveIn = new Set[n];
        @SuppressWarnings("unchecked")
        Set<Integer>[] liveOut = new Set[n];
        for (int i = 0; i < n; i++) {
            liveIn[i] = new HashSet<>();
            liveOut[i] = new HashSet<>();
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = n - 1; i >= 0; i--) {
                Set<Integer> newOut = new HashSet<>();
                if (!isRet[i]) {
                    if (!isUncondJump[i] && i + 1 < n) {
                        newOut.addAll(liveIn[i + 1]);
                    }
                    if (jumpTarget[i] != null) {
                        Integer tIdx = labelToIdx.get(jumpTarget[i]);
                        if (tIdx != null) {
                            newOut.addAll(liveIn[tIdx]);
                        }
                    }
                }
                Set<Integer> newIn = new HashSet<>(newOut);
                newIn.removeAll(defs[i]);
                newIn.addAll(uses[i]);

                if (!newOut.equals(liveOut[i]) || !newIn.equals(liveIn[i])) {
                    liveOut[i] = newOut;
                    liveIn[i] = newIn;
                    changed = true;
                }
            }
        }

        // ---- Step 3: Build live intervals & per-interval forbidden physical regs ----
        Map<Integer, LiveInterval> intervalMap = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            Set<Integer> liveHere = new HashSet<>(liveIn[i]);
            liveHere.addAll(liveOut[i]);
            liveHere.addAll(defs[i]);
            for (int v : liveHere) {
                LiveInterval iv = intervalMap.get(v);
                if (iv == null) {
                    iv = new LiveInterval(v, i, i, preferredRegs.get(v), spillOffsets.getOrDefault(v, -8));
                    intervalMap.put(v, iv);
                } else {
                    if (i < iv.start) iv.start = i;
                    if (i > iv.end) iv.end = i;
                }
            }
        }

        // Determine call crossings and physical register interferences for each interval
        for (LiveInterval iv : intervalMap.values()) {
            for (int i = iv.start; i <= iv.end; i++) {
                if (isCall[i] && i > iv.start && i < iv.end) {
                    iv.crossesCall = true;
                } else if (isCall[i] && liveOut[i].contains(iv.vreg)) {
                    iv.crossesCall = true;
                }
                // Don't forbid the parameter's own initial copy instruction (movq %rdi, %v0)
                if (i == iv.start && defs[i].contains(iv.vreg) && !uses[i].contains(iv.vreg)) {
                    continue;
                }
                // Any physical register touched while this vreg is live across instruction i cannot be assigned to it
                if (!physTouched[i].isEmpty()) {
                    // If instruction i writes/touches a physical reg while vreg is live across or used after i
                    if (liveIn[i].contains(iv.vreg) || liveOut[i].contains(iv.vreg)) {
                        iv.forbiddenRegs.addAll(physTouched[i]);
                    }
                }
            }
        }

        // ---- Step 4: Poletto & Sarkar Linear-Scan Register Allocation ----
        List<LiveInterval> sorted = new ArrayList<>(intervalMap.values());
        sorted.sort(Comparator.comparingInt(a -> a.start));

        List<LiveInterval> active = new ArrayList<>();
        Set<String> inUse = new HashSet<>();
        LinkedHashSet<String> usedCalleeSaved = new LinkedHashSet<>();
        boolean anySpilled = false;

        for (LiveInterval cur : sorted) {
            // Expire old intervals with end < cur.start
            Iterator<LiveInterval> it = active.iterator();
            while (it.hasNext()) {
                LiveInterval a = it.next();
                if (a.end < cur.start) {
                    inUse.remove(a.assignedReg);
                    it.remove();
                }
            }

            String chosen = pickRegister(cur, inUse);
            if (chosen != null) {
                cur.assignedReg = chosen;
                inUse.add(chosen);
                if (CALLEE_SAVED_SET.contains(chosen)) {
                    usedCalleeSaved.add(chosen);
                }
                active.add(cur);
                active.sort(Comparator.comparingInt(a -> a.end));
            } else {
                // Spill the interval with the furthest end point (or cur itself)
                anySpilled = true;
                if (!active.isEmpty()) {
                    LiveInterval last = active.get(active.size() - 1);
                    if (last.end > cur.end && !cur.forbiddenRegs.contains(last.assignedReg)
                            && (!cur.crossesCall || CALLEE_SAVED_SET.contains(last.assignedReg))) {
                        cur.assignedReg = last.assignedReg;
                        last.assignedReg = null;
                        active.remove(active.size() - 1);
                        active.add(cur);
                        active.sort(Comparator.comparingInt(a -> a.end));
                    }
                }
            }
        }

        // ---- Step 5: Rewrite %vN tokens to physical registers or spill slots ----
        List<String> rewritten = new ArrayList<>(n);
        for (String line : irLines) {
            if (!line.contains("%v")) {
                rewritten.add(line);
                continue;
            }
            rewritten.add(rewriteLine(line, intervalMap));
        }

        return new Result(rewritten, new ArrayList<>(usedCalleeSaved), anySpilled);
    }

    private static String pickRegister(LiveInterval cur, Set<String> inUse) {
        // 1. Honor preferred ABI register if free, not forbidden, and safe across calls
        if (cur.preferredReg != null && !cur.crossesCall
                && !inUse.contains(cur.preferredReg) && !cur.forbiddenRegs.contains(cur.preferredReg)) {
            return cur.preferredReg;
        }
        // 2. If it doesn't cross a call, prefer caller-saved pool (zero prologue/epilogue save cost!)
        if (!cur.crossesCall) {
            for (String r : CALLER_SAVED_POOL) {
                if (!inUse.contains(r) && !cur.forbiddenRegs.contains(r)) {
                    return r;
                }
            }
        }
        // 3. Otherwise (or if caller-saved pool is full), use callee-saved pool
        for (String r : CALLEE_SAVED_POOL) {
            if (!inUse.contains(r) && !cur.forbiddenRegs.contains(r)) {
                return r;
            }
        }
        return null;
    }

    private static String rewriteLine(String line, Map<Integer, LiveInterval> intervals) {
        Matcher m = VREG_PATTERN.matcher(line);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            int v = Integer.parseInt(m.group(1));
            LiveInterval iv = intervals.get(v);
            String repl;
            if (iv != null && iv.assignedReg != null) {
                repl = iv.assignedReg;
            } else {
                int off = (iv != null) ? iv.spillOffset : -8;
                repl = off + "(%rbp)";
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(repl));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static void collectVregs(String text, Set<Integer> out) {
        Matcher m = VREG_PATTERN.matcher(text);
        while (m.find()) {
            out.add(Integer.parseInt(m.group(1)));
        }
    }

    private static Integer exactVreg(String operand) {
        String t = operand.trim();
        Matcher m = VREG_PATTERN.matcher(t);
        if (m.matches()) {
            return Integer.parseInt(m.group(1));
        }
        return null;
    }
}
