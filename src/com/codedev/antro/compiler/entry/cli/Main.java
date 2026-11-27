package com.codedev.antro.compiler.entry.cli;

import com.codedev.antro.compiler.frontend.*; /* @HINT: provisions: LexemeQueue, Tokenizer, Parser, Program, LexisException, ParseException */
import com.codedev.antro.compiler.backend.codegen.LlvmIRComposer;

import picocli.CommandLine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;

import java.nio.charset.StandardCharsets;

import java.util.StringJoiner;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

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

    @Option(names = {"-z", "--build-mode"}, defaultValue = "dev", description = "The mode that determines which checks `antroc` must ignore or enforce.")
    private String buildMode;

    @Parameters(index = "0", description = "The source file to run.", arity = "0..1")
    private File sourceFile;

    @Override
    public Integer call() throws Exception {
        if (sourceFile == null) {
            runRepl();
            return 0;
        }
        return runFile(sourceFile);
    }

    private void runRepl() {
        System.out.println("Welcome to the Antro Interactive Compiler (antroc)");
        // @HINT: REPL logic here
    }

    /** @return process exit code (0 on success). */
    private int runFile(File file) throws Exception {
        if (!file.isFile() || !file.canRead()) {
            System.err.println("Cannot read source file: " + file);
            return 1;
        }

        System.out.println("Starting `antroc`...");
        System.out.println("Compiling: " + file.getName());

        // @INFO: [Lexer -> Parser -> Code Generator]
        // Lexer runs on its own thread (producer); parser runs on this thread (consumer).

        final String buildName = getFileNameWithoutExtension(file);
        final File irFile = new File(buildName + ".ll");
        // Never let clang's -o overwrite the source file (e.g. extension-less sources)
        final String exeName = buildName.equals(file.getName()) ? buildName + ".out" : buildName;

        final AtomicBoolean lexFailed = new AtomicBoolean(false);
        final LexemeQueue sharedQueue = new LexemeQueue(10);

        Thread lexerThread = new Thread(() -> {
            try (BufferedReader reader =
                         new BufferedReader(new FileReader(file, StandardCharsets.UTF_8), 1000)) {
                new Tokenizer(reader, sharedQueue).FATAL_tokenize();
            } catch (LexisException lexerError) {
                lexFailed.set(true);
                System.err.println("Failed to complete lexical analysis; reason: " + lexerError.getMessage());
            } catch (IOException ioError) {
                lexFailed.set(true);
                System.err.println("Failed to read the antro source file: " + ioError.getMessage());
            } catch (RuntimeException ex) {
                lexFailed.set(true);
                System.err.println("Unexpected lexer failure: " + ex.getMessage());
            } finally {
                // @NOTE: `LexemeQueue` instance exposes an idempotent end-of-stream signal
                // so the parser can never block forever (in an endless loop) even by accident.
                try {
                    sharedQueue.signalEndOfStream();
                } catch (InterruptedException e) { 
                    Thread.currentThread().interrupt();
                }
            }
        }, "antroc-lexer");

        lexerThread.start();

        Program ast = null;
        ParseException parseError = null;

        try {
            /* @HINT: Parser consumes tokens while the lexer is still producing them */
            try (Parser syntaxChecker = new Parser(sharedQueue)) {
                ast = syntaxChecker.parseProgram();
            } catch (ParseException er) {
                parseError = er;
            }

            if (parseError != null) {
                /* @HINT: Unblock the lexer if stuck on a full queue or parser halted */
                lexerThread.interrupt();
            }

            try {
                lexerThread.join();
            } catch (InterruptedException exp) {
                Thread.currentThread().interrupt();
                System.err.println("Terminating `antroc`...");
                return 130;
            }
        } finally {
            if (lexerThread.isAlive()) {
                /* @HINT: Cooperative cancellation on any clean exit */
                lexerThread.interrupt();
            }
        }

        
        if (lexFailed.get()) {
            /* @HINT:
            
                The lexer already reported its own error to stderr; 
                error should reflect in exit code.
            */
            return 1;
        }

        if (parseError != null && ast == null) {
            StringJoiner joiner = new StringJoiner("\n\r");
            for (Exception excep: parseError.getExceptions()) {
                if (excep != null && excep.getMessage() != null) {
                    joiner.add(excep.getMessage());
                }
            }
            System.err.println(
                "Failed to complete syntactic analysis; reasons: \n\r\n\r" + parseError.getMessage() + ",\n\r" + joiner.toString()
            );
            return 1;
        }

        try (LlvmIRComposer composer = new LlvmIRComposer("antro_entry")) {
            composer.generateFrom(ast);
            composer.verifyAndEmitIR(irFile.getPath());
        }

        /* @HINT: Compile IR to native executable with clang */
        try {
            int clangExit = new ProcessBuilder("clang", irFile.getPath(), "-o", exeName)
                    .inheritIO()
                    .start()
                    .waitFor();
            if (clangExit != 0) {
                System.err.println("code generation for executable failed with exit code " + clangExit);
                return clangExit;
            }
        } catch (IOException e) {
            System.err.println("Unable to generate executable (is it installed and on PATH?): " + e.getMessage());
            return 1;
        }

        return 0;
    }

    private String getFileNameWithoutExtension(File file) {
        if (file == null) {
            return "";
        }

        String fileName = file.getName();
        int dotIndex = fileName.lastIndexOf('.');

        /* @HINT: `dotIndex > 0` ensures hidden files like ".gitignore" aren't wiped out */
        return (dotIndex > 0) ? fileName.substring(0, dotIndex) : fileName;
    }

    public static void main(String[] args) {
        int exitCode = new CommandLine(new Main()).execute(args);
        System.exit(exitCode);
    }
}
