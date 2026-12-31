package com.codedev.antro.compiler.frontend.modules;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;

import java.nio.file.Files;
import java.nio.file.Path;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.codedev.antro.compiler.frontend.Parser;
import com.codedev.antro.compiler.frontend.Tokenizer;

import com.codedev.antro.compiler.frontend.ast.contracts.concerns.LexisException;
import com.codedev.antro.compiler.frontend.ast.contracts.concerns.ParseException;
import com.codedev.antro.compiler.frontend.ast.rules.Program;
import com.codedev.antro.compiler.frontend.ast.rules.Require;

import com.codedev.antro.compiler.frontend.lexer.LexemeQueue;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;

import com.codedev.antro.compiler.frontend.typing.DiagnosticBag;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Runs the lexer and the parser on a source file and on every file that it
 * requires.
 *
 * @INFO: `require: "shapes/circle"` finds, next to the file that asks for it,
 * `shapes/circle.antro` or, for a folder, `shapes/circle/root.antro`.
 */
public final class ModuleLoader {

    private static final int QUEUE_CAPACITY = 64;
    private static final String STANDARD_LIBRARY = "/stdlib/";

    private final RuntimeLibrary library;
    private final DiagnosticBag diagnostics;

    private final Map<Path, CompilationUnit> loaded = new HashMap<>();
    private final Map<String, CompilationUnit> standard = new HashMap<>();
    private final Map<String, List<String>> sources = new HashMap<>();

    // @INFO: A required file always comes before the files that require it
    private final List<CompilationUnit> units = new ArrayList<>();

    public ModuleLoader(RuntimeLibrary library, DiagnosticBag diagnostics) {
        this.library = library;
        this.diagnostics = diagnostics;
    }

    /**
     * @return the units in the order that their constants must be set up, or
     * what could be parsed of them when there are errors.
     */
    public List<CompilationUnit> load(Path file) throws IOException {
        load(file, file.toString());
        return units;
    }

    /** The lines of a file that was read, for showing them in messages. */
    public List<String> getSourceLines(String fileName) {
        return sources.getOrDefault(fileName, List.of());
    }

    private CompilationUnit load(Path file, String displayName) throws IOException {
        Path key = file.toRealPath();
        if (loaded.containsKey(key)) return loaded.get(key);

        String source = Files.readString(file);
        List<String> lines = source.lines().toList();
        sources.put(displayName, lines);

        Program program = parse(source, displayName);
        if (program == null) {
            loaded.put(key, null);
            return null;
        }

        CompilationUnit unit = new CompilationUnit(displayName, lines, program);
        loaded.put(key, unit);

        for (Require require : program.getRequires()) {
            resolve(unit, file, require);
        }
        units.add(unit);
        return unit;
    }

    private void resolve(CompilationUnit unit, Path file, Require require) throws IOException {
        String path = require.getPath().getImage();
        String alias = require.getAlias() == null ? null : require.getAlias().getImage();

        if (library.hasModule(path)) {
            unit.getImports().add(new CompilationUnit.Import(alias, path, null));
            return;
        }

        /* @HINT: Modules of the standard library that are written in Antro are part of the compiler */
        String standard = readStandardModule(path);
        if (standard != null) {
            CompilationUnit required = loadStandard(path, standard, file);
            if (required != null) unit.getImports().add(new CompilationUnit.Import(alias, null, required));
            return;
        }

        Path folder = file.toAbsolutePath().getParent();
        Path target = folder.resolve(path + ".antro").normalize();
        if (!Files.isRegularFile(target)) {
            target = folder.resolve(path).resolve("root.antro").normalize();
        }
        if (!Files.isRegularFile(target)) {
            diagnostics.error(unit.getFileName(), require.getPath(), "cannot find the module \"" + path + "\"",
                "expected " + path + ".antro or " + path + "/root.antro next to this file");
            return;
        }

        Path parent = Path.of(unit.getFileName()).getParent();
        Path relative = folder.relativize(target);
        CompilationUnit required = load(target, (parent == null ? relative : parent.resolve(relative)).toString());
        if (required != null) {
            unit.getImports().add(new CompilationUnit.Import(alias, null, required));
        }
    }

    private String readStandardModule(String path) throws IOException {
        if (!path.matches("[A-Za-z0-9_]+(\\.module)?(/[A-Za-z0-9_]+)*")) return null;
        try (java.io.InputStream stream = ModuleLoader.class.getResourceAsStream(STANDARD_LIBRARY + path + "/root.antro")) {
            return stream == null ? null : new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

    private CompilationUnit loadStandard(String path, String source, Path file) throws IOException {
        String displayName = "<antro>/" + path + "/root.antro";
        if (standard.containsKey(path)) return standard.get(path);

        List<String> lines = source.lines().toList();
        sources.put(displayName, lines);
        Program program = parse(source, displayName);
        CompilationUnit unit = program == null ? null : new CompilationUnit(displayName, lines, program);
        standard.put(path, unit);
        if (unit == null) return null;
        for (Require require : program.getRequires()) resolve(unit, file, require);
        units.add(unit);
        return unit;
    }

    /**
     * Lexer -> Parser. The lexer runs on its own thread (producer) and the 
     * parser on this one (consumer), so tokens are parsed as they are found.
     */
    private Program parse(String source, String fileName) {
        LexemeQueue sharedQueue = new LexemeQueue(QUEUE_CAPACITY);
        LexisException[] lexerFailure = new LexisException[1];

        Thread lexerThread = new Thread(() -> {
            try {
                new Tokenizer(new BufferedReader(new StringReader(source)), sharedQueue).FATAL_tokenize();
            } catch (LexisException ex) {
                lexerFailure[0] = ex;
            } finally {
                try {
                    /* @NOTE: Idempotent; the parser can never block forever even by accident */
                    sharedQueue.signalEndOfStream();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }, "antroc-lexer");
        lexerThread.setDaemon(true);
        lexerThread.start();

        Program program = null;
        ParseException parserFailure = null;
        try {
            program = new Parser(sharedQueue).parse().getRoot();
        } catch (ParseException ex) {
            parserFailure = ex;
        } finally {
            if (program == null) {
                /* @HINT: Unblock the lexer in case it is waiting on a full queue */
                lexerThread.interrupt();
            }
        }

        try {
            lexerThread.join();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return null;
        }

        if (lexerFailure[0] != null && !(lexerFailure[0].getCause() instanceof InterruptedException)) {
            /* @HINT: The parser only saw the tokens before this, so its own errors would mislead */
            String message = lexerFailure[0].getCause().getMessage();
            if (message != null && !message.contains("lexer shutting down")) {
                diagnostics.error(fileName, positionIn(message), message.replaceFirst("^\\[.*?\\]; ", ""));
                return null;
            }
        }

        if (parserFailure != null) {
            for (Exception problem : parserFailure.getExceptions()) {
                Token token = problem instanceof ParseException ex ? ex.getToken() : null;
                diagnostics.error(fileName, token == null ? positionIn("") : token, problem.getMessage());
            }
            return null;
        }
        return program;
    }

    private Token positionIn(String message) {
        java.util.regex.Matcher matcher =
            java.util.regex.Pattern.compile("^\\[line: (\\d+), column: (\\d+)\\]").matcher(message);
        return matcher.find()
            ? new Token(TokenType.UNKNOWN, " ", Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)))
            : new Token(TokenType.UNKNOWN, " ", 1, 1);
    }
}
