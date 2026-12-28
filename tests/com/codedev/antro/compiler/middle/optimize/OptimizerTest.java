package com.codedev.antro.compiler.middle.optimize;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;

import java.nio.file.Files;
import java.nio.file.Path;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.codedev.antro.compiler.frontend.modules.CompilationUnit;
import com.codedev.antro.compiler.frontend.modules.ModuleLoader;
import com.codedev.antro.compiler.frontend.modules.RuntimeLibrary;
import com.codedev.antro.compiler.frontend.typing.BuildMode;
import com.codedev.antro.compiler.frontend.typing.DiagnosticBag;
import com.codedev.antro.compiler.frontend.typing.TypeChecker;
import com.codedev.antro.compiler.middle.lowering.AstLowering;
import com.codedev.antro.compiler.middle.mir.MirModule;
import com.codedev.antro.compiler.middle.mir.MirPrinter;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Runs the real compiler up to the optimizer, and looks for what must be gone.
 */
class OptimizerTest {

    private static final String PRINT = "call antro_print";
    private static final String ALLOCATE = "call antro_alloc_block";
    private static final String CHECK_PANIC = "check panic";

    @TempDir
    Path folder;

    private RuntimeLibrary library;
    private DiagnosticBag diagnostics;

    @BeforeEach
    void setUp() {
        library = new RuntimeLibrary();
        diagnostics = new DiagnosticBag();
    }

    @AfterEach
    void tearDown() {
        library = null;
        diagnostics = null;
    }

    private String optimize(String definitions, String body) throws IOException {
        Path file = folder.resolve("sample.antro");
        Files.writeString(file, "require: \"sys.module/io\";\nrequire: \"errors.module\";\n"
            + definitions + "\nbegin: (void)\n" + body + "\nend;\n");
        List<CompilationUnit> units = new ModuleLoader(library, diagnostics).load(file);
        MirModule module = new AstLowering().lower(units, new TypeChecker(units, library, BuildMode.of("dev"), diagnostics).check());
        assertFalse(diagnostics.hasErrors(), () -> diagnostics.getAll().get(0).getMessage());
        new Optimizer(module, library, true).run();
        return MirPrinter.print(module);
    }

    @Test
    void propagatesConstantsAndDropsTheBranchThatNeverRuns() throws IOException {
        String text = optimize("", """
            var mode = 3;
            const debug = false;
            if (debug || mode == 4) { call: printError("debugging"); }
            call: print(mode * 14);
            """);
        String result = "42", dropped = "antro_print_error", choice = "branch";
        assertTrue(text.contains(result), text);
        assertFalse(text.contains(dropped), text);
        assertFalse(text.contains(choice), text);
    }

    @Test
    void inlinesSmallFunctionsAndDropsThemWhenNobodyCallsThem() throws IOException {
        String text = optimize("def: twice(n .int) .int { retn n * 2; };", "call: print(call: twice(21));");
        String name = "twice", result = "42";
        assertFalse(text.contains(name), text);
        assertTrue(text.contains(result), text);
    }

    @Test
    void dropsCallsWithoutAnEffect() throws IOException {
        String text = optimize("""
            def: big(n .int) .int { var total = 0; if (n > 1) { total = n * 3; } retn total + n; };
            """, "for (i in 0..9) { var _n = call: big(i); }\ncall: print(1);");
        String name = "big", kept = PRINT;
        assertFalse(text.contains(name), text);
        assertTrue(text.contains(kept), text);
    }

    @Test
    void needsNoMemoryForAnObjectThatStaysInItsFunction() throws IOException {
        String text = optimize("struct Pair { first .str, second .int };", """
            const name = "a" + 1;
            const pair = Pair[first = name, second = 2];
            call: print(pair:first);
            """);
        String release = "release %";
        assertFalse(text.contains(ALLOCATE), text);
        assertTrue(text.contains(release), text);
    }

    @Test
    void countsNothingForAnArgumentThatIsOnlyRead() throws IOException {
        String text = optimize("""
            struct Row { value .int };
            def: sum(rows .Row[], n .int) .int { if (n == 0) { retn 0; } retn (call: rows::length()) + call: sum(rows, n - 1); };
            """, "const rows = @{ Row[value = 1] };\ncall: print(call: sum(rows, 3));");
        String function = text.substring(text.indexOf("sum"));
        String retain = "retain";
        assertFalse(function.substring(0, function.indexOf("antro.begin")).contains(retain), text);
    }

    @Test
    void keepsCallsThatCanPanic() throws IOException {
        String text = optimize("""
            def: pick(items .int[], at .int) .int { retn items[at]; };
            """, "const items = @{ 1, 2 };\nvar _n = call: pick(items, 5);");
        String access = "call antro_arr_at", check = CHECK_PANIC;
        assertTrue(text.contains(access), text);
        assertTrue(text.contains(check), text);
    }

    @Test
    void checksForAPanicOnlyAfterCallsThatCanStartOne() throws IOException {
        /* @HINT: Calling itself keeps the function from being inlined */
        String text = optimize("""
            def: count(n .int) .int { if (n <= 0) { retn 0; } retn 1 + call: count(n - 1); };
            """, "call: print(call: count(5));");
        String call = "count", check = CHECK_PANIC;
        assertTrue(text.contains(call), text);
        assertFalse(text.contains(check), text);
    }

    @Test
    void turnsAnObjectThatStaysInsideIntoVariables() throws IOException {
        String text = optimize("struct Point { x .int, y .int };",
            "const p = Point[x = 6, y = 6];\np:x += 1;\ncall: print(p:x * p:y);");
        String result = "42", allocation = ALLOCATE;
        assertTrue(text.contains(result), text);
        assertFalse(text.contains(allocation), text);
    }

    @Test
    void callsTheOnlyImplementationThatAValueCanHave() throws IOException {
        String text = optimize("""
            trait Shape { area (void) .int };
            impl Square on Shape {
              init ($side .int) void { priv |> side = $side; }
              publ |> self&: area (void) .int { retn self:side * self:side; }
            };
            impl Line on Shape { publ |> self&: area (void) .int { retn 0; } };
            """, "const shape .Shape = call: Square::new(5);\ncall: print(call: shape::area());");
        String result = "25", dispatch = "antro.trait";
        assertTrue(text.contains(result), text);
        assertFalse(text.contains(dispatch), text);
    }

    @Test
    void makesOneCopyOfAGenericFunctionForEverySetOfTypes() throws IOException {
        String definitions = """
            def: last<T>(items T[], left .int) T { if (left <= 0) { retn items[0]; } retn call: last(items, left - 1); };
            """;
        String text = optimize(definitions, """
            call: print(call: last(@{ 1, 2 }, 1));
            call: print(call: last(@{ 3 }, 1));
            call: print(call: last(@{ "a" }, 1));
            """);
        String start = "fn antro.fn.0.last<";
        int copies = text.split(start, -1).length - 1, expected = 2;
        assertTrue(copies == expected, text);
    }
}
