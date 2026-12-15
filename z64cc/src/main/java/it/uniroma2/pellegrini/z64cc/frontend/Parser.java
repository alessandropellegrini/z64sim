/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc.frontend;

import it.uniroma2.pellegrini.z64cc.frontend.ast.*;
import it.uniroma2.pellegrini.z64cc.sema.Type;

import java.util.*;

/**
 * Hand-written recursive-descent C11 parser with scoped typedef tracking.
 */
public class Parser {
    private final List<Token> tokens;
    private final String fileName;
    private int pos = 0;

    // Scoped typedef name table (needed to disambiguate C casts, declarations, sizeof(T))
    private final Deque<Set<String>> typedefScopes = new ArrayDeque<>();

    public Parser(List<Token> tokens, String fileName) {
        this.tokens = tokens;
        this.fileName = fileName;
        typedefScopes.push(new HashSet<>());
    }

    private void pushScope() {
        typedefScopes.push(new HashSet<>());
    }

    private void popScope() {
        typedefScopes.pop();
    }

    private void registerTypedef(String name) {
        typedefScopes.peek().add(name);
    }

    private void shadowIdentifier(String name) {
        // If a local variable shadows a typedef in an inner scope, remove from current scope
        typedefScopes.peek().remove(name);
    }

    private boolean isTypedefName(String name) {
        for (Set<String> s : typedefScopes) {
            if (s.contains(name)) return true;
        }
        return false;
    }

    private Token peek() {
        return tokens.get(pos);
    }

    private Token peek(int offset) {
        int idx = pos + offset;
        return idx < tokens.size() ? tokens.get(idx) : tokens.get(tokens.size() - 1);
    }

    private Token advance() {
        return tokens.get(pos++);
    }

    private boolean check(TokenType t) {
        return peek().getType() == t;
    }

    private boolean match(TokenType t) {
        if (check(t)) {
            pos++;
            return true;
        }
        return false;
    }

    private Token expect(TokenType t, String msg) {
        if (check(t)) return advance();
        throw new CompileException(peek().getLocation(), "expected " + msg + ", found '" + peek().getText() + "'");
    }

    // ---- Entry point ----

    public Decl.TranslationUnit parseTranslationUnit() {
        List<Decl> decls = new ArrayList<>();
        while (!check(TokenType.EOF)) {
            if (match(TokenType.SEMI)) continue;
            if (check(TokenType.KW_STATIC_ASSERT)) {
                decls.add(parseStaticAssert());
                continue;
            }
            parseExternalDeclaration(decls);
        }
        return new Decl.TranslationUnit(fileName, decls);
    }

    private Decl.StaticAssert parseStaticAssert() {
        SourceLocation loc = expect(TokenType.KW_STATIC_ASSERT, "_Static_assert").getLocation();
        expect(TokenType.LPAREN, "'('");
        Expr cond = parseAssignmentExpr();
        String msg = "";
        if (match(TokenType.COMMA)) {
            Token str = expect(TokenType.STRING_LITERAL, "string literal");
            msg = new String(str.getStringBytes());
        }
        expect(TokenType.RPAREN, "')'");
        expect(TokenType.SEMI, "';'");
        return new Decl.StaticAssert(loc, cond, msg);
    }

    // ---- Declaration Specifiers ----

    private static final class DeclSpecs {
        TypeNode baseType;
        boolean isTypedef;
        boolean isStatic;
        boolean isExtern;
        boolean isInline;
        boolean isThreadLocal;
        int explicitAlign;
        Integer interruptVector;
    }

    private boolean isStartOfDeclaration() {
        TokenType t = peek().getType();
        switch (t) {
            case KW_VOID: case KW_BOOL: case KW_CHAR: case KW_SHORT: case KW_INT: case KW_LONG:
            case KW_SIGNED: case KW_UNSIGNED: case KW_FLOAT: case KW_DOUBLE:
            case KW_STRUCT: case KW_UNION: case KW_ENUM:
            case KW_TYPEDEF: case KW_EXTERN: case KW_STATIC: case KW_AUTO: case KW_REGISTER:
            case KW_INLINE: case KW_NORETURN: case KW_THREAD_LOCAL:
            case KW_CONST: case KW_VOLATILE: case KW_RESTRICT: case KW_ATOMIC:
            case KW_ALIGNAS: case KW_STATIC_ASSERT: case KW_ATTRIBUTE:
                return true;
            case IDENT:
                // Typedef name, unless followed by ':' (which is a goto label!)
                return isTypedefName(peek().getText()) && peek(1).getType() != TokenType.COLON;
            default:
                return false;
        }
    }

    private boolean isStartOfTypeName() {
        TokenType t = peek().getType();
        switch (t) {
            case KW_VOID: case KW_BOOL: case KW_CHAR: case KW_SHORT: case KW_INT: case KW_LONG:
            case KW_SIGNED: case KW_UNSIGNED: case KW_FLOAT: case KW_DOUBLE:
            case KW_STRUCT: case KW_UNION: case KW_ENUM:
            case KW_CONST: case KW_VOLATILE: case KW_RESTRICT: case KW_ATOMIC:
                return true;
            case IDENT:
                return isTypedefName(peek().getText());
            default:
                return false;
        }
    }

    private static final class AttrInfo {
        Integer interruptVector;
        boolean packed;
    }

    private AttrInfo parseAttributes(AttrInfo existing) {
        AttrInfo info = existing != null ? existing : new AttrInfo();
        while (match(TokenType.KW_ATTRIBUTE)) {
            expect(TokenType.LPAREN, "'('");
            expect(TokenType.LPAREN, "'('");
            while (!check(TokenType.RPAREN) && !check(TokenType.EOF)) {
                Token attr = expect(TokenType.IDENT, "attribute name");
                String aname = attr.getText();
                if (aname.equals("interrupt") || aname.equals("__interrupt__")) {
                    expect(TokenType.LPAREN, "'('");
                    Token num = expect(TokenType.INT_LITERAL, "interrupt vector number");
                    info.interruptVector = (int) num.getIntValue();
                    expect(TokenType.RPAREN, "')'");
                } else if (aname.equals("packed") || aname.equals("__packed__")) {
                    info.packed = true;
                } else if (match(TokenType.LPAREN)) {
                    int depth = 1;
                    while (depth > 0 && !check(TokenType.EOF)) {
                        if (match(TokenType.LPAREN)) depth++;
                        else if (match(TokenType.RPAREN)) depth--;
                        else advance();
                    }
                }
                match(TokenType.COMMA);
            }
            expect(TokenType.RPAREN, "')'");
            expect(TokenType.RPAREN, "')'");
        }
        return info;
    }

    private DeclSpecs parseDeclSpecs(boolean allowStorageClass) {
        DeclSpecs specs = new DeclSpecs();
        SourceLocation loc = peek().getLocation();

        boolean sawVoid = false, sawBool = false, sawChar = false, sawShort = false, sawInt = false;
        int longCount = 0;
        boolean sawSigned = false, sawUnsigned = false;
        TypeNode explicitType = null;

        while (true) {
            Token tok = peek();
            TokenType t = tok.getType();
            if (t == TokenType.KW_FLOAT || t == TokenType.KW_DOUBLE) {
                throw new CompileException(tok.getLocation(), "floating-point types are not supported (z64 has no FPU)");
            } else if (t == TokenType.KW_ATTRIBUTE) {
                AttrInfo ai = parseAttributes(null);
                if (ai.interruptVector != null) specs.interruptVector = ai.interruptVector;
                if (ai.packed && explicitType instanceof TypeNode.StructOrUnion) {
                    TypeNode.StructOrUnion su = (TypeNode.StructOrUnion) explicitType;
                    explicitType = new TypeNode.StructOrUnion(su.location, su.isUnion, su.tag, su.fields, true);
                }
            } else if (t == TokenType.KW_TYPEDEF && allowStorageClass) {
                advance(); specs.isTypedef = true;
            } else if (t == TokenType.KW_STATIC && allowStorageClass) {
                advance(); specs.isStatic = true;
            } else if (t == TokenType.KW_EXTERN && allowStorageClass) {
                advance(); specs.isExtern = true;
            } else if (t == TokenType.KW_AUTO && allowStorageClass) {
                advance();
            } else if (t == TokenType.KW_REGISTER && allowStorageClass) {
                advance();
            } else if (t == TokenType.KW_INLINE) {
                advance(); specs.isInline = true;
            } else if (t == TokenType.KW_NORETURN) {
                advance();
            } else if (t == TokenType.KW_THREAD_LOCAL) {
                advance(); specs.isThreadLocal = true;
            } else if (t == TokenType.KW_CONST || t == TokenType.KW_VOLATILE || t == TokenType.KW_RESTRICT) {
                advance();
            } else if (t == TokenType.KW_ATOMIC) {
                advance();
                // _Atomic(type-name) specifier vs _Atomic qualifier
                if (match(TokenType.LPAREN)) {
                    explicitType = parseTypeName();
                    expect(TokenType.RPAREN, "')'");
                }
            } else if (t == TokenType.KW_ALIGNAS) {
                advance();
                expect(TokenType.LPAREN, "'('");
                if (isStartOfTypeName()) {
                    TypeNode tn = parseTypeName();
                    // Alignment of primitive types can be evaluated immediately if primitive, else handled later
                    specs.explicitAlign = tn instanceof TypeNode.Primitive ? ((TypeNode.Primitive) tn).type.getAlignment() : 8;
                } else {
                    Expr e = parseAssignmentExpr();
                    if (e instanceof Expr.IntLit) {
                        specs.explicitAlign = (int) ((Expr.IntLit) e).value;
                    } else {
                        specs.explicitAlign = 8;
                    }
                }
                expect(TokenType.RPAREN, "')'");
            } else if (t == TokenType.KW_VOID) {
                advance(); sawVoid = true;
            } else if (t == TokenType.KW_BOOL) {
                advance(); sawBool = true;
            } else if (t == TokenType.KW_CHAR) {
                advance(); sawChar = true;
            } else if (t == TokenType.KW_SHORT) {
                advance(); sawShort = true;
            } else if (t == TokenType.KW_INT) {
                advance(); sawInt = true;
            } else if (t == TokenType.KW_LONG) {
                advance(); longCount++;
            } else if (t == TokenType.KW_SIGNED) {
                advance(); sawSigned = true;
            } else if (t == TokenType.KW_UNSIGNED) {
                advance(); sawUnsigned = true;
            } else if (t == TokenType.KW_STRUCT || t == TokenType.KW_UNION) {
                explicitType = parseStructOrUnion();
            } else if (t == TokenType.KW_ENUM) {
                explicitType = parseEnum();
            } else if (t == TokenType.IDENT && explicitType == null
                    && !sawVoid && !sawBool && !sawChar && !sawShort && !sawInt && longCount == 0
                    && !sawSigned && !sawUnsigned && isTypedefName(tok.getText())) {
                advance();
                explicitType = new TypeNode.TypedefRef(tok.getLocation(), tok.getText());
            } else {
                break;
            }
        }

        if (explicitType != null) {
            specs.baseType = explicitType;
        } else if (sawVoid) {
            specs.baseType = new TypeNode.Primitive(loc, Type.VOID);
        } else if (sawBool) {
            specs.baseType = new TypeNode.Primitive(loc, Type.BOOL);
        } else if (sawChar) {
            specs.baseType = new TypeNode.Primitive(loc, sawUnsigned ? Type.UCHAR : Type.CHAR);
        } else if (sawShort) {
            specs.baseType = new TypeNode.Primitive(loc, sawUnsigned ? Type.USHORT : Type.SHORT);
        } else if (longCount > 0) {
            specs.baseType = new TypeNode.Primitive(loc, sawUnsigned ? Type.ULONG : Type.LONG);
        } else if (sawUnsigned) {
            specs.baseType = new TypeNode.Primitive(loc, Type.UINT);
        } else if (sawSigned || sawInt) {
            specs.baseType = new TypeNode.Primitive(loc, Type.INT);
        } else {
            throw new CompileException(loc, "expected type specifier, found '" + peek().getText() + "'");
        }

        return specs;
    }

    private TypeNode parseStructOrUnion() {
        Token kw = advance();
        boolean isUnion = kw.getType() == TokenType.KW_UNION;
        boolean packed = false;
        if (check(TokenType.KW_ATTRIBUTE)) {
            packed |= parseAttributes(null).packed;
        }
        String tag = null;
        if (check(TokenType.IDENT)) {
            tag = advance().getText();
        }
        if (check(TokenType.KW_ATTRIBUTE)) {
            packed |= parseAttributes(null).packed;
        }
        List<TypeNode.StructField> fields = null;
        if (match(TokenType.LBRACE)) {
            fields = new ArrayList<>();
            while (!check(TokenType.RBRACE) && !check(TokenType.EOF)) {
                if (match(TokenType.SEMI)) continue;
                if (check(TokenType.KW_STATIC_ASSERT)) {
                    parseStaticAssert(); // parsed; validated if needed
                    continue;
                }
                DeclSpecs fSpecs = parseDeclSpecs(false);
                if (match(TokenType.SEMI)) {
                    // Anonymous struct or union member (C11)
                    fields.add(new TypeNode.StructField(fSpecs.baseType.location, null, fSpecs.baseType, fSpecs.explicitAlign));
                    continue;
                }
                do {
                    if (match(TokenType.COLON)) {
                        // Unnamed bitfield (padding or zero-width alignment)
                        Expr bw = parseConditionalExpr();
                        fields.add(new TypeNode.StructField(fSpecs.baseType.location, null, fSpecs.baseType, fSpecs.explicitAlign, bw));
                    } else {
                        DeclaratorResult dr = parseDeclarator(fSpecs.baseType, false);
                        Expr bw = match(TokenType.COLON) ? parseConditionalExpr() : null;
                        fields.add(new TypeNode.StructField(dr.location, dr.name, dr.type, fSpecs.explicitAlign, bw));
                    }
                } while (match(TokenType.COMMA));
                expect(TokenType.SEMI, "';'");
            }
            expect(TokenType.RBRACE, "'}'");
            if (check(TokenType.KW_ATTRIBUTE)) {
                packed |= parseAttributes(null).packed;
            }
        }
        return new TypeNode.StructOrUnion(kw.getLocation(), isUnion, tag, fields, packed);
    }

    private TypeNode parseEnum() {
        Token kw = expect(TokenType.KW_ENUM, "enum");
        String tag = null;
        if (check(TokenType.IDENT)) {
            tag = advance().getText();
        }
        List<TypeNode.Enumerator> list = null;
        if (match(TokenType.LBRACE)) {
            list = new ArrayList<>();
            while (!check(TokenType.RBRACE) && !check(TokenType.EOF)) {
                Token name = expect(TokenType.IDENT, "enumerator name");
                Expr val = null;
                if (match(TokenType.ASSIGN)) {
                    val = parseAssignmentExpr();
                }
                list.add(new TypeNode.Enumerator(name.getLocation(), name.getText(), val));
                if (!match(TokenType.COMMA)) break;
            }
            expect(TokenType.RBRACE, "'}'");
        }
        return new TypeNode.EnumType(kw.getLocation(), tag, list);
    }

    // ---- Declarators ----

    private static final class DeclaratorResult {
        final SourceLocation location;
        final String name;
        final TypeNode type;
        final List<Decl.Param> params; // non-null if outermost is function
        final boolean variadic;

        DeclaratorResult(SourceLocation loc, String name, TypeNode type, List<Decl.Param> params, boolean variadic) {
            this.location = loc;
            this.name = name;
            this.type = type;
            this.params = params;
            this.variadic = variadic;
        }
    }

    private TypeNode parsePointers(TypeNode base) {
        TypeNode t = base;
        while (match(TokenType.STAR)) {
            while (check(TokenType.KW_CONST) || check(TokenType.KW_VOLATILE)
                    || check(TokenType.KW_RESTRICT) || check(TokenType.KW_ATOMIC)) {
                advance();
            }
            t = new TypeNode.Pointer(peek().getLocation(), t);
        }
        return t;
    }

    private DeclaratorResult parseDeclarator(TypeNode baseType, boolean allowAbstract) {
        SourceLocation loc = peek().getLocation();
        TypeNode ptrBase = parsePointers(baseType);

        // Handle grouped declarators like int (*fp)(int, int) or int (*arr)[4]
        if (check(TokenType.LPAREN) && isGroupedDeclarator()) {
            advance(); // '('
            // Placeholder to be replaced once we know the outer suffix type
            TypeNode.Primitive placeholder = new TypeNode.Primitive(loc, Type.VOID);
            DeclaratorResult inner = parseDeclarator(placeholder, allowAbstract);
            expect(TokenType.RPAREN, "')'");
            TypeNode outerType = parseDeclaratorSuffixes(ptrBase);
            TypeNode patched = replacePlaceholder(inner.type, placeholder, outerType);
            return new DeclaratorResult(inner.location, inner.name, patched, inner.params, inner.variadic);
        }

        String name = null;
        SourceLocation nameLoc = loc;
        if (check(TokenType.IDENT)) {
            Token id = advance();
            name = id.getText();
            nameLoc = id.getLocation();
        } else if (!allowAbstract) {
            throw new CompileException(peek().getLocation(), "expected identifier in declarator, found '" + peek().getText() + "'");
        }

        TypeNode fullType = parseDeclaratorSuffixes(ptrBase);
        List<Decl.Param> fnParams = null;
        boolean variadic = false;
        if (fullType instanceof TypeNode.Function) {
            TypeNode.Function fn = (TypeNode.Function) fullType;
            fnParams = fn.params;
            variadic = fn.variadic;
        }
        return new DeclaratorResult(nameLoc, name, fullType, fnParams, variadic);
    }

    private boolean isGroupedDeclarator() {
        // '(' followed by '*', or '(' followed by '(' or an identifier that is NOT a type name (and not ')')
        Token next = peek(1);
        if (next.getType() == TokenType.STAR || next.getType() == TokenType.LPAREN || next.getType() == TokenType.LBRACKET) {
            return true;
        }
        if (next.getType() == TokenType.IDENT && !isTypedefName(next.getText())) {
            return true;
        }
        return false;
    }

    private TypeNode parseDeclaratorSuffixes(TypeNode base) {
        if (match(TokenType.LBRACKET)) {
            Expr len = null;
            if (!check(TokenType.RBRACKET)) {
                len = parseAssignmentExpr();
            }
            expect(TokenType.RBRACKET, "']'");
            TypeNode elem = parseDeclaratorSuffixes(base);
            return new TypeNode.Array(base.location, elem, len);
        }
        if (match(TokenType.LPAREN)) {
            List<Decl.Param> params = new ArrayList<>();
            boolean variadic = false;
            if (!check(TokenType.RPAREN)) {
                if (check(TokenType.KW_VOID) && peek(1).getType() == TokenType.RPAREN) {
                    advance(); // (void)
                } else {
                    do {
                        if (match(TokenType.ELLIPSIS)) {
                            variadic = true;
                            break;
                        }
                        DeclSpecs pSpecs = parseDeclSpecs(false);
                        DeclaratorResult dr = parseDeclarator(pSpecs.baseType, true);
                        params.add(new Decl.Param(dr.location, dr.name, dr.type));
                    } while (match(TokenType.COMMA));
                }
            }
            expect(TokenType.RPAREN, "')'");
            TypeNode ret = parseDeclaratorSuffixes(base);
            return new TypeNode.Function(base.location, ret, params, variadic);
        }
        return base;
    }

    private TypeNode replacePlaceholder(TypeNode node, TypeNode placeholder, TypeNode replacement) {
        if (node == placeholder) return replacement;
        if (node instanceof TypeNode.Pointer) {
            TypeNode.Pointer p = (TypeNode.Pointer) node;
            return new TypeNode.Pointer(p.location, replacePlaceholder(p.base, placeholder, replacement));
        }
        if (node instanceof TypeNode.Array) {
            TypeNode.Array a = (TypeNode.Array) node;
            return new TypeNode.Array(a.location, replacePlaceholder(a.element, placeholder, replacement), a.lengthExpr);
        }
        if (node instanceof TypeNode.Function) {
            TypeNode.Function f = (TypeNode.Function) node;
            return new TypeNode.Function(f.location, replacePlaceholder(f.returnType, placeholder, replacement), f.params, f.variadic);
        }
        return node;
    }

    private TypeNode parseTypeName() {
        DeclSpecs specs = parseDeclSpecs(false);
        DeclaratorResult dr = parseDeclarator(specs.baseType, true);
        return dr.type;
    }

    // ---- External & Local Declarations ----

    private void parseExternalDeclaration(List<Decl> out) {
        DeclSpecs specs = parseDeclSpecs(true);
        if (match(TokenType.SEMI)) {
            if (specs.baseType instanceof TypeNode.StructOrUnion || specs.baseType instanceof TypeNode.EnumType) {
                out.add(new Decl.TagOnly(specs.baseType.location, specs.baseType));
            }
            return;
        }

        DeclaratorResult first = parseDeclarator(specs.baseType, false);
        if (check(TokenType.KW_ATTRIBUTE)) {
            AttrInfo ai = parseAttributes(null);
            if (ai.interruptVector != null) specs.interruptVector = ai.interruptVector;
        }

        // Function definition: declarator followed by '{'
        if (first.type instanceof TypeNode.Function && check(TokenType.LBRACE)) {
            TypeNode.Function fnType = (TypeNode.Function) first.type;
            pushScope();
            for (Decl.Param p : fnType.params) {
                if (p.name != null) shadowIdentifier(p.name);
            }
            Stmt.Block body = parseBlock(false);
            popScope();
            out.add(new Decl.Function(first.location, first.name, fnType.returnType, fnType.params,
                    fnType.variadic, specs.isStatic, specs.isExtern, specs.isInline, specs.interruptVector, body));
            return;
        }

        // Otherwise: one or more declarators separated by ',' ending in ';'
        addDeclFromDeclarator(specs, first, out);
        while (match(TokenType.COMMA)) {
            DeclaratorResult dr = parseDeclarator(specs.baseType, false);
            addDeclFromDeclarator(specs, dr, out);
        }
        expect(TokenType.SEMI, "';'");
    }

    private void addDeclFromDeclarator(DeclSpecs specs, DeclaratorResult dr, List<Decl> out) {
        if (specs.isTypedef) {
            registerTypedef(dr.name);
            out.add(new Decl.Typedef(dr.location, dr.name, dr.type));
            return;
        }
        if (dr.type instanceof TypeNode.Function) {
            TypeNode.Function fnType = (TypeNode.Function) dr.type;
            out.add(new Decl.Function(dr.location, dr.name, fnType.returnType, fnType.params,
                    fnType.variadic, specs.isStatic, specs.isExtern, specs.isInline, specs.interruptVector, null));
            return;
        }
        Decl.Initializer init = null;
        if (match(TokenType.ASSIGN)) {
            init = parseInitializer();
        }
        shadowIdentifier(dr.name);
        out.add(new Decl.Var(dr.location, dr.name, dr.type, init,
                specs.isStatic || specs.isThreadLocal, specs.isExtern, specs.explicitAlign));
    }

    private Decl.Initializer parseInitializer() {
        SourceLocation loc = peek().getLocation();
        if (match(TokenType.LBRACE)) {
            List<Decl.Initializer.ListEntry> entries = new ArrayList<>();
            while (!check(TokenType.RBRACE) && !check(TokenType.EOF)) {
                List<Decl.Initializer.Designator> desigs = new ArrayList<>();
                while (check(TokenType.DOT) || check(TokenType.LBRACKET)) {
                    if (match(TokenType.DOT)) {
                        Token f = expect(TokenType.IDENT, "field name");
                        desigs.add(new Decl.Initializer.Designator(f.getText(), null));
                    } else if (match(TokenType.LBRACKET)) {
                        Expr idx = parseAssignmentExpr();
                        expect(TokenType.RBRACKET, "']'");
                        desigs.add(new Decl.Initializer.Designator(null, idx));
                    }
                }
                if (!desigs.isEmpty()) {
                    expect(TokenType.ASSIGN, "'='");
                }
                Decl.Initializer val = parseInitializer();
                entries.add(new Decl.Initializer.ListEntry(desigs, val));
                if (!match(TokenType.COMMA)) break;
            }
            expect(TokenType.RBRACE, "'}'");
            return new Decl.Initializer.InitList(loc, entries);
        }
        return new Decl.Initializer.ExprInit(loc, parseAssignmentExpr());
    }

    // ---- Statements ----

    private Stmt.Block parseBlock(boolean createScope) {
        SourceLocation loc = expect(TokenType.LBRACE, "'{'").getLocation();
        if (createScope) pushScope();
        List<Stmt> items = new ArrayList<>();
        while (!check(TokenType.RBRACE) && !check(TokenType.EOF)) {
            if (check(TokenType.KW_STATIC_ASSERT)) {
                List<Decl> list = Collections.singletonList(parseStaticAssert());
                items.add(new Stmt.DeclStmt(list.get(0).location, list));
            } else if (isStartOfDeclaration()) {
                SourceLocation dloc = peek().getLocation();
                List<Decl> decls = new ArrayList<>();
                parseLocalDeclaration(decls);
                items.add(new Stmt.DeclStmt(dloc, decls));
            } else {
                items.add(parseStmt());
            }
        }
        expect(TokenType.RBRACE, "'}'");
        if (createScope) popScope();
        return new Stmt.Block(loc, items);
    }

    private void parseLocalDeclaration(List<Decl> out) {
        DeclSpecs specs = parseDeclSpecs(true);
        if (match(TokenType.SEMI)) {
            if (specs.baseType instanceof TypeNode.StructOrUnion || specs.baseType instanceof TypeNode.EnumType) {
                out.add(new Decl.TagOnly(specs.baseType.location, specs.baseType));
            }
            return;
        }
        do {
            DeclaratorResult dr = parseDeclarator(specs.baseType, false);
            addDeclFromDeclarator(specs, dr, out);
        } while (match(TokenType.COMMA));
        expect(TokenType.SEMI, "';'");
    }

    private Stmt parseStmt() {
        SourceLocation loc = peek().getLocation();
        if (check(TokenType.LBRACE)) return parseBlock(true);
        if (match(TokenType.SEMI)) return new Stmt.ExprStmt(loc, null);

        if (match(TokenType.KW_IF)) {
            expect(TokenType.LPAREN, "'('");
            Expr cond = parseExpr();
            expect(TokenType.RPAREN, "')'");
            Stmt thenB = parseStmt();
            Stmt elseB = match(TokenType.KW_ELSE) ? parseStmt() : null;
            return new Stmt.If(loc, cond, thenB, elseB);
        }
        if (match(TokenType.KW_WHILE)) {
            expect(TokenType.LPAREN, "'('");
            Expr cond = parseExpr();
            expect(TokenType.RPAREN, "')'");
            return new Stmt.While(loc, cond, parseStmt());
        }
        if (match(TokenType.KW_DO)) {
            Stmt body = parseStmt();
            expect(TokenType.KW_WHILE, "'while'");
            expect(TokenType.LPAREN, "'('");
            Expr cond = parseExpr();
            expect(TokenType.RPAREN, "')'");
            expect(TokenType.SEMI, "';'");
            return new Stmt.DoWhile(loc, body, cond);
        }
        if (match(TokenType.KW_FOR)) {
            expect(TokenType.LPAREN, "'('");
            pushScope();
            Stmt initStmt = null;
            if (!match(TokenType.SEMI)) {
                if (isStartOfDeclaration()) {
                    SourceLocation dloc = peek().getLocation();
                    List<Decl> decls = new ArrayList<>();
                    parseLocalDeclaration(decls);
                    initStmt = new Stmt.DeclStmt(dloc, decls);
                } else {
                    Expr e = parseExpr();
                    expect(TokenType.SEMI, "';'");
                    initStmt = new Stmt.ExprStmt(e.location, e);
                }
            }
            Expr cond = check(TokenType.SEMI) ? null : parseExpr();
            expect(TokenType.SEMI, "';'");
            Expr post = check(TokenType.RPAREN) ? null : parseExpr();
            expect(TokenType.RPAREN, "')'");
            Stmt body = parseStmt();
            popScope();
            return new Stmt.For(loc, initStmt, cond, post, body);
        }
        if (match(TokenType.KW_SWITCH)) {
            expect(TokenType.LPAREN, "'('");
            Expr e = parseExpr();
            expect(TokenType.RPAREN, "')'");
            return new Stmt.Switch(loc, e, parseStmt());
        }
        if (match(TokenType.KW_CASE)) {
            Expr e = parseConditionalExpr();
            expect(TokenType.COLON, "':'");
            return new Stmt.Case(loc, e, parseStmt());
        }
        if (match(TokenType.KW_DEFAULT)) {
            expect(TokenType.COLON, "':'");
            return new Stmt.Default(loc, parseStmt());
        }
        if (match(TokenType.KW_BREAK)) {
            expect(TokenType.SEMI, "';'");
            return new Stmt.Break(loc);
        }
        if (match(TokenType.KW_CONTINUE)) {
            expect(TokenType.SEMI, "';'");
            return new Stmt.Continue(loc);
        }
        if (match(TokenType.KW_RETURN)) {
            Expr e = check(TokenType.SEMI) ? null : parseExpr();
            expect(TokenType.SEMI, "';'");
            return new Stmt.Return(loc, e);
        }
        if (match(TokenType.KW_GOTO)) {
            Token lbl = expect(TokenType.IDENT, "label name");
            expect(TokenType.SEMI, "';'");
            return new Stmt.Goto(loc, lbl.getText());
        }
        if (check(TokenType.KW_ASM)) {
            return parseInlineAsm();
        }
        // Label statement: ident ':' stmt
        if (check(TokenType.IDENT) && peek(1).getType() == TokenType.COLON) {
            Token lbl = advance();
            advance(); // ':'
            return new Stmt.Label(loc, lbl.getText(), parseStmt());
        }

        Expr e = parseExpr();
        expect(TokenType.SEMI, "';'");
        return new Stmt.ExprStmt(loc, e);
    }

    private Stmt.InlineAsm parseInlineAsm() {
        SourceLocation loc = expect(TokenType.KW_ASM, "'asm'").getLocation();
        boolean isVolatile = match(TokenType.KW_VOLATILE);
        expect(TokenType.LPAREN, "'('");
        Token tmplTok = expect(TokenType.STRING_LITERAL, "assembly template string");
        String template = new String(tmplTok.getStringBytes(), java.nio.charset.StandardCharsets.UTF_8);

        boolean isExtended = false;
        List<Stmt.AsmOperand> outputs = new ArrayList<>();
        List<Stmt.AsmOperand> inputs = new ArrayList<>();
        List<String> clobbers = new ArrayList<>();

        if (match(TokenType.COLON)) {
            isExtended = true;
            parseAsmOperandList(outputs);
            if (match(TokenType.COLON)) {
                parseAsmOperandList(inputs);
                if (match(TokenType.COLON)) {
                    if (!check(TokenType.RPAREN)) {
                        do {
                            Token clob = expect(TokenType.STRING_LITERAL, "clobber register string");
                            clobbers.add(new String(clob.getStringBytes(), java.nio.charset.StandardCharsets.UTF_8));
                        } while (match(TokenType.COMMA));
                    }
                }
            }
        }
        expect(TokenType.RPAREN, "')'");
        expect(TokenType.SEMI, "';'");
        return new Stmt.InlineAsm(loc, template, isVolatile, isExtended, outputs, inputs, clobbers);
    }

    private void parseAsmOperandList(List<Stmt.AsmOperand> out) {
        if (check(TokenType.COLON) || check(TokenType.RPAREN)) {
            return;
        }
        do {
            Token constr = expect(TokenType.STRING_LITERAL, "operand constraint string");
            String cStr = new String(constr.getStringBytes(), java.nio.charset.StandardCharsets.UTF_8);
            expect(TokenType.LPAREN, "'('");
            Expr e = parseExpr();
            expect(TokenType.RPAREN, "')'");
            out.add(new Stmt.AsmOperand(cStr, e));
        } while (match(TokenType.COMMA));
    }

    // ---- Expressions ----

    private Expr parseExpr() {
        Expr left = parseAssignmentExpr();
        while (match(TokenType.COMMA)) {
            Expr right = parseAssignmentExpr();
            left = new Expr.Comma(left.location, left, right);
        }
        return left;
    }

    private Expr parseAssignmentExpr() {
        Expr left = parseConditionalExpr();
        Token t = peek();
        switch (t.getType()) {
            case ASSIGN: case PLUS_ASSIGN: case MINUS_ASSIGN: case STAR_ASSIGN:
            case SLASH_ASSIGN: case PERCENT_ASSIGN: case SHL_ASSIGN: case SHR_ASSIGN:
            case AMP_ASSIGN: case CARET_ASSIGN: case PIPE_ASSIGN:
                advance();
                Expr right = parseAssignmentExpr();
                return new Expr.Assign(t.getLocation(), t.getText(), left, right);
            default:
                return left;
        }
    }

    private Expr parseConditionalExpr() {
        Expr cond = parseLogicalOrExpr();
        if (match(TokenType.QUESTION)) {
            Expr thenE = parseExpr();
            expect(TokenType.COLON, "':'");
            Expr elseE = parseConditionalExpr();
            return new Expr.Ternary(cond.location, cond, thenE, elseE);
        }
        return cond;
    }

    private Expr parseLogicalOrExpr() {
        Expr left = parseLogicalAndExpr();
        while (match(TokenType.PIPE_PIPE)) {
            left = new Expr.Binary(left.location, "||", left, parseLogicalAndExpr());
        }
        return left;
    }

    private Expr parseLogicalAndExpr() {
        Expr left = parseBitOrExpr();
        while (match(TokenType.AMP_AMP)) {
            left = new Expr.Binary(left.location, "&&", left, parseBitOrExpr());
        }
        return left;
    }

    private Expr parseBitOrExpr() {
        Expr left = parseBitXorExpr();
        while (match(TokenType.PIPE)) {
            left = new Expr.Binary(left.location, "|", left, parseBitXorExpr());
        }
        return left;
    }

    private Expr parseBitXorExpr() {
        Expr left = parseBitAndExpr();
        while (match(TokenType.CARET)) {
            left = new Expr.Binary(left.location, "^", left, parseBitAndExpr());
        }
        return left;
    }

    private Expr parseBitAndExpr() {
        Expr left = parseEqualityExpr();
        while (match(TokenType.AMP)) {
            left = new Expr.Binary(left.location, "&", left, parseEqualityExpr());
        }
        return left;
    }

    private Expr parseEqualityExpr() {
        Expr left = parseRelationalExpr();
        while (check(TokenType.EQ) || check(TokenType.NE)) {
            Token op = advance();
            left = new Expr.Binary(op.getLocation(), op.getText(), left, parseRelationalExpr());
        }
        return left;
    }

    private Expr parseRelationalExpr() {
        Expr left = parseShiftExpr();
        while (check(TokenType.LT) || check(TokenType.LE) || check(TokenType.GT) || check(TokenType.GE)) {
            Token op = advance();
            left = new Expr.Binary(op.getLocation(), op.getText(), left, parseShiftExpr());
        }
        return left;
    }

    private Expr parseShiftExpr() {
        Expr left = parseAdditiveExpr();
        while (check(TokenType.SHL) || check(TokenType.SHR)) {
            Token op = advance();
            left = new Expr.Binary(op.getLocation(), op.getText(), left, parseAdditiveExpr());
        }
        return left;
    }

    private Expr parseAdditiveExpr() {
        Expr left = parseMultiplicativeExpr();
        while (check(TokenType.PLUS) || check(TokenType.MINUS)) {
            Token op = advance();
            left = new Expr.Binary(op.getLocation(), op.getText(), left, parseMultiplicativeExpr());
        }
        return left;
    }

    private Expr parseMultiplicativeExpr() {
        Expr left = parseCastExpr();
        while (check(TokenType.STAR) || check(TokenType.SLASH) || check(TokenType.PERCENT)) {
            Token op = advance();
            left = new Expr.Binary(op.getLocation(), op.getText(), left, parseCastExpr());
        }
        return left;
    }

    private Expr parseCastExpr() {
        if (check(TokenType.LPAREN)) {
            int saved = pos;
            advance(); // '('
            if (isStartOfTypeName()) {
                SourceLocation loc = tokens.get(saved).getLocation();
                TypeNode tn = parseTypeName();
                if (match(TokenType.RPAREN)) {
                    // Compound literal (type){ ... }
                    if (check(TokenType.LBRACE)) {
                        Decl.Initializer init = parseInitializer();
                        return parsePostfixTail(new Expr.CompoundLit(loc, tn, init));
                    }
                    return new Expr.Cast(loc, tn, parseCastExpr());
                }
            }
            pos = saved;
        }
        return parseUnaryExpr();
    }

    private Expr parseUnaryExpr() {
        Token t = peek();
        switch (t.getType()) {
            case PLUS_PLUS:
            case MINUS_MINUS:
                advance();
                return new Expr.Unary(t.getLocation(), t.getText(), parseUnaryExpr());
            case AMP:
            case STAR:
            case PLUS:
            case MINUS:
            case TILDE:
            case BANG:
                advance();
                return new Expr.Unary(t.getLocation(), t.getText(), parseCastExpr());
            case KW_SIZEOF: {
                advance();
                if (check(TokenType.LPAREN)) {
                    int saved = pos;
                    advance();
                    if (isStartOfTypeName()) {
                        TypeNode tn = parseTypeName();
                        if (match(TokenType.RPAREN)) {
                            return new Expr.SizeofType(t.getLocation(), tn);
                        }
                    }
                    pos = saved;
                }
                return new Expr.SizeofExpr(t.getLocation(), parseUnaryExpr());
            }
            case KW_ALIGNOF: {
                advance();
                expect(TokenType.LPAREN, "'('");
                TypeNode tn = parseTypeName();
                expect(TokenType.RPAREN, "')'");
                return new Expr.AlignofType(t.getLocation(), tn);
            }
            default:
                return parsePostfixExpr();
        }
    }

    private Expr parsePostfixExpr() {
        Expr expr = parsePrimaryExpr();
        return parsePostfixTail(expr);
    }

    private Expr parsePostfixTail(Expr expr) {
        while (true) {
            Token t = peek();
            if (match(TokenType.LBRACKET)) {
                Expr idx = parseExpr();
                expect(TokenType.RBRACKET, "']'");
                expr = new Expr.Index(t.getLocation(), expr, idx);
            } else if (match(TokenType.LPAREN)) {
                List<Expr> args = new ArrayList<>();
                if (!check(TokenType.RPAREN)) {
                    do {
                        args.add(parseAssignmentExpr());
                    } while (match(TokenType.COMMA));
                }
                expect(TokenType.RPAREN, "')'");
                expr = new Expr.Call(t.getLocation(), expr, args);
            } else if (match(TokenType.DOT)) {
                Token f = expect(TokenType.IDENT, "field name");
                expr = new Expr.Member(t.getLocation(), expr, f.getText(), false);
            } else if (match(TokenType.ARROW)) {
                Token f = expect(TokenType.IDENT, "field name");
                expr = new Expr.Member(t.getLocation(), expr, f.getText(), true);
            } else if (match(TokenType.PLUS_PLUS)) {
                expr = new Expr.PostIncDec(t.getLocation(), "++", expr);
            } else if (match(TokenType.MINUS_MINUS)) {
                expr = new Expr.PostIncDec(t.getLocation(), "--", expr);
            } else {
                break;
            }
        }
        return expr;
    }

    private Expr parsePrimaryExpr() {
        Token t = peek();
        switch (t.getType()) {
            case INT_LITERAL:
                advance();
                return new Expr.IntLit(t.getLocation(), t.getIntValue(), t.isUnsignedLit(), t.isLongLit() || t.isLongLongLit());
            case CHAR_LITERAL:
                advance();
                return new Expr.IntLit(t.getLocation(), t.getIntValue(), false, false);
            case STRING_LITERAL:
                advance();
                return new Expr.StringLit(t.getLocation(), t.getStringBytes());
            case IDENT:
                advance();
                return new Expr.Ident(t.getLocation(), t.getText());
            case LPAREN:
                advance();
                Expr inner = parseExpr();
                expect(TokenType.RPAREN, "')'");
                return inner;
            case KW_GENERIC:
                return parseGenericExpr();
            case KW_BUILTIN_VA_ARG: {
                advance();
                expect(TokenType.LPAREN, "'('");
                Expr ap = parseAssignmentExpr();
                expect(TokenType.COMMA, "','");
                TypeNode tn = parseTypeName();
                expect(TokenType.RPAREN, "')'");
                return new Expr.VaArg(t.getLocation(), ap, tn);
            }
            default:
                throw new CompileException(t.getLocation(), "expected expression, found '" + t.getText() + "'");
        }
    }

    private Expr parseGenericExpr() {
        SourceLocation loc = expect(TokenType.KW_GENERIC, "_Generic").getLocation();
        expect(TokenType.LPAREN, "'('");
        Expr controlling = parseAssignmentExpr();
        expect(TokenType.COMMA, "','");
        List<Expr.GenericAssoc> assocs = new ArrayList<>();
        do {
            TypeNode tn = null;
            if (match(TokenType.KW_DEFAULT)) {
                tn = null;
            } else {
                tn = parseTypeName();
            }
            expect(TokenType.COLON, "':'");
            Expr val = parseAssignmentExpr();
            assocs.add(new Expr.GenericAssoc(tn, val));
        } while (match(TokenType.COMMA));
        expect(TokenType.RPAREN, "')'");
        return new Expr.Generic(loc, controlling, assocs);
    }
}
