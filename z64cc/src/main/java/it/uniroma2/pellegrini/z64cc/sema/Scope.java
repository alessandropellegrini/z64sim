/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.sema;

import java.util.HashMap;
import java.util.Map;

/**
 * Lexical scope for symbols, typedefs, struct/union tags, and enum constants.
 */
public class Scope {
    private final Scope parent;
    private final Map<String, Symbol> symbols = new HashMap<>();
    private final Map<String, Long> enumConsts = new HashMap<>();
    private final Map<String, Type> typedefs = new HashMap<>();
    private final Map<String, Type> tags = new HashMap<>();

    public Scope(Scope parent) {
        this.parent = parent;
    }

    public Scope getParent() {
        return parent;
    }

    public boolean isGlobal() {
        return parent == null;
    }

    public void defineSymbol(String name, Symbol sym) {
        symbols.put(name, sym);
        enumConsts.remove(name);
    }

    public Symbol lookupSymbolLocal(String name) {
        return symbols.get(name);
    }

    public Symbol lookupSymbol(String name) {
        for (Scope s = this; s != null; s = s.parent) {
            if (s.symbols.containsKey(name)) return s.symbols.get(name);
            if (s.enumConsts.containsKey(name)) return null; // shadowed by enum constant
        }
        return null;
    }

    public void defineEnumConst(String name, long value) {
        enumConsts.put(name, value);
        symbols.remove(name);
    }

    public Long lookupEnumConst(String name) {
        for (Scope s = this; s != null; s = s.parent) {
            if (s.enumConsts.containsKey(name)) return s.enumConsts.get(name);
            if (s.symbols.containsKey(name)) return null; // shadowed by variable/function
        }
        return null;
    }

    public void defineTypedef(String name, Type type) {
        typedefs.put(name, type);
    }

    public Type lookupTypedef(String name) {
        for (Scope s = this; s != null; s = s.parent) {
            if (s.typedefs.containsKey(name)) return s.typedefs.get(name);
        }
        return null;
    }

    public void defineTag(String name, Type type) {
        tags.put(name, type);
    }

    public Type lookupTagLocal(String name) {
        return tags.get(name);
    }

    public Type lookupTag(String name) {
        for (Scope s = this; s != null; s = s.parent) {
            if (s.tags.containsKey(name)) return s.tags.get(name);
        }
        return null;
    }
}
