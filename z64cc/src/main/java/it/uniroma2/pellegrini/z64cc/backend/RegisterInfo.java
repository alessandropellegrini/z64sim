/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.backend;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Shared z64 register naming, sizing, and normalization tables.
 */
public final class RegisterInfo {

    public static final String[] ARG_REGS_64 = {"%rdi", "%rsi", "%rdx", "%rcx", "%r8", "%r9"};
    public static final String[] ARG_REGS_32 = {"%edi", "%esi", "%edx", "%ecx", "%r8d", "%r9d"};
    public static final String[] ARG_REGS_16 = {"%di", "%si", "%dx", "%cx", "%r8w", "%r9w"};
    public static final String[] ARG_REGS_8  = {"%dil", "%sil", "%dl", "%cl", "%r8b", "%r9b"};

    public static final String[] ALL_CALLER_SAVED = {
            "%rax", "%rcx", "%rdx", "%rsi", "%rdi", "%r8", "%r9", "%r10", "%r11"
    };

    private static final String[][] REG_TABLE = {
            {"%al", "%ax", "%eax", "%rax"},
            {"%cl", "%cx", "%ecx", "%rcx"},
            {"%dl", "%dx", "%edx", "%rdx"},
            {"%bl", "%bx", "%ebx", "%rbx"},
            {"%spl", "%sp", "%esp", "%rsp"},
            {"%bpl", "%bp", "%ebp", "%rbp"},
            {"%sil", "%si", "%esi", "%rsi"},
            {"%dil", "%di", "%edi", "%rdi"},
            {"%r8b", "%r8w", "%r8d", "%r8"},
            {"%r9b", "%r9w", "%r9d", "%r9"},
            {"%r10b", "%r10w", "%r10d", "%r10"},
            {"%r11b", "%r11w", "%r11d", "%r11"},
            {"%r12b", "%r12w", "%r12d", "%r12"},
            {"%r13b", "%r13w", "%r13d", "%r13"},
            {"%r14b", "%r14w", "%r14d", "%r14"},
            {"%r15b", "%r15w", "%r15d", "%r15"}
    };

    public static final Map<String, String> SUBREG_TO_64;

    static {
        Map<String, String> map = new HashMap<>();
        for (String[] row : REG_TABLE) {
            for (String r : row) {
                map.put(r, row[3]);
            }
        }
        SUBREG_TO_64 = Collections.unmodifiableMap(map);
    }

    private RegisterInfo() {
    }

    public static String normalizeReg(String op) {
        if (op == null) return null;
        return SUBREG_TO_64.get(op.trim().toLowerCase());
    }

    public static String formatSizedReg(String reg64, int size) {
        int col = (size == 1) ? 0 : (size == 2) ? 1 : (size == 4) ? 2 : 3;
        for (String[] row : REG_TABLE) {
            if (row[3].equals(reg64)) return row[col];
        }
        return reg64;
    }

    public static String sizeSuffix(int size) {
        switch (size) {
            case 1: return "b";
            case 2: return "w";
            case 4: return "l";
            default: return "q";
        }
    }

    public static int findTopLevelComma(String s) {
        int depth = 0;
        int last = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(') depth++;
            else if (c == ')') depth--;
            else if (c == ',' && depth == 0) last = i;
        }
        return last;
    }
}
