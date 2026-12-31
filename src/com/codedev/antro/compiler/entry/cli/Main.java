package com.codedev.antro.compiler.entry.cli;

import com.codedev.antro.compiler.backend.codegen.BuildCache;
import com.codedev.antro.compiler.backend.codegen.LlvmIRComposer;
import com.codedev.antro.compiler.backend.codegen.NativeBuilder;

import com.codedev.antro.compiler.frontend.analysis.EffectAnalyzer;
import com.codedev.antro.compiler.frontend.modules.CompilationUnit;
import com.codedev.antro.compiler.frontend.modules.ModuleLoader;
import com.codedev.antro.compiler.frontend.modules.RuntimeLibrary;
import com.codedev.antro.compiler.frontend.typing.BuildMode;
import com.codedev.antro.compiler.frontend.typing.DiagnosticBag;
import com.codedev.antro.compiler.frontend.typing.SemanticModel;
import com.codedev.antro.compiler.frontend.typing.TypeChecker;
import com.codedev.antro.compiler.frontend.typing.TypeDiagnostic;

import com.codedev.antro.compiler.middle.analysis.FlowChecker;
import com.codedev.antro.compiler.middle.lowering.AstLowering;
import com.codedev.antro.compiler.middle.mir.MirModule;
import com.codedev.antro.compiler.middle.mir.MirPrinter;
import com.codedev.antro.compiler.middle.optimize.Optimizer;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.IOException;

import java.nio.file.Files;
import java.nio.file.Path;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * CLI tool that runs the compilation phases.
 */

@Command(name = "antroc", mixinStandardHelpOptions = true, version = "1.0",
        description = "Compiles Antro source files from the CLI.")
public class Main implements Callable<Integer> {

    private static final long COMPILER_STACK_BYTES = 512L * 1024 * 1024;

    @Option(names = {"-z", "--build-mode"}, defaultValue = "dev", description = "The mode that determines which checks `antroc` must ignore or enforce: dev or prod (default: dev).")
    private String buildMode;

    @Option(names = {"-o", "--output"}, description = "Where to put the executable (default: the name of the source file).")
    private Path output;

    @Option(names = {"--emit-ir"}, description = "Stop after writing the LLVM IR (.ll) file.")
    private boolean emitIrOnly;

    @Option(names = {"--emit-mir"}, description = "Print the mid-level IR and stop.")
    private boolean emitMirOnly;

    @Option(names = {"-O", "--optimize"}, negatable = true, description = "Run the optimizer (default: only with --build-mode=prod).")
    private Boolean optimize;

    @Option(names = {"--clang"}, defaultValue = "clang", description = "The clang to build with (default: clang).")
    private String clang;

    @Option(names = {"--clean"}, description = "Delete what earlier builds left in the cache first.")
    private boolean clean;

    @Parameters(index = "0", description = "The source file to run.", arity = "0..1")
    private Path sourceFile;

    @Override
    public Integer call() throws Exception {
        if (clean) BuildCache.clear();
        if (sourceFile == null) {
            if (clean) return 0;
            runRepl();
            return 0;
        }
        return runWithLargeStack(() -> runFile(sourceFile));
    }

    /**
     * @HINT: The compiler walks the AST recursively, and a long expression such 
     * as `a + b + c + ...` makes a tree that is as deep as the expression is 
     * long. The default stack of a thread is too small for generated code.
     */
    private int runWithLargeStack(Callable<Integer> work) throws Exception {
        FutureTask<Integer> task = new FutureTask<>(work);
        Thread thread = new Thread(null, task, "antroc-compiler", COMPILER_STACK_BYTES);
        thread.start();
        try {
            return task.get();
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof StackOverflowError) {
                System.err.println("The source file has an expression that is too long to compile");
                return 1;
            }
            throw ex.getCause() instanceof Exception cause ? cause : ex;
        }
    }

    private void runRepl() {
        System.out.println("Welcome to the Antro Interactive Compiler (antroc)");
        // @HINT: REPL logic here
    }

    /** @return process exit code (0 on success). */
    private int runFile(Path file) throws Exception {
        BuildMode mode;
        try {
            mode = BuildMode.of(buildMode);
        } catch (IllegalArgumentException ex) {
            System.err.println("Unknown build mode: " + buildMode + " (expected dev or prod)");
            return 2;
        }
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
            System.err.println("Cannot read source file: " + file);
            return 1;
        }

        // @INFO: [Lexer -> Parser -> Scope and types -> Effects -> Mid-level IR -> Flow checks -> Optimizer -> LLVM IR -> clang]

        DiagnosticBag diagnostics = new DiagnosticBag();
        RuntimeLibrary library = new RuntimeLibrary();
        ModuleLoader loader = new ModuleLoader(library, diagnostics);

        List<CompilationUnit> units;
        try {
            units = loader.load(file);
        } catch (IOException ex) {
            System.err.println("Failed to read the antro source file: " + ex.getMessage());
            return 1;
        }

        boolean isOptimized = optimize != null ? optimize : mode.isProduction();
        boolean hasBegin = !units.isEmpty() && units.get(units.size() - 1).getProgram().getMainBlock() != null;
        /* @HINT: The optimizer looks at the whole program, so its result depends on every file */
        boolean inParts = !isOptimized && !emitMirOnly && !emitIrOnly && hasBegin;
        PartBuild parts = null;
        MirModule program = null;
        if (!diagnostics.hasErrors()) {
            SemanticModel model = new TypeChecker(units, library, mode, diagnostics).check();
            boolean isTyped = !diagnostics.hasErrors();
            new EffectAnalyzer(model, mode, diagnostics).check();

            /* @HINT: The later stages rely on every name and type being known */
            if (isTyped) {
                try {
                    if (inParts) {
                        parts = new PartBuild(units, model, library, diagnostics, clang);
                        if (!parts.prepare()) parts = null;
                    }
                    if (parts == null) {
                        program = new AstLowering().lower(units, model);
                        new FlowChecker(program, diagnostics).check();
                    }
                } catch (UnsupportedOperationException ex) {
                    System.err.println("Failed to generate code: " + ex.getMessage());
                    return 1;
                } catch (IOException ex) {
                    System.err.println("Unable to generate executable (is clang installed and on PATH?): " + ex.getMessage());
                    return 1;
                }
            }
        }

        for (TypeDiagnostic diagnostic : diagnostics.getAll()) {
            System.err.println(diagnostic.render(loader.getSourceLines(diagnostic.getFileName())));
        }
        if (diagnostics.hasErrors()) {
            long count = diagnostics.getAll().stream()
                .filter(diagnostic -> diagnostic.getSeverity() == TypeDiagnostic.Severity.ERROR).count();
            System.err.println("compilation failed with " + count + (count == 1 ? " error" : " errors"));
            return 1;
        }

        if (parts != null) return finish(parts, file);
        new Optimizer(program, library, isOptimized).run();
        if (emitMirOnly) {
            System.out.print(MirPrinter.print(program));
            return 0;
        }

        String buildName = getFileNameWithoutExtension(file);
        Path executable = output != null ? output : Path.of(executableName(file, buildName));
        Path irFile = output != null ? output.resolveSibling(output.getFileName() + ".ll") : Path.of(buildName + ".ll");
        boolean canRun;

        try (LlvmIRComposer composer = new LlvmIRComposer(buildName)) {
            canRun = composer.generateFrom(program);
            composer.verifyAndEmitIR(irFile.toString());
        } catch (UnsupportedOperationException | IllegalStateException ex) {
            System.err.println("Failed to generate code: " + ex.getMessage());
            return 1;
        }

        if (emitIrOnly) return 0;
        if (!canRun) {
            System.err.println("note: " + file + " has no `begin` block, so there is no program to build; wrote " + irFile + " only");
            return 0;
        }

        /* @HINT: Compile IR to native executable with clang */
        try {
            int clangExit = new NativeBuilder(clang, isOptimized, program.usesActors()).build(irFile, executable);
            if (clangExit != 0) {
                System.err.println("code generation for executable failed with exit code " + clangExit);
            }
            return clangExit;
        } catch (IOException ex) {
            System.err.println("Unable to generate executable (is clang installed and on PATH?): " + ex.getMessage());
            return 1;
        }
    }

    private int finish(PartBuild parts, Path file) throws InterruptedException {
        try {
            int exitCode = parts.build(output != null ? output : Path.of(executableName(file, getFileNameWithoutExtension(file))));
            if (exitCode != 0) System.err.println("code generation for executable failed with exit code " + exitCode);
            return exitCode;
        } catch (UnsupportedOperationException | IllegalStateException ex) {
            System.err.println("Failed to generate code: " + ex.getMessage());
        } catch (IOException ex) {
            System.err.println("Unable to generate executable (is clang installed and on PATH?): " + ex.getMessage());
        }
        return 1;
    }

    private String executableName(Path file, String buildName) {
        if (System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")) return buildName + ".exe";
        // @HINT: Never let clang's -o overwrite the source file (e.g. extension-less sources)
        return buildName.equals(file.getFileName().toString()) ? buildName + ".out" : buildName;
    }

    private String getFileNameWithoutExtension(Path file) {
        String fileName = file.getFileName().toString();
        int dotIndex = fileName.lastIndexOf('.');

        /* @HINT: `dotIndex > 0` ensures hidden files like ".gitignore" aren't wiped out */
        return (dotIndex > 0) ? fileName.substring(0, dotIndex) : fileName;
    }

    public static void main(String[] args) {
        int exitCode = new CommandLine(new Main()).execute(args);
        System.exit(exitCode);
    }
}
