/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

/**
 * Deterministic case-insensitive-safe label mangler for z64sim's assembler
 * (which uses IGNORE_CASE = true and reserves instruction mnemonics as tokens).
 */
public final class LabelMangler {
    private int labelCounter = 0;
    private int stringCounter = 0;

    /**
     * Mangles a C identifier into a lowercase-only z64 assembly label that
     * cannot collide with instruction mnemonics or differ only by case.
     */
    public static String mangleGlobal(String cName) {
        StringBuilder sb = new StringBuilder("c_");
        for (int i = 0; i < cName.length(); i++) {
            char c = cName.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                sb.append("_u").append(Character.toLowerCase(c));
            } else if (c == '_') {
                sb.append("__");
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * Mangles a file-scope static symbol with a translation-unit prefix.
     */
    public static String mangleStatic(int tuIndex, String cName) {
        return "s" + tuIndex + "_" + mangleGlobal(cName);
    }

    public String nextLocalLabel(String hint) {
        return ".l_" + hint + "_" + (labelCounter++);
    }

    public String nextStringLabel() {
        return ".str_" + (stringCounter++);
    }

    public static String mangleGotoLabel(String fnLabel, String userLabel) {
        return ".g_" + fnLabel + "_" + mangleGlobal(userLabel);
    }
}
