/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.frontend;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * C11 Preprocessor supporting #define (object & function-like), #undef,
 * #ifdef/#ifndef/#if/#elif/#else/#endif, #include, #error, #pragma,
 * and built-in freestanding headers.
 */
public class Preprocessor {

    private static final class Macro {
        final String name;
        final List<String> params; // null for object-like
        final String body;

        Macro(String name, List<String> params, String body) {
            this.name = name;
            this.params = params;
            this.body = body;
        }

        boolean isFunctionLike() {
            return params != null;
        }
    }

    private static final class CondState {
        final boolean parentActive;
        boolean currentActive;
        boolean branchTaken;
        boolean seenElse;

        CondState(boolean parentActive, boolean condition) {
            this.parentActive = parentActive;
            this.currentActive = parentActive && condition;
            this.branchTaken = condition;
            this.seenElse = false;
        }
    }

    private final Map<String, Macro> macros = new HashMap<>();
    private final List<Path> includePaths = new ArrayList<>();
    private int includeDepth = 0;
    private static final int MAX_INCLUDE_DEPTH = 64;

    public Preprocessor(List<Path> includePaths, Map<String, String> predefined) {
        if (includePaths != null) {
            this.includePaths.addAll(includePaths);
        }
        defineObject("__STDC__", "1");
        defineObject("__STDC_VERSION__", "201112L");
        defineObject("__STDC_HOSTED__", "0");
        defineObject("__Z64__", "1");
        defineObject("__LP64__", "1");
        if (predefined != null) {
            for (Map.Entry<String, String> e : predefined.entrySet()) {
                defineObject(e.getKey(), e.getValue() == null ? "1" : e.getValue());
            }
        }
    }

    public void defineObject(String name, String body) {
        macros.put(name, new Macro(name, null, body == null ? "" : body));
    }

    public String process(String source, String fileName, Path baseDir) {
        String spliced = spliceAndStripComments(source);
        String[] lines = spliced.split("\n", -1);
        StringBuilder out = new StringBuilder();
        Deque<CondState> condStack = new ArrayDeque<>();

        for (int lineIdx = 0; lineIdx < lines.length; lineIdx++) {
            int lineNum = lineIdx + 1;
            String line = lines[lineIdx];
            String trimmed = line.trim();

            if (trimmed.startsWith("#")) {
                handleDirective(trimmed.substring(1).trim(), fileName, lineNum, baseDir, condStack, out);
                out.append('\n');
            } else {
                if (isActive(condStack)) {
                    out.append(expandLine(line, fileName, lineNum, new HashSet<>()));
                }
                out.append('\n');
            }
        }

        if (!condStack.isEmpty()) {
            throw new CompileException(new SourceLocation(fileName, lines.length, 1),
                    "unterminated #if/#ifdef/#ifndef directive");
        }
        return out.toString();
    }

    private boolean isActive(Deque<CondState> condStack) {
        return condStack.isEmpty() || condStack.peek().currentActive;
    }

    private void handleDirective(String rest, String fileName, int lineNum, Path baseDir,
                                 Deque<CondState> condStack, StringBuilder out) {
        if (rest.isEmpty()) {
            return;
        }
        SourceLocation loc = new SourceLocation(fileName, lineNum, 1);

        int sp = 0;
        while (sp < rest.length() && isIdentPart(rest.charAt(sp))) sp++;
        String dir = rest.substring(0, sp);
        String args = rest.substring(sp).trim();

        switch (dir) {
            case "ifdef": {
                boolean parent = isActive(condStack);
                boolean cond = parent && macros.containsKey(firstWord(args));
                condStack.push(new CondState(parent, cond));
                return;
            }
            case "ifndef": {
                boolean parent = isActive(condStack);
                boolean cond = parent && !macros.containsKey(firstWord(args));
                condStack.push(new CondState(parent, cond));
                return;
            }
            case "if": {
                boolean parent = isActive(condStack);
                boolean cond = parent && evalIfExpr(args, loc) != 0;
                condStack.push(new CondState(parent, cond));
                return;
            }
            case "elif": {
                if (condStack.isEmpty() || condStack.peek().seenElse) {
                    throw new CompileException(loc, "#elif without matching #if");
                }
                CondState top = condStack.peek();
                if (!top.parentActive || top.branchTaken) {
                    top.currentActive = false;
                } else {
                    boolean cond = evalIfExpr(args, loc) != 0;
                    top.currentActive = cond;
                    if (cond) top.branchTaken = true;
                }
                return;
            }
            case "else": {
                if (condStack.isEmpty() || condStack.peek().seenElse) {
                    throw new CompileException(loc, "#else without matching #if");
                }
                CondState top = condStack.peek();
                top.seenElse = true;
                top.currentActive = top.parentActive && !top.branchTaken;
                top.branchTaken = true;
                return;
            }
            case "endif": {
                if (condStack.isEmpty()) {
                    throw new CompileException(loc, "#endif without matching #if");
                }
                condStack.pop();
                return;
            }
            default:
                break;
        }

        if (!isActive(condStack)) {
            return;
        }

        switch (dir) {
            case "define":
                handleDefine(args, loc);
                break;
            case "undef":
                macros.remove(firstWord(args));
                break;
            case "include":
                handleInclude(args, loc, baseDir, out);
                break;
            case "error":
                throw new CompileException(loc, "#error " + args);
            case "pragma":
            case "line":
                // Ignore safely
                break;
            default:
                throw new CompileException(loc, "unknown preprocessor directive '#" + dir + "'");
        }
    }

    private void handleDefine(String args, SourceLocation loc) {
        if (args.isEmpty()) {
            throw new CompileException(loc, "missing macro name in #define");
        }
        int i = 0;
        while (i < args.length() && isIdentPart(args.charAt(i))) i++;
        String name = args.substring(0, i);
        if (name.isEmpty()) {
            throw new CompileException(loc, "invalid macro name in #define");
        }
        // Function-like macro only if '(' immediately follows name with no whitespace
        if (i < args.length() && args.charAt(i) == '(') {
            int close = args.indexOf(')', i + 1);
            if (close < 0) {
                throw new CompileException(loc, "unterminated parameter list in #define " + name);
            }
            String paramStr = args.substring(i + 1, close).trim();
            List<String> params = new ArrayList<>();
            if (!paramStr.isEmpty()) {
                for (String p : paramStr.split(",")) {
                    params.add(p.trim());
                }
            }
            String body = args.substring(close + 1).trim();
            macros.put(name, new Macro(name, params, body));
        } else {
            String body = args.substring(i).trim();
            macros.put(name, new Macro(name, null, body));
        }
    }

    private void handleInclude(String args, SourceLocation loc, Path baseDir, StringBuilder out) {
        if (includeDepth >= MAX_INCLUDE_DEPTH) {
            throw new CompileException(loc, "#include nested too deeply");
        }
        String expanded = expandLine(args, loc.getFile(), loc.getLine(), new HashSet<>()).trim();
        boolean angled;
        String headerName;
        if (expanded.startsWith("<") && expanded.endsWith(">")) {
            angled = true;
            headerName = expanded.substring(1, expanded.length() - 1);
        } else if (expanded.startsWith("\"") && expanded.endsWith("\"")) {
            angled = false;
            headerName = expanded.substring(1, expanded.length() - 1);
        } else {
            throw new CompileException(loc, "malformed #include: " + expanded);
        }

        String content = null;
        Path resolvedBase = baseDir;
        String resolvedName = headerName;

        if (!angled && baseDir != null) {
            Path p = baseDir.resolve(headerName);
            if (Files.isRegularFile(p)) {
                content = readFile(p, loc);
                resolvedBase = p.getParent();
                resolvedName = p.toString();
            }
        }
        if (content == null && angled) {
            content = BuiltInHeaders.get(headerName);
        }
        if (content == null) {
            for (Path dir : includePaths) {
                Path p = dir.resolve(headerName);
                if (Files.isRegularFile(p)) {
                    content = readFile(p, loc);
                    resolvedBase = p.getParent();
                    resolvedName = p.toString();
                    break;
                }
            }
        }
        if (content == null && !angled) {
            content = BuiltInHeaders.get(headerName);
        }
        if (content == null) {
            throw new CompileException(loc, "header file not found: " + headerName);
        }

        includeDepth++;
        try {
            out.append(process(content, resolvedName, resolvedBase));
        } finally {
            includeDepth--;
        }
    }

    private static String readFile(Path p, SourceLocation loc) {
        try {
            return new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new CompileException(loc, "failed to read header '" + p + "': " + e.getMessage());
        }
    }

    private String expandLine(String text, String fileName, int lineNum, Set<String> expanding) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        int n = text.length();
        while (i < n) {
            char c = text.charAt(i);
            // Preserve string and character literals verbatim
            if (c == '"' || c == '\'') {
                int start = i++;
                while (i < n) {
                    char ch = text.charAt(i++);
                    if (ch == '\\' && i < n) {
                        i++;
                    } else if (ch == c) {
                        break;
                    }
                }
                out.append(text, start, i);
                continue;
            }
            if (isIdentStart(c)) {
                int start = i++;
                while (i < n && isIdentPart(text.charAt(i))) i++;
                String ident = text.substring(start, i);

                if (ident.equals("__LINE__")) {
                    out.append(lineNum);
                    continue;
                }
                if (ident.equals("__FILE__")) {
                    out.append('"').append(fileName.replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
                    continue;
                }

                Macro m = macros.get(ident);
                if (m != null && !expanding.contains(ident)) {
                    if (!m.isFunctionLike()) {
                        Set<String> next = new HashSet<>(expanding);
                        next.add(ident);
                        out.append(expandLine(m.body, fileName, lineNum, next));
                        continue;
                    } else {
                        int j = i;
                        while (j < n && (text.charAt(j) == ' ' || text.charAt(j) == '\t')) j++;
                        if (j < n && text.charAt(j) == '(') {
                            List<String> callArgs = new ArrayList<>();
                            int after = parseMacroArgs(text, j, callArgs, new SourceLocation(fileName, lineNum, j + 1));
                            if (callArgs.size() != m.params.size() && !(m.params.isEmpty() && callArgs.size() == 1 && callArgs.get(0).isEmpty())) {
                                throw new CompileException(new SourceLocation(fileName, lineNum, start + 1),
                                        "macro '" + ident + "' expects " + m.params.size() + " arguments, got " + callArgs.size());
                            }
                            if (m.params.isEmpty()) {
                                callArgs.clear();
                            }
                            String substituted = substituteMacroBody(m, callArgs, fileName, lineNum, expanding);
                            Set<String> next = new HashSet<>(expanding);
                            next.add(ident);
                            out.append(expandLine(substituted, fileName, lineNum, next));
                            i = after;
                            continue;
                        }
                    }
                }
                out.append(ident);
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private int parseMacroArgs(String text, int openParen, List<String> argsOut, SourceLocation loc) {
        int i = openParen + 1;
        int n = text.length();
        int depth = 1;
        StringBuilder cur = new StringBuilder();
        while (i < n && depth > 0) {
            char c = text.charAt(i);
            if (c == '"' || c == '\'') {
                cur.append(c);
                i++;
                while (i < n) {
                    char ch = text.charAt(i++);
                    cur.append(ch);
                    if (ch == '\\' && i < n) {
                        cur.append(text.charAt(i++));
                    } else if (ch == c) {
                        break;
                    }
                }
                continue;
            }
            if (c == '(') {
                depth++;
                cur.append(c);
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    argsOut.add(cur.toString().trim());
                    return i + 1;
                }
                cur.append(c);
            } else if (c == ',' && depth == 1) {
                argsOut.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
            i++;
        }
        throw new CompileException(loc, "unterminated macro invocation");
    }

    private String substituteMacroBody(Macro m, List<String> rawArgs, String fileName, int lineNum, Set<String> expanding) {
        Map<String, String> rawMap = new HashMap<>();
        Map<String, String> expMap = new HashMap<>();
        for (int k = 0; k < m.params.size(); k++) {
            String p = m.params.get(k);
            String raw = rawArgs.get(k);
            rawMap.put(p, raw);
            expMap.put(p, expandLine(raw, fileName, lineNum, expanding));
        }

        String body = m.body;
        StringBuilder out = new StringBuilder();
        int i = 0;
        int n = body.length();
        while (i < n) {
            char c = body.charAt(i);
            if (c == '"' || c == '\'') {
                int start = i++;
                while (i < n) {
                    char ch = body.charAt(i++);
                    if (ch == '\\' && i < n) i++;
                    else if (ch == c) break;
                }
                out.append(body, start, i);
                continue;
            }
            // Token pasting ##
            if (c == '#' && i + 1 < n && body.charAt(i + 1) == '#') {
                // Trim trailing whitespace from out
                while (out.length() > 0 && (out.charAt(out.length() - 1) == ' ' || out.charAt(out.length() - 1) == '\t')) {
                    out.setLength(out.length() - 1);
                }
                i += 2;
                while (i < n && (body.charAt(i) == ' ' || body.charAt(i) == '\t')) i++;
                if (i < n && isIdentStart(body.charAt(i))) {
                    int s = i++;
                    while (i < n && isIdentPart(body.charAt(i))) i++;
                    String id = body.substring(s, i);
                    out.append(rawMap.getOrDefault(id, id));
                }
                continue;
            }
            // Stringification #param
            if (c == '#') {
                int j = i + 1;
                while (j < n && (body.charAt(j) == ' ' || body.charAt(j) == '\t')) j++;
                if (j < n && isIdentStart(body.charAt(j))) {
                    int s = j++;
                    while (j < n && isIdentPart(body.charAt(j))) j++;
                    String id = body.substring(s, j);
                    if (rawMap.containsKey(id)) {
                        String val = rawMap.get(id).replace("\\", "\\\\").replace("\"", "\\\"");
                        out.append('"').append(val).append('"');
                        i = j;
                        continue;
                    }
                }
                out.append(c);
                i++;
                continue;
            }
            if (isIdentStart(c)) {
                int s = i++;
                while (i < n && isIdentPart(body.charAt(i))) i++;
                String id = body.substring(s, i);
                // Check if followed by ##
                int peek = i;
                while (peek < n && (body.charAt(peek) == ' ' || body.charAt(peek) == '\t')) peek++;
                boolean beforePaste = peek + 1 < n && body.charAt(peek) == '#' && body.charAt(peek + 1) == '#';
                if (beforePaste) {
                    out.append(rawMap.getOrDefault(id, id));
                } else {
                    out.append(expMap.getOrDefault(id, id));
                }
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    // ---- #if constant expression evaluator ----

    private long evalIfExpr(String expr, SourceLocation loc) {
        // First handle defined(X) / defined X before macro expansion
        StringBuilder sb = new StringBuilder();
        int i = 0;
        int n = expr.length();
        while (i < n) {
            if (isIdentStart(expr.charAt(i))) {
                int s = i++;
                while (i < n && isIdentPart(expr.charAt(i))) i++;
                String id = expr.substring(s, i);
                if (id.equals("defined")) {
                    while (i < n && Character.isWhitespace(expr.charAt(i))) i++;
                    boolean paren = false;
                    if (i < n && expr.charAt(i) == '(') {
                        paren = true;
                        i++;
                        while (i < n && Character.isWhitespace(expr.charAt(i))) i++;
                    }
                    int ms = i;
                    while (i < n && isIdentPart(expr.charAt(i))) i++;
                    String macroName = expr.substring(ms, i);
                    if (paren) {
                        while (i < n && Character.isWhitespace(expr.charAt(i))) i++;
                        if (i < n && expr.charAt(i) == ')') i++;
                    }
                    sb.append(macros.containsKey(macroName) ? "1" : "0");
                } else {
                    sb.append(id);
                }
            } else {
                sb.append(expr.charAt(i++));
            }
        }
        String expanded = expandLine(sb.toString(), loc.getFile(), loc.getLine(), new HashSet<>());
        List<Token> tokens = new Lexer(expanded, loc.getFile()).tokenize();
        return new IfExprParser(tokens, loc).parse();
    }

    private static final class IfExprParser {
        private final List<Token> tokens;
        private final SourceLocation loc;
        private int pos = 0;

        IfExprParser(List<Token> tokens, SourceLocation loc) {
            this.tokens = tokens;
            this.loc = loc;
        }

        private Token peek() {
            return tokens.get(pos);
        }

        private Token advance() {
            return tokens.get(pos++);
        }

        private boolean match(TokenType t) {
            if (peek().getType() == t) {
                pos++;
                return true;
            }
            return false;
        }

        long parse() {
            return parseConditional();
        }

        private long parseConditional() {
            long c = parseLogicalOr();
            if (match(TokenType.QUESTION)) {
                long t = parseConditional();
                if (!match(TokenType.COLON)) throw new CompileException(loc, "expected ':' in #if ternary");
                long f = parseConditional();
                return c != 0 ? t : f;
            }
            return c;
        }

        private long parseLogicalOr() {
            long v = parseLogicalAnd();
            while (match(TokenType.PIPE_PIPE)) {
                long r = parseLogicalAnd();
                v = (v != 0 || r != 0) ? 1 : 0;
            }
            return v;
        }

        private long parseLogicalAnd() {
            long v = parseBitOr();
            while (match(TokenType.AMP_AMP)) {
                long r = parseBitOr();
                v = (v != 0 && r != 0) ? 1 : 0;
            }
            return v;
        }

        private long parseBitOr() {
            long v = parseBitXor();
            while (match(TokenType.PIPE)) v |= parseBitXor();
            return v;
        }

        private long parseBitXor() {
            long v = parseBitAnd();
            while (match(TokenType.CARET)) v ^= parseBitAnd();
            return v;
        }

        private long parseBitAnd() {
            long v = parseEquality();
            while (match(TokenType.AMP)) v &= parseEquality();
            return v;
        }

        private long parseEquality() {
            long v = parseRelational();
            while (true) {
                if (match(TokenType.EQ)) v = (v == parseRelational()) ? 1 : 0;
                else if (match(TokenType.NE)) v = (v != parseRelational()) ? 1 : 0;
                else return v;
            }
        }

        private long parseRelational() {
            long v = parseShift();
            while (true) {
                if (match(TokenType.LT)) v = (v < parseShift()) ? 1 : 0;
                else if (match(TokenType.LE)) v = (v <= parseShift()) ? 1 : 0;
                else if (match(TokenType.GT)) v = (v > parseShift()) ? 1 : 0;
                else if (match(TokenType.GE)) v = (v >= parseShift()) ? 1 : 0;
                else return v;
            }
        }

        private long parseShift() {
            long v = parseAdditive();
            while (true) {
                if (match(TokenType.SHL)) v <<= parseAdditive();
                else if (match(TokenType.SHR)) v >>= parseAdditive();
                else return v;
            }
        }

        private long parseAdditive() {
            long v = parseMultiplicative();
            while (true) {
                if (match(TokenType.PLUS)) v += parseMultiplicative();
                else if (match(TokenType.MINUS)) v -= parseMultiplicative();
                else return v;
            }
        }

        private long parseMultiplicative() {
            long v = parseUnary();
            while (true) {
                if (match(TokenType.STAR)) v *= parseUnary();
                else if (match(TokenType.SLASH)) {
                    long r = parseUnary();
                    if (r == 0) throw new CompileException(loc, "division by zero in #if");
                    v /= r;
                } else if (match(TokenType.PERCENT)) {
                    long r = parseUnary();
                    if (r == 0) throw new CompileException(loc, "modulo by zero in #if");
                    v %= r;
                } else return v;
            }
        }

        private long parseUnary() {
            if (match(TokenType.PLUS)) return parseUnary();
            if (match(TokenType.MINUS)) return -parseUnary();
            if (match(TokenType.TILDE)) return ~parseUnary();
            if (match(TokenType.BANG)) return parseUnary() == 0 ? 1 : 0;
            return parsePrimary();
        }

        private long parsePrimary() {
            Token t = peek();
            if (match(TokenType.INT_LITERAL) || match(TokenType.CHAR_LITERAL)) {
                return t.getIntValue();
            }
            if (match(TokenType.IDENT)) {
                return 0L; // Undefined identifiers evaluate to 0 in C11 #if
            }
            if (match(TokenType.LPAREN)) {
                long v = parseConditional();
                if (!match(TokenType.RPAREN)) throw new CompileException(loc, "expected ')' in #if");
                return v;
            }
            throw new CompileException(loc, "unexpected token in #if expression: " + t.getText());
        }
    }

    // ---- Line splicing & comment stripping ----

    private static String spliceAndStripComments(String src) {
        // Normalize CRLF -> LF
        String norm = src.replace("\r\n", "\n").replace("\r", "\n");
        // Line splicing: backslash immediately followed by newline
        StringBuilder spliced = new StringBuilder(norm.length());
        for (int i = 0; i < norm.length(); i++) {
            if (norm.charAt(i) == '\\' && i + 1 < norm.length() && norm.charAt(i + 1) == '\n') {
                i++; // skip both
            } else {
                spliced.append(norm.charAt(i));
            }
        }

        String s = spliced.toString();
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        int n = s.length();
        while (i < n) {
            char c = s.charAt(i);
            if (c == '"' || c == '\'') {
                out.append(c);
                i++;
                while (i < n) {
                    char ch = s.charAt(i++);
                    out.append(ch);
                    if (ch == '\\' && i < n) {
                        out.append(s.charAt(i++));
                    } else if (ch == c) {
                        break;
                    }
                }
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && s.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < n && s.charAt(i + 1) == '*') {
                i += 2;
                out.append(' ');
                while (i + 1 < n && !(s.charAt(i) == '*' && s.charAt(i + 1) == '/')) {
                    if (s.charAt(i) == '\n') out.append('\n');
                    i++;
                }
                i += 2;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static String firstWord(String s) {
        int i = 0;
        while (i < s.length() && isIdentPart(s.charAt(i))) i++;
        return s.substring(0, i);
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || (c >= '0' && c <= '9');
    }
}
