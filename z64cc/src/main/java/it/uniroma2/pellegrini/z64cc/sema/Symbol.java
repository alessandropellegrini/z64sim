/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.sema;

import it.uniroma2.pellegrini.z64cc.frontend.SourceLocation;

/**
 * Resolved symbol (variable, parameter, or function) in a lexical scope.
 */
public final class Symbol {
    public enum Kind {
        LOCAL_VAR,
        PARAM,
        GLOBAL_VAR,
        STATIC_LOCAL_VAR,
        FUNCTION
    }

    public final String name;
    public final Kind kind;
    public Type type;
    public final SourceLocation location;
    public final boolean isStatic;
    public final boolean isExtern;

    /** Stack frame offset relative to %rbp (negative for locals, positive for stack-passed params). */
    public int stackOffset;
    /** Mangled assembly label for globals, static locals, and functions. */
    public String asmLabel;
    /** Whether this symbol is defined in the current translation unit (vs extern declaration). */
    public boolean defined;
    /** Interrupt vector number if this is an ISR function, else null. */
    public Integer interruptVector;
    /** Explicit alignment from _Alignas (0 if default). */
    public int explicitAlign;
    /** True if the symbol's address is ever taken (&x, "m" asm constraint, etc.). */
    public boolean addressTaken;
    /** Virtual register index (>= 0) if promoted out of stack, else -1. */
    public int vreg = -1;
    /** Preferred physical ABI register for parameters (e.g. "%rdi"), else null. */
    public String preferredReg;

    public Symbol(String name, Kind kind, Type type, SourceLocation location, boolean isStatic, boolean isExtern) {
        this.name = name;
        this.kind = kind;
        this.type = type;
        this.location = location;
        this.isStatic = isStatic;
        this.isExtern = isExtern;
    }
}
