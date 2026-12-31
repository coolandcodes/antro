package com.codedev.antro.compiler.entry.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import picocli.CommandLine;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Changes one file of a program and builds it again, with the real clang and a 
 * cache of its own.
 *
 * @INFO: How many object files a build adds to the cache tells what was made 
 * again. A file whose code changed adds two: one for the code, and one for 
 * the source that it came from.
 */
class PartBuildTest {

    private static final int FOR_ONE_FILE = 2;

    private static final String SHAPES = """
        trait Shape { area (void) .int };
        def: UNIT 1;
        impl Square on Shape {
          init ($side .int) void { priv |> label .str = "s"; priv |> side .int = $side; }
          publ |> self&: area (void) .int { retn self:side * self:side; };
        };
        impl Line on Shape {
          init ($length .int) void { priv |> length .int = $length; }
          publ |> self&: area (void) .int { retn self:length; };
        };
        impl Dot on Shape { init (void) void { } publ |> self&: area (void) .int { retn 0; }; };
        def: scale(value .int) .int { retn value * 2; };
        export { .Shape, .Square, .Line, .Dot, UNIT, scale };
        """;
    private static final String FACTORY = """
        require: "shapes";
        def: make(side .int) .Shape { retn call: Square::new(side); };
        def: map<T>(value T, change .fn(T) T) T { retn call: change(value); };
        export { make, map };
        """;
    private static final String MAIN = """
        require: "sys.module/io";
        require: "shapes";
        require: "factory";
        begin: (void) void
          const shapes .Shape[] = @{ call: make(3), call: Line::new(5), call: Dot::new() };
          for (shape in shapes) { call: print((call: shape::area()) + UNIT); }
          call: print(call: map(10, scale));
        end;
        """;

    @TempDir
    Path folder;

    private Path cache;
    private PrintStream originalErrors;
    private ByteArrayOutputStream messages;

    @BeforeEach
    void writeProgram() throws IOException {
        cache = Files.createDirectory(folder.resolve("cache"));
        System.setProperty("antro.cache", cache.toString());
        originalErrors = System.err;
        messages = new ByteArrayOutputStream();
        System.setErr(new PrintStream(messages, true, StandardCharsets.UTF_8));

        write("shapes", SHAPES);
        write("factory", FACTORY);
        write("main", MAIN);
    }

    @AfterEach
    void restore() {
        System.clearProperty("antro.cache");
        System.setErr(originalErrors);
        messages = null;
    }

    private void write(String name, String source) throws IOException {
        Files.writeString(folder.resolve(name + ".antro"), source);
    }

    /** @return what the program prints. */
    private List<String> buildAndRun() throws Exception {
        Path executable = folder.resolve("program"), output = folder.resolve("output.txt");
        String clang = System.getenv().getOrDefault("ANTRO_CLANG", "clang");
        int built = 0;
        assertEquals(built, new CommandLine(new Main()).execute(
            "--clang", clang, "-o", executable.toString(), folder.resolve("main.antro").toString()), messages::toString);

        new ProcessBuilder(executable.toString()).redirectOutput(output.toFile()).start().waitFor();
        return Files.readAllLines(output);
    }

    private long countObjects() throws IOException {
        try (Stream<Path> files = Files.list(cache)) {
            return files.filter(file -> file.toString().endsWith(".o")).count();
        }
    }

    /** @return how many object files the build made. */
    private long countNew(List<String> expected) throws Exception {
        long before = countObjects();
        assertEquals(expected, buildAndRun());
        return countObjects() - before;
    }

    @Test
    void callsTheRightImplementationFromAnotherFile() throws Exception {
        List<String> expected = List.of("10", "6", "1", "20");
        assertEquals(expected, buildAndRun());
    }

    @Test
    void makesNothingWhenNothingChanged() throws Exception {
        List<String> same = buildAndRun();
        long nothing = 0;
        assertEquals(nothing, countNew(same));
    }

    @Test
    void makesOnlyTheFileWhoseFunctionChanged() throws Exception {
        buildAndRun();
        write("shapes", SHAPES.replace("value * 2", "value * 3"));
        List<String> changed = List.of("10", "6", "1", "30");
        assertEquals(FOR_ONE_FILE, countNew(changed));
    }

    @Test
    void makesTheFilesThatUseAChangedConstant() throws Exception {
        buildAndRun();
        write("shapes", SHAPES.replace("UNIT 1", "UNIT 100"));
        List<String> changed = List.of("109", "105", "100", "20");
        assertTrue(countNew(changed) > FOR_ONE_FILE);
    }

    @Test
    void makesTheFilesThatHaveACopyOfAGenericFunction() throws Exception {
        buildAndRun();
        write("factory", FACTORY.replace("call: change(value)", "call: change(call: change(value))"));
        List<String> changed = List.of("10", "6", "1", "40");
        assertTrue(countNew(changed) > FOR_ONE_FILE);
    }

    @Test
    void noticesAFieldThatMovesTheOthers() throws Exception {
        buildAndRun();
        write("shapes", SHAPES.replace("priv |> label .str = \"s\";", "priv |> label .str = \"s\"; priv |> more .long = 7;"));
        List<String> same = List.of("10", "6", "1", "20");
        assertEquals(same, buildAndRun());
    }
}
