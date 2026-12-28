package com.codedev.antro.compiler.backend.codegen;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Turns a ".ll" file into a native executable with `clang`, together with the
 * C runtime that is packed inside the compiler.
 */
public final class NativeBuilder {

    private static final String DEFAULT_CLANG = "clang";
    private static final int OLDEST_VERSION = 15; // @INFO: the first one that reads the type `ptr` without a flag

    /** Where Homebrew keeps its LLVM, which it does not put on the PATH. */
    private static final List<String> HOMEBREW_FOLDERS = List.of("/opt/homebrew/opt/", "/usr/local/opt/");

    private static final String[] RUNTIME_FILES = { "antro_runtime.h", "antro_runtime.c", "antro_actors.c" };

    private String clang;
    private final boolean optimize;
    private final boolean usesActors;

    /** @param usesActors whether to build the runtime with fibres and threads. */
    public NativeBuilder(String clang, boolean optimize, boolean usesActors) {
        this.clang = clang;
        this.optimize = optimize;
        this.usesActors = usesActors;
    }

    /**
     * @return the exit code of clang; its messages go straight to the terminal.
     *
     * @throws IOException when clang cannot be started.
     */
    public int build(Path irFile, Path executable) throws IOException, InterruptedException {
        if (!canReadIr(clang)) {
            String other = clang.equals(DEFAULT_CLANG) ? findOther() : null;
            if (other == null) {
                explain();
                return 1;
            }
            System.err.println("note: using `" + other + "`, because `" + clang + "` is too old (" + describe(clang) + ")");
            clang = other;
        }
        Path folder = Files.createTempDirectory("antro-runtime");

        try {
            for (String name : RUNTIME_FILES) {
                try (InputStream stream = NativeBuilder.class.getResourceAsStream("/runtime/" + name)) {
                    if (stream == null) throw new IOException("the compiler is missing its runtime file " + name);
                    Files.copy(stream, folder.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                }
            }

            /* @HINT: A list of arguments, never a shell command, so that no file name can be misread as one */
            List<String> command = new ArrayList<>(List.of(
                clang, optimize ? "-O2" : "-O0", "-Wno-override-module",
                "-ffunction-sections", "-fdata-sections",
                irFile.toAbsolutePath().toString(), folder.resolve("antro_runtime.c").toString(),
                "-o", executable.toAbsolutePath().toString()
            ));

            /* @HINT: Leave out the parts of the runtime that the program does not use */
            String system = System.getProperty("os.name").toLowerCase(Locale.ROOT);
            if (usesActors) {
                if (system.contains("win")) throw new IOException("actors are not supported on Windows yet");
                command.addAll(List.of("-DANTRO_ACTORS=1", "-pthread", folder.resolve("antro_actors.c").toString()));
            }
            if (system.contains("mac")) {
                command.add("-Wl,-dead_strip");
            } else if (!system.contains("win")) {
                command.add("-Wl,--gc-sections");
                command.add("-lm");
            }
            /* @INFO: Only for the tests: such a program reports every value that it forgot to free */
            if (Boolean.getBoolean("antro.check-counts")) command.add("-DANTRO_CHECK_COUNTS");
            return new ProcessBuilder(command).inheritIO().start().waitFor();
        } finally {
            for (String name : RUNTIME_FILES) Files.deleteIfExists(folder.resolve(name));
            Files.deleteIfExists(folder);
        }
    }

    /**
     * Let clang read one line of IR. The version number alone does not tell, 
     * because Apple counts its versions differently.
     *
     * @throws IOException when there is no such clang.
     */
    private static boolean canReadIr(String clang) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(clang, "-Wno-override-module", "-x", "ir", "-S", "-emit-llvm", "-o", "-", "-")
            .redirectErrorStream(true).start();
        try (OutputStream input = process.getOutputStream()) {
            input.write("@probe = external global ptr\n".getBytes(StandardCharsets.UTF_8));
        } catch (IOException ex) {
            // @HINT: It stopped before it read everything; the exit code says the rest
        }
        process.getInputStream().readAllBytes();
        return process.waitFor() == 0;
    }

    private static String findOther() throws InterruptedException {
        List<String> candidates = new ArrayList<>();
        int newest = LlvmIRComposer.getLlvmVersion();
        for (String folder : HOMEBREW_FOLDERS) {
            candidates.add(folder + "llvm@" + newest + "/bin/clang");
            candidates.add(folder + "llvm/bin/clang");
        }
        for (int version = newest; version >= OLDEST_VERSION; version--) candidates.add("clang-" + version);

        for (String candidate : candidates) {
            try {
                if (canReadIr(candidate)) return candidate;
            } catch (IOException ex) {
                // @HINT: Not installed, so try the next one
            }
        }
        return null;
    }

    private static String describe(String clang) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(clang, "--version").redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();
        return output.lines().findFirst().orElse("unknown version").trim();
    }

    private void explain() throws IOException, InterruptedException {
        int wanted = LlvmIRComposer.getLlvmVersion();
        boolean isMac = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac");
        System.err.println("error: `" + clang + "` is too old for the code that antroc writes (" + describe(clang) + ")");
        System.err.println("    = help: install clang " + wanted
            + (isMac ? " with `brew install llvm@" + wanted + "` or `sudo port install clang-19`; antroc finds it by itself" : ", or point to a newer one with `--clang`"));
    }
}
