/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.frontend;

import java.io.ByteArrayOutputStream;
import java.util.*;

/**
 * C11 Lexical Analyzer.
 */
public class Lexer {
    private static final Map<String, TokenType> KEYWORDS = new HashMap<>();

    static {
        KEYWORDS.put("void", TokenType.KW_VOID);
        KEYWORDS.put("_Bool", TokenType.KW_BOOL);
        KEYWORDS.put("char", TokenType.KW_CHAR);
        KEYWORDS.put("short", TokenType.KW_SHORT);
        KEYWORDS.put("int", TokenType.KW_INT);
        KEYWORDS.put("long", TokenType.KW_LONG);
        KEYWORDS.put("signed", TokenType.KW_SIGNED);
        KEYWORDS.put("unsigned", TokenType.KW_UNSIGNED);
        KEYWORDS.put("float", TokenType.KW_FLOAT);
        KEYWORDS.put("double", TokenType.KW_DOUBLE);
        KEYWORDS.put("struct", TokenType.KW_STRUCT);
        KEYWORDS.put("union", TokenType.KW_UNION);
        KEYWORDS.put("enum", TokenType.KW_ENUM);
        KEYWORDS.put("typedef", TokenType.KW_TYPEDEF);
        KEYWORDS.put("extern", TokenType.KW_EXTERN);
        KEYWORDS.put("static", TokenType.KW_STATIC);
        KEYWORDS.put("auto", TokenType.KW_AUTO);
        KEYWORDS.put("register", TokenType.KW_REGISTER);
        KEYWORDS.put("inline", TokenType.KW_INLINE);
        KEYWORDS.put("_Noreturn", TokenType.KW_NORETURN);
        KEYWORDS.put("_Thread_local", TokenType.KW_THREAD_LOCAL);
        KEYWORDS.put("const", TokenType.KW_CONST);
        KEYWORDS.put("volatile", TokenType.KW_VOLATILE);
        KEYWORDS.put("restrict", TokenType.KW_RESTRICT);
        KEYWORDS.put("_Atomic", TokenType.KW_ATOMIC);
        KEYWORDS.put("if", TokenType.KW_IF);
        KEYWORDS.put("else", TokenType.KW_ELSE);
        KEYWORDS.put("switch", TokenType.KW_SWITCH);
        KEYWORDS.put("case", TokenType.KW_CASE);
        KEYWORDS.put("default", TokenType.KW_DEFAULT);
        KEYWORDS.put("while", TokenType.KW_WHILE);
        KEYWORDS.put("do", TokenType.KW_DO);
        KEYWORDS.put("for", TokenType.KW_FOR);
        KEYWORDS.put("goto", TokenType.KW_GOTO);
        KEYWORDS.put("continue", TokenType.KW_CONTINUE);
        KEYWORDS.put("break", TokenType.KW_BREAK);
        KEYWORDS.put("return", TokenType.KW_RETURN);
        KEYWORDS.put("sizeof", TokenType.KW_SIZEOF);
        KEYWORDS.put("_Alignof", TokenType.KW_ALIGNOF);
        KEYWORDS.put("_Alignas", TokenType.KW_ALIGNAS);
        KEYWORDS.put("_Static_assert", TokenType.KW_STATIC_ASSERT);
        KEYWORDS.put("_Generic", TokenType.KW_GENERIC);
        KEYWORDS.put("__attribute__", TokenType.KW_ATTRIBUTE);
        KEYWORDS.put("asm", TokenType.KW_ASM);
        KEYWORDS.put("__asm", TokenType.KW_ASM);
        KEYWORDS.put("__asm__", TokenType.KW_ASM);
        KEYWORDS.put("__volatile__", TokenType.KW_VOLATILE);
        KEYWORDS.put("__builtin_va_arg", TokenType.KW_BUILTIN_VA_ARG);
    }

    private final String src;
    private final String fileName;
    private int pos = 0;
    private int line = 1;
    private int col = 1;

    public Lexer(String src, String fileName) {
        this.src = src;
        this.fileName = fileName;
    }

    public List<Token> tokenize() {
        List<Token> raw = new ArrayList<>();
        while (pos < src.length()) {
            skipWhitespace();
            if (pos >= src.length()) break;

            SourceLocation loc = new SourceLocation(fileName, line, col);
            char c = src.charAt(pos);

            if (isIdentStart(c)) {
                raw.add(readIdent(loc));
            } else if (c >= '0' && c <= '9') {
                raw.add(readNumber(loc));
            } else if (c == '\'') {
                raw.add(readCharLiteral(loc));
            } else if (c == '"') {
                raw.add(readStringLiteral(loc));
            } else {
                raw.add(readPunctuator(loc));
            }
        }
        raw.add(new Token(TokenType.EOF, "", new SourceLocation(fileName, line, col)));

        // Concatenate adjacent string literals (C11 translation phase 6)
        List<Token> merged = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            Token t = raw.get(i);
            if (t.getType() == TokenType.STRING_LITERAL) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                buf.write(t.getStringBytes(), 0, t.getStringBytes().length);
                StringBuilder text = new StringBuilder(t.getText());
                while (i + 1 < raw.size() && raw.get(i + 1).getType() == TokenType.STRING_LITERAL) {
                    i++;
                    Token next = raw.get(i);
                    buf.write(next.getStringBytes(), 0, next.getStringBytes().length);
                    text.append(next.getText());
                }
                merged.add(new Token(TokenType.STRING_LITERAL, text.toString(), t.getLocation(), buf.toByteArray()));
            } else {
                merged.add(t);
            }
        }
        return merged;
    }

    private void skipWhitespace() {
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == ' ' || c == '\t' || c == '\f' || c == '\r') {
                advance();
            } else if (c == '\n') {
                advance();
            } else {
                break;
            }
        }
    }

    private char advance() {
        char c = src.charAt(pos++);
        if (c == '\n') {
            line++;
            col = 1;
        } else {
            col++;
        }
        return c;
    }

    private char peek(int offset) {
        int idx = pos + offset;
        return idx < src.length() ? src.charAt(idx) : '\0';
    }

    private Token readIdent(SourceLocation loc) {
        int start = pos;
        while (pos < src.length() && isIdentPart(src.charAt(pos))) {
            advance();
        }
        String text = src.substring(start, pos);
        TokenType kw = KEYWORDS.get(text);
        return new Token(kw != null ? kw : TokenType.IDENT, text, loc);
    }

    private Token readNumber(SourceLocation loc) {
        int start = pos;
        int radix = 10;
        if (src.charAt(pos) == '0') {
            char next = peek(1);
            if (next == 'x' || next == 'X') {
                radix = 16;
                advance();
                advance();
            } else if (next == 'b' || next == 'B') {
                radix = 2;
                advance();
                advance();
            } else if (next >= '0' && next <= '7') {
                radix = 8;
                advance();
            }
        }
        int digitsStart = pos;
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == '.') {
                throw new CompileException(loc, "floating-point literals are not supported (z64 has no FPU)");
            }
            if (radix == 16 && isHexDigit(c)) advance();
            else if (radix == 10 && c >= '0' && c <= '9') advance();
            else if (radix == 8 && c >= '0' && c <= '7') advance();
            else if (radix == 2 && (c == '0' || c == '1')) advance();
            else if (radix == 10 && (c == 'e' || c == 'E')) {
                throw new CompileException(loc, "floating-point literals are not supported (z64 has no FPU)");
            } else break;
        }
        String digits = src.substring(digitsStart, pos);
        if (digits.isEmpty() && radix == 10) {
            digits = "0";
        }
        if (digits.isEmpty()) {
            throw new CompileException(loc, "invalid integer literal");
        }

        boolean unsignedLit = false;
        boolean longLit = false;
        boolean longLongLit = false;
        while (pos < src.length()) {
            char c = src.charAt(pos);
            if (c == 'u' || c == 'U') {
                unsignedLit = true;
                advance();
            } else if (c == 'l' || c == 'L') {
                if (peek(1) == c) {
                    longLongLit = true;
                    advance();
                    advance();
                } else {
                    longLit = true;
                    advance();
                }
            } else if (c == 'f' || c == 'F') {
                throw new CompileException(loc, "floating-point literals are not supported (z64 has no FPU)");
            } else {
                break;
            }
        }

        long val;
        try {
            val = Long.parseUnsignedLong(digits, radix);
        } catch (NumberFormatException e) {
            throw new CompileException(loc, "integer literal out of 64-bit range: " + src.substring(start, pos));
        }

        return new Token(TokenType.INT_LITERAL, src.substring(start, pos), loc, val, unsignedLit, longLit, longLongLit);
    }

    private Token readCharLiteral(SourceLocation loc) {
        int start = pos;
        advance(); // opening '
        if (pos >= src.length() || src.charAt(pos) == '\'') {
            throw new CompileException(loc, "empty character literal");
        }
        int val = readEscapedByte(loc);
        if (pos >= src.length() || src.charAt(pos) != '\'') {
            throw new CompileException(loc, "unterminated character literal");
        }
        advance(); // closing '
        return new Token(TokenType.CHAR_LITERAL, src.substring(start, pos), loc, val, false, false, false);
    }

    private Token readStringLiteral(SourceLocation loc) {
        int start = pos;
        advance(); // opening "
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (pos < src.length() && src.charAt(pos) != '"') {
            if (src.charAt(pos) == '\n') {
                throw new CompileException(loc, "unterminated string literal");
            }
            out.write(readEscapedByte(loc));
        }
        if (pos >= src.length()) {
            throw new CompileException(loc, "unterminated string literal");
        }
        advance(); // closing "
        return new Token(TokenType.STRING_LITERAL, src.substring(start, pos), loc, out.toByteArray());
    }

    private int readEscapedByte(SourceLocation loc) {
        char c = advance();
        if (c != '\\') {
            return c & 0xFF;
        }
        if (pos >= src.length()) {
            throw new CompileException(loc, "unterminated escape sequence");
        }
        char esc = advance();
        switch (esc) {
            case 'n':  return '\n';
            case 'r':  return '\r';
            case 't':  return '\t';
            case 'b':  return '\b';
            case 'f':  return '\f';
            case 'a':  return 0x07;
            case 'v':  return 0x0B;
            case '\\': return '\\';
            case '\'': return '\'';
            case '"':  return '"';
            case '?':  return '?';
            case 'x': {
                int val = 0;
                int digits = 0;
                while (pos < src.length() && isHexDigit(src.charAt(pos))) {
                    val = (val << 4) | Character.digit(advance(), 16);
                    digits++;
                }
                if (digits == 0) throw new CompileException(loc, "invalid hex escape sequence");
                return val & 0xFF;
            }
            default:
                if (esc >= '0' && esc <= '7') {
                    int val = esc - '0';
                    int digits = 1;
                    while (pos < src.length() && digits < 3 && src.charAt(pos) >= '0' && src.charAt(pos) <= '7') {
                        val = (val << 3) | (advance() - '0');
                        digits++;
                    }
                    return val & 0xFF;
                }
                throw new CompileException(loc, "unknown escape sequence '\\" + esc + "'");
        }
    }

    private Token readPunctuator(SourceLocation loc) {
        char c = advance();
        char n1 = pos < src.length() ? src.charAt(pos) : '\0';
        char n2 = pos + 1 < src.length() ? src.charAt(pos + 1) : '\0';

        switch (c) {
            case '(': return new Token(TokenType.LPAREN, "(", loc);
            case ')': return new Token(TokenType.RPAREN, ")", loc);
            case '[': return new Token(TokenType.LBRACKET, "[", loc);
            case ']': return new Token(TokenType.RBRACKET, "]", loc);
            case '{': return new Token(TokenType.LBRACE, "{", loc);
            case '}': return new Token(TokenType.RBRACE, "}", loc);
            case '~': return new Token(TokenType.TILDE, "~", loc);
            case '?': return new Token(TokenType.QUESTION, "?", loc);
            case ':': return new Token(TokenType.COLON, ":", loc);
            case ';': return new Token(TokenType.SEMI, ";", loc);
            case ',': return new Token(TokenType.COMMA, ",", loc);
            case '.':
                if (n1 == '.' && n2 == '.') { advance(); advance(); return new Token(TokenType.ELLIPSIS, "...", loc); }
                return new Token(TokenType.DOT, ".", loc);
            case '+':
                if (n1 == '+') { advance(); return new Token(TokenType.PLUS_PLUS, "++", loc); }
                if (n1 == '=') { advance(); return new Token(TokenType.PLUS_ASSIGN, "+=", loc); }
                return new Token(TokenType.PLUS, "+", loc);
            case '-':
                if (n1 == '-') { advance(); return new Token(TokenType.MINUS_MINUS, "--", loc); }
                if (n1 == '=') { advance(); return new Token(TokenType.MINUS_ASSIGN, "-=", loc); }
                if (n1 == '>') { advance(); return new Token(TokenType.ARROW, "->", loc); }
                return new Token(TokenType.MINUS, "-", loc);
            case '*':
                if (n1 == '=') { advance(); return new Token(TokenType.STAR_ASSIGN, "*=", loc); }
                return new Token(TokenType.STAR, "*", loc);
            case '/':
                if (n1 == '=') { advance(); return new Token(TokenType.SLASH_ASSIGN, "/=", loc); }
                return new Token(TokenType.SLASH, "/", loc);
            case '%':
                if (n1 == '=') { advance(); return new Token(TokenType.PERCENT_ASSIGN, "%=", loc); }
                return new Token(TokenType.PERCENT, "%", loc);
            case '&':
                if (n1 == '&') { advance(); return new Token(TokenType.AMP_AMP, "&&", loc); }
                if (n1 == '=') { advance(); return new Token(TokenType.AMP_ASSIGN, "&=", loc); }
                return new Token(TokenType.AMP, "&", loc);
            case '|':
                if (n1 == '|') { advance(); return new Token(TokenType.PIPE_PIPE, "||", loc); }
                if (n1 == '=') { advance(); return new Token(TokenType.PIPE_ASSIGN, "|=", loc); }
                return new Token(TokenType.PIPE, "|", loc);
            case '^':
                if (n1 == '=') { advance(); return new Token(TokenType.CARET_ASSIGN, "^=", loc); }
                return new Token(TokenType.CARET, "^", loc);
            case '!':
                if (n1 == '=') { advance(); return new Token(TokenType.NE, "!=", loc); }
                return new Token(TokenType.BANG, "!", loc);
            case '=':
                if (n1 == '=') { advance(); return new Token(TokenType.EQ, "==", loc); }
                return new Token(TokenType.ASSIGN, "=", loc);
            case '<':
                if (n1 == '<') {
                    advance();
                    if (pos < src.length() && src.charAt(pos) == '=') { advance(); return new Token(TokenType.SHL_ASSIGN, "<<=", loc); }
                    return new Token(TokenType.SHL, "<<", loc);
                }
                if (n1 == '=') { advance(); return new Token(TokenType.LE, "<=", loc); }
                return new Token(TokenType.LT, "<", loc);
            case '>':
                if (n1 == '>') {
                    advance();
                    if (pos < src.length() && src.charAt(pos) == '=') { advance(); return new Token(TokenType.SHR_ASSIGN, ">>=", loc); }
                    return new Token(TokenType.SHR, ">>", loc);
                }
                if (n1 == '=') { advance(); return new Token(TokenType.GE, ">=", loc); }
                return new Token(TokenType.GT, ">", loc);
            default:
                throw new CompileException(loc, "unexpected character: '" + c + "'");
        }
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || (c >= '0' && c <= '9');
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }
}
