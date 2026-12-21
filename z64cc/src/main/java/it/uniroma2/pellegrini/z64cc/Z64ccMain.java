/**
 * SPDX-FileCopyrightText: 2015-2026 Alessandro Pellegrini <a.pellegrini@ing.uniroma2.it>
 * SPDX-License-Identifier: GPL-3.0-only
 */
package it.uniroma2.pellegrini.z64cc;

import it.uniroma2.pellegrini.z64cc.backend.*;
import it.uniroma2.pellegrini.z64cc.frontend.*;
import it.uniroma2.pellegrini.z64cc.frontend.ast.Decl;
import it.uniroma2.pellegrini.z64cc.sema.SemanticAnalyzer;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * CLI driver for z64cc: C11-to-z64 assembly compiler, object writer, and linker.
 */
public class Z64ccMain {

    public static final class Options {
        public final List<Path> inputs = new ArrayList<>();
        public final List<Path> includePaths = new ArrayList<>();
        public final List<Path> libraryPaths = new ArrayList<>();
        public final List<String> libraries = new ArrayList<>();
        public final Map<String, String> defines = new LinkedHashMap<>();
        public Path outputPath = null;
        public boolean emitAsmOnly = false;     // -S
        public boolean compileObjOnly = false;  // -c
        public boolean createArchive = false;   // --ar
        public boolean freestanding = false;    // -ffreestanding
        public boolean emitStartStub = true;    // disabled by -nostartfiles / --no-start
        public boolean verboseAsm = false;      // -fverbose-asm
        public boolean dumpAst = false;         // --dump-ast
        public long orgAddress = 0x800L;        // --org <addr>
    }

    public static void main(String[] args) {
        int code = run(args);
        if (code != 0) {
            System.exit(code);
        }
    }

    public static int run(String[] args) {
        if (args == null || args.length == 0) {
            printUsage();
            return 1;
        }
        try {
            Options opts = parseArgs(args);
            if (opts == null) return 0; // --help
            execute(opts);
            return 0;
        } catch (CompileException e) {
            System.err.println(e.getMessage());
            return 1;
        } catch (Exception e) {
            System.err.println("z64cc: " + e.getMessage());
            return 1;
        }
    }

    private static Options parseArgs(String[] args) {
        Options opts = new Options();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            if (a.equals("-h") || a.equals("--help")) {
                printUsage();
                return null;
            } else if (a.equals("-S")) {
                opts.emitAsmOnly = true;
            } else if (a.equals("-c")) {
                opts.compileObjOnly = true;
            } else if (a.equals("--ar")) {
                opts.createArchive = true;
            } else if (a.equals("-ffreestanding")) {
                opts.freestanding = true;
            } else if (a.equals("-nostartfiles") || a.equals("--no-start")) {
                opts.emitStartStub = false;
            } else if (a.equals("-fverbose-asm")) {
                opts.verboseAsm = true;
            } else if (a.equals("--dump-ast")) {
                opts.dumpAst = true;
            } else if (a.equals("-o") && i + 1 < args.length) {
                opts.outputPath = Paths.get(args[++i]);
            } else if (a.equals("--org") && i + 1 < args.length) {
                opts.orgAddress = Long.decode(args[++i]);
            } else if (a.equals("-I") && i + 1 < args.length) {
                opts.includePaths.add(Paths.get(args[++i]));
            } else if (a.startsWith("-I") && a.length() > 2) {
                opts.includePaths.add(Paths.get(a.substring(2)));
            } else if (a.equals("-L") && i + 1 < args.length) {
                opts.libraryPaths.add(Paths.get(args[++i]));
            } else if (a.startsWith("-L") && a.length() > 2) {
                opts.libraryPaths.add(Paths.get(a.substring(2)));
            } else if (a.equals("-l") && i + 1 < args.length) {
                opts.libraries.add(args[++i]);
            } else if (a.startsWith("-l") && a.length() > 2) {
                opts.libraries.add(a.substring(2));
            } else if (a.equals("-D") && i + 1 < args.length) {
                parseDefine(args[++i], opts.defines);
            } else if (a.startsWith("-D") && a.length() > 2) {
                parseDefine(a.substring(2), opts.defines);
            } else if (a.startsWith("-")) {
                throw new CompileException("unknown option: " + a);
            } else {
                opts.inputs.add(Paths.get(a));
            }
        }
        if (opts.inputs.isEmpty()) {
            throw new CompileException("no input files");
        }
        return opts;
    }

    private static void parseDefine(String def, Map<String, String> map) {
        int eq = def.indexOf('=');
        if (eq >= 0) {
            map.put(def.substring(0, eq), def.substring(eq + 1));
        } else {
            map.put(def, "1");
        }
    }

    public static void execute(Options opts) throws IOException {
        if (opts.emitAsmOnly) {
            if (opts.inputs.size() != 1) {
                throw new CompileException("-S currently accepts a single .c input file");
            }
            Path in = opts.inputs.get(0);
            CompiledUnit cu = compileFileToAsm(in, opts, 0);
            if (opts.dumpAst) dumpAst(cu.tu);
            Path out = opts.outputPath != null ? opts.outputPath : replaceExt(in, ".asm");
            Files.write(out, cu.asmSource.getBytes(StandardCharsets.UTF_8));
            return;
        }

        if (opts.compileObjOnly) {
            if (opts.inputs.size() != 1) {
                throw new CompileException("-c accepts a single .c input file");
            }
            Path in = opts.inputs.get(0);
            CompiledUnit cu = compileFileToAsm(in, opts, 0);
            if (opts.dumpAst) dumpAst(cu.tu);
            Z64BinaryFormat.ObjectFile obj = Z64ObjectWriter.assembleToObject(cu.asmSource, cu.globalSymbols);
            Path out = opts.outputPath != null ? opts.outputPath : replaceExt(in, ".z64o");
            try (OutputStream os = Files.newOutputStream(out)) {
                Z64BinaryFormat.writeObject(obj, os);
            }
            return;
        }

        if (opts.createArchive) {
            List<Z64Archive.Member> members = new ArrayList<>();
            int tuIdx = 0;
            for (Path in : opts.inputs) {
                Z64BinaryFormat.ObjectFile obj;
                if (in.toString().endsWith(".z64o")) {
                    try (InputStream is = Files.newInputStream(in)) {
                        obj = Z64BinaryFormat.readObject(is);
                    }
                } else {
                    CompiledUnit cu = compileFileToAsm(in, opts, tuIdx++);
                    obj = Z64ObjectWriter.assembleToObject(cu.asmSource, cu.globalSymbols);
                }
                members.add(new Z64Archive.Member(in.getFileName().toString(), obj));
            }
            Path out = opts.outputPath != null ? opts.outputPath : Paths.get("libout.z64a");
            try (OutputStream os = Files.newOutputStream(out)) {
                Z64Archive.write(new Z64Archive(members), os);
            }
            return;
        }

        // Single .c file with no archives -> direct ET_EXEC via z64sim Assembler
        if (opts.inputs.size() == 1 && opts.inputs.get(0).toString().endsWith(".c") && opts.libraries.isEmpty()) {
            Path in = opts.inputs.get(0);
            CompiledUnit cu = compileFileToAsm(in, opts, 0);
            if (opts.dumpAst) dumpAst(cu.tu);
            Z64BinaryFormat.ExecFile exec = Z64ObjectWriter.assembleToExec(cu.asmSource, opts.orgAddress);
            Path out = opts.outputPath != null ? opts.outputPath : replaceExt(in, ".z64");
            try (OutputStream os = Files.newOutputStream(out)) {
                Z64BinaryFormat.writeExec(exec, os);
            }
            return;
        }

        // Multiple inputs (.c, .z64o, .z64a) and/or -l<lib> -> compile and link via Z64Linker
        List<Z64BinaryFormat.ObjectFile> objects = new ArrayList<>();
        List<Z64Archive> archives = new ArrayList<>();
        int tuIdx = 0;
        for (Path in : opts.inputs) {
            String name = in.toString();
            if (name.endsWith(".z64a")) {
                try (InputStream is = Files.newInputStream(in)) {
                    archives.add(Z64Archive.read(is));
                }
            } else if (name.endsWith(".z64o")) {
                try (InputStream is = Files.newInputStream(in)) {
                    objects.add(Z64BinaryFormat.readObject(is));
                }
            } else {
                CompiledUnit cu = compileFileToAsm(in, opts, tuIdx++);
                if (opts.dumpAst) dumpAst(cu.tu);
                objects.add(Z64ObjectWriter.assembleToObject(cu.asmSource, cu.globalSymbols));
            }
        }
        for (String lib : opts.libraries) {
            Path resolved = resolveLibrary(lib, opts.libraryPaths);
            try (InputStream is = Files.newInputStream(resolved)) {
                archives.add(Z64Archive.read(is));
            }
        }
        Z64BinaryFormat.ExecFile exec = Z64Linker.link(objects, archives, opts.orgAddress);
        Path out = opts.outputPath != null ? opts.outputPath : Paths.get("a.z64");
        try (OutputStream os = Files.newOutputStream(out)) {
            Z64BinaryFormat.writeExec(exec, os);
        }
    }

    private static Path resolveLibrary(String libName, List<Path> searchDirs) {
        String fileName = "lib" + libName + ".z64a";
        for (Path dir : searchDirs) {
            Path p = dir.resolve(fileName);
            if (Files.isRegularFile(p)) return p;
        }
        Path cwd = Paths.get(fileName);
        if (Files.isRegularFile(cwd)) return cwd;
        throw new CompileException("library not found: -l" + libName + " (expected " + fileName + ")");
    }

    public static final class CompiledUnit {
        public final Decl.TranslationUnit tu;
        public final String asmSource;
        public final Set<String> globalSymbols;

        public CompiledUnit(Decl.TranslationUnit tu, String asmSource, Set<String> globalSymbols) {
            this.tu = tu;
            this.asmSource = asmSource;
            this.globalSymbols = globalSymbols;
        }
    }

    public static CompiledUnit compileFileToAsm(Path path, Options opts, int tuIndex) throws IOException {
        String source = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        return compileSourceToAsm(source, path.toString(), path.getParent(), opts, tuIndex);
    }

    public static CompiledUnit compileSourceToAsm(String source, String fileName, Path baseDir,
                                                  Options opts, int tuIndex) {
        Preprocessor pp = new Preprocessor(opts.includePaths, opts.defines);
        String preprocessed = pp.process(source, fileName, baseDir);
        Lexer lexer = new Lexer(preprocessed, fileName);
        List<Token> tokens = lexer.tokenize();
        Parser parser = new Parser(tokens, fileName);
        Decl.TranslationUnit tu = parser.parseTranslationUnit();
        SemanticAnalyzer sema = new SemanticAnalyzer();
        sema.analyze(tu);
        CodeGenerator codegen = new CodeGenerator(sema, opts.orgAddress, opts.emitStartStub,
                opts.verboseAsm, tuIndex);
        AsmBuilder asm = codegen.generate(tu);

        Set<String> globals = new LinkedHashSet<>();
        for (Decl d : tu.declarations) {
            if (d instanceof Decl.Function) {
                Decl.Function fn = (Decl.Function) d;
                if (fn.body != null && !fn.isStatic && fn.symbol != null && fn.symbol.asmLabel != null) {
                    globals.add(fn.symbol.asmLabel);
                }
            } else if (d instanceof Decl.Var) {
                Decl.Var v = (Decl.Var) d;
                if (!v.isStatic && !v.isExtern && v.symbol != null && v.symbol.asmLabel != null) {
                    globals.add(v.symbol.asmLabel);
                }
            }
        }
        return new CompiledUnit(tu, asm.build(), globals);
    }

    private static Path replaceExt(Path p, String newExt) {
        String s = p.toString();
        int dot = s.lastIndexOf('.');
        return Paths.get((dot > 0 ? s.substring(0, dot) : s) + newExt);
    }

    private static void dumpAst(Decl.TranslationUnit tu) {
        System.out.println("=== AST: " + tu.fileName + " ===");
        for (Decl d : tu.declarations) {
            if (d instanceof Decl.Function) {
                Decl.Function fn = (Decl.Function) d;
                System.out.println("  Function " + fn.name + " : " + fn.resolvedType
                        + (fn.interruptVector != null ? " [ISR " + fn.interruptVector + "]" : "")
                        + (fn.body == null ? " (prototype)" : " (frame=" + fn.frameSize + "B)"));
            } else if (d instanceof Decl.Var) {
                Decl.Var v = (Decl.Var) d;
                System.out.println("  Var " + v.name + " : " + (v.symbol != null ? v.symbol.type : "?"));
            }
        }
    }

    private static void printUsage() {
        System.out.println("z64cc — C11 Compiler & Linker for the z64 Architecture");
        System.out.println("Usage:");
        System.out.println("  java -jar z64cc.jar [options] <input.c | input.z64o ...>");
        System.out.println();
        System.out.println("Options:");
        System.out.println("  -S                  Emit z64 assembly (.asm) only (for z64sim)");
        System.out.println("  -c                  Compile to relocatable object file (.z64o)");
        System.out.println("  --ar                Package .z64o/.c inputs into a static archive (.z64a)");
        System.out.println("  -o <file>           Write output to <file>");
        System.out.println("  --org <addr>        Set .org / load_address (default: 0x800)");
        System.out.println("  -nostartfiles       Omit __start trampoline (alias: --no-start)");
        System.out.println("  -ffreestanding      Freestanding mode (no hosted runtime assumptions)");
        System.out.println("  -I <dir>            Add include search directory");
        System.out.println("  -L <dir>            Add library search directory");
        System.out.println("  -l <name>           Link against lib<name>.z64a (selective linking)");
        System.out.println("  -D <NAME[=VAL]>     Define preprocessor macro");
        System.out.println("  -fverbose-asm       Include source-level comments in generated assembly");
        System.out.println("  --dump-ast          Print top-level AST summary");
    }
}
