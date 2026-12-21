/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend.regalloc;

import java.util.HashSet;
import java.util.Set;

/**
 * Live range [start, end] of a virtual register for linear-scan allocation.
 */
public final class LiveInterval {
    public final int vreg;
    public int start;
    public int end;
    public final String preferredReg;
    public final int spillOffset;
    public boolean crossesCall;
    public final Set<String> forbiddenRegs = new HashSet<>();

    /** Assigned physical 64-bit register (e.g. "%rdi", "%r12"), or null if spilled. */
    public String assignedReg;

    public LiveInterval(int vreg, int start, int end, String preferredReg, int spillOffset) {
        this.vreg = vreg;
        this.start = start;
        this.end = end;
        this.preferredReg = preferredReg;
        this.spillOffset = spillOffset;
    }

    public boolean isSpilled() {
        return assignedReg == null;
    }
}
