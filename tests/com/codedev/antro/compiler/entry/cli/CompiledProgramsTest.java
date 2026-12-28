package com.codedev.antro.compiler.entry.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import picocli.CommandLine;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Runs the whole compiler on real source files, with the real LLVM and clang.
 *
 * @HINT: To add a test, add a file:
 *   - `tests/resources/programs/x.antro` with what it has to print in `x.out`;
 *     it is built with `--build-mode=dev` unless it starts with `# mode: prod`
 *   - `tests/resources/rejected/x.antro` with a part of the message at the top
 *   - `tests/resources/warnings/x.antro` the same, for a program that still compiles
 *
 * Every program is built with and without the optimizer, and has to do the same.
 *
 * Set `ANTRO_CLANG` to use another clang than the one on the PATH.
 */
class CompiledProgramsTest {

    private static final Path PROGRAMS = Path.of("tests/resources/programs");
    private static final Path REJECTED = Path.of("tests/resources/rejected");
    private static final Path WARNINGS = Path.of("tests/resources/warnings");
    private static final String MODE_LINE = "# mode: ";
    private static final String EXPECT_LINE = "# expect: ";

    @TempDir
    Path folder;

    private PrintStream originalErrors;
    private ByteArrayOutputStream messages;

    @BeforeEach
    void captureMessages() {
        originalErrors = System.err;
        messages = new ByteArrayOutputStream();
        System.setErr(new PrintStream(messages, true, StandardCharsets.UTF_8));
    }

    @AfterEach
    void restoreMessages() {
        System.setErr(originalErrors);
        messages = null;
    }

    static Stream<Path> programs() throws IOException {
        return sourcesIn(PROGRAMS);
    }

    static Stream<Path> rejected() throws IOException {
        return sourcesIn(REJECTED);
    }

    static Stream<Path> warnings() throws IOException {
        return sourcesIn(WARNINGS);
    }

    private static Stream<Path> sourcesIn(Path directory) throws IOException {
        return Files.list(directory).filter(file -> file.toString().endsWith(".antro")).sorted();
    }

    private int compile(Path source, String mode, Path executable, String... more) {
        String clang = System.getenv().getOrDefault("ANTRO_CLANG", "clang");
        List<String> arguments = new ArrayList<>(List.of("--clang", clang, "--build-mode", mode, "-o", executable.toString()));
        arguments.addAll(List.of(more));
        arguments.add(source.toString());
        return new CommandLine(new Main()).execute(arguments.toArray(new String[0]));
    }

    /** Every value has to be freed exactly once; one time too many ends the program. */
    @ParameterizedTest
    @MethodSource("programs")
    void freesEveryValue(Path source) throws Exception {
        System.setProperty("antro.check-counts", "true");
        try {
            for (String optimize : List.of("--no-optimize", "--optimize")) {
                assertPrints(source, optimize);
                String errors = Files.readString(folder.resolve("errors.txt"));
                assertFalse(errors.contains("check: "), errors);
            }
        } finally {
            System.clearProperty("antro.check-counts");
        }
    }

    private void assertPrints(Path source, String... more) throws Exception {
        Path executable = folder.resolve("program");
        Path output = folder.resolve("output.txt");
        String expected = Files.readString(Path.of(source.toString().replace(".antro", ".out"))).replace("\r\n", "\n");

        String first = Files.readAllLines(source).get(0);
        String mode = first.startsWith(MODE_LINE) ? first.substring(MODE_LINE.length()) : "dev";

        int compiled = 0;
        assertEquals(compiled, compile(source, mode, executable, more), messages::toString);

        int exitCode = new ProcessBuilder(executable.toString())
            .directory(folder.toFile())
            .redirectOutput(output.toFile())
            .redirectError(folder.resolve("errors.txt").toFile())
            .start()
            .waitFor();
        assertEquals(expected, Files.readString(output) + "exit " + exitCode + "\n");
    }

    @ParameterizedTest
    @MethodSource("programs")
    void printsWhatItShould(Path source) throws Exception {
        assertPrints(source, "--no-optimize");
    }

    @ParameterizedTest
    @MethodSource("programs")
    void printsTheSameWhenOptimized(Path source) throws Exception {
        assertPrints(source, "--optimize");
    }

    @ParameterizedTest
    @MethodSource("rejected")
    void explainsWhatIsWrong(Path source) throws IOException {
        List<String> lines = Files.readAllLines(source);
        String mode = lines.get(0).substring(MODE_LINE.length());
        String expected = lines.get(1).substring(EXPECT_LINE.length());

        int failed = 1;
        assertEquals(failed, compile(source, mode, folder.resolve("program")), messages::toString);
        assertTrue(messages.toString(StandardCharsets.UTF_8).contains(expected), messages::toString);
    }

    @ParameterizedTest
    @MethodSource("warnings")
    void warnsAndCompiles(Path source) throws IOException {
        List<String> lines = Files.readAllLines(source);
        String mode = lines.get(0).substring(MODE_LINE.length());
        String expected = lines.get(1).substring(EXPECT_LINE.length());

        int compiled = 0;
        assertEquals(compiled, compile(source, mode, folder.resolve("program")), messages::toString);
        assertTrue(messages.toString(StandardCharsets.UTF_8).contains("warning: " + expected), messages::toString);
    }
}
