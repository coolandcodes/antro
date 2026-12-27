package com.codedev.antro.compiler.backend.codegen;

import java.io.IOException;
import java.io.InputStream;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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

    private static final String[] RUNTIME_FILES = { "antro_runtime.h", "antro_runtime.c", "antro_actors.c" };

    private final String clang;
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
        warnAboutVersion();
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
            return new ProcessBuilder(command).inheritIO().start().waitFor();
        } finally {
            for (String name : RUNTIME_FILES) Files.deleteIfExists(folder.resolve(name));
            Files.deleteIfExists(folder);
        }
    }

    /** An older clang can refuse IR that was written by a newer LLVM. */
    private void warnAboutVersion() throws IOException, InterruptedException {
        Process process = new ProcessBuilder(clang, "--version").redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();

        Matcher matcher = Pattern.compile("clang version (\\d+)").matcher(output);
        if (output.startsWith("Apple") || !matcher.find()) return; // @INFO: Apple counts its versions differently

        int version = Integer.parseInt(matcher.group(1));
        int needed = LlvmIRComposer.getLlvmVersion();
        if (version < needed) {
            System.err.println("warning: `" + clang + "` is version " + version + " but the code is written by LLVM " + needed
                + "; if it is refused, install clang " + needed + " or point to it with `--clang`");
        }
    }
}
