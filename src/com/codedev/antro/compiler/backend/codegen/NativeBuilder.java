package com.codedev.antro.compiler.backend.codegen;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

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

    /** Where MacPorts puts its programs. */
    private static final String MACPORTS_FOLDER = "/opt/local/bin/";

    private static final String[] RUNTIME_FILES = { "antro_runtime.h", "antro_runtime.c", "antro_actors.c" };

    private String clang;
    private String version;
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
        BuildCache cache = BuildCache.open();
        return findClang(cache) ? link(cache, List.of(irFile), executable) : 1;
    }

    /** What `clang` says about itself. */
    public String getVersion() {
        return version;
    }

    /**
     * Compile the code of one part of the program, unless the cache has the
     * object file of the same code.
     */
    public BuildCache.Entry compile(BuildCache cache, String code) throws IOException, InterruptedException {
        String key = BuildCache.hash(List.of("code", version, String.valueOf(optimize), code));
        return cache.get(key, ".o", object -> {
            Path irFile = Files.createTempFile("antro-part", ".ll");
            try {
                Files.writeString(irFile, code);
                return run(List.of(
                    clang, optimize ? "-O2" : "-O0", "-Wno-override-module", "-ffunction-sections", "-fdata-sections",
                    "-c", irFile.toString(), "-o", object.toString()
                ));
            } finally {
                Files.deleteIfExists(irFile);
            }
        });
    }

    /**
     * Settle which clang to use, and explain what to do when there is none that is new enough.
     *
     * @throws IOException when clang cannot be started.
     */
    public boolean findClang(BuildCache cache) throws IOException, InterruptedException {
        version = versionOf(clang);
        if (!canReadIr(cache, clang, version)) {
            String other = clang.equals(DEFAULT_CLANG) ? findOther() : null;
            if (other == null) {
                explain();
                return false;
            }
            System.err.println("note: using `" + other + "`, because `" + clang + "` is too old (" + describe(version) + ")");
            clang = other;
            version = versionOf(clang);
        }
        return true;
    }

    /**
     * @param parts IR or object files.
     *
     * @return the exit code of clang; its messages go straight to the terminal.
     */
    public int link(BuildCache cache, List<Path> parts, Path executable) throws IOException, InterruptedException {
        String system = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        if (usesActors && system.contains("win")) throw new IOException("actors are not supported on Windows yet");

        /* @HINT: A list of arguments, never a shell command, so that no file name can be misread as one */
        List<String> command = new ArrayList<>(List.of(
            clang, optimize ? "-O2" : "-O0", "-Wno-override-module", "-ffunction-sections", "-fdata-sections"
        ));
        for (Path part : parts) command.add(part.toAbsolutePath().toString());
        for (String name : usesActors ? List.of("antro_runtime.c", "antro_actors.c") : List.of("antro_runtime.c")) {
            BuildCache.Entry runtime = compileRuntime(cache, version, name);
            if (runtime.file() == null) return runtime.exitCode();
            command.add(runtime.file().toString());
        }
        command.addAll(List.of("-o", executable.toAbsolutePath().toString()));

        /* @HINT: Leave out the parts of the runtime that the program does not use */
        if (usesActors) command.add("-pthread");
        if (system.contains("mac")) {
            command.add("-Wl,-dead_strip");
        } else if (!system.contains("win")) {
            command.add("-Wl,--gc-sections");
            command.add("-lm");
        }
        int exitCode = run(command);
        cache.removeOld();
        return exitCode;
    }

    private static int run(List<String> command) throws IOException, InterruptedException {
        return new ProcessBuilder(command).inheritIO().start().waitFor();
    }

    /** 
     * Compile one file of the C runtime, or take it from the cache. It is always
     * optimized, because that has to happen only once.
     */
    private BuildCache.Entry compileRuntime(BuildCache cache, String version, String name) throws IOException, InterruptedException {
        List<String> flags = new ArrayList<>(List.of("-O2", "-ffunction-sections", "-fdata-sections"));
        if (usesActors) flags.addAll(List.of("-DANTRO_ACTORS=1", "-pthread"));
        /* @INFO: Only for the tests: such a program reports every value that it forgot to free */
        if (Boolean.getBoolean("antro.check-counts")) flags.add("-DANTRO_CHECK_COUNTS");

        List<String> key = new ArrayList<>(List.of("runtime", version, name));
        key.addAll(flags);
        for (String file : RUNTIME_FILES) key.add(readRuntimeFile(file));

        return cache.get(BuildCache.hash(key), ".o", object -> {
            Path folder = Files.createTempDirectory("antro-runtime");
            try {
                for (String file : RUNTIME_FILES) Files.writeString(folder.resolve(file), readRuntimeFile(file));
                List<String> command = new ArrayList<>(List.of(clang));
                command.addAll(flags);
                command.addAll(List.of("-c", folder.resolve(name).toString(), "-o", object.toString()));
                return run(command);
            } finally {
                for (String file : RUNTIME_FILES) Files.deleteIfExists(folder.resolve(file));
                Files.deleteIfExists(folder);
            }
        });
    }

    private static String readRuntimeFile(String name) throws IOException {
        try (InputStream stream = NativeBuilder.class.getResourceAsStream("/runtime/" + name)) {
            if (stream == null) throw new IOException("the compiler is missing its runtime file " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** The answer of `canReadIr` stays the same for the same clang, so ask only once. */
    private static boolean canReadIr(BuildCache cache, String clang, String version) throws IOException, InterruptedException {
        String key = BuildCache.hash(List.of("reads", clang, version));
        return cache.get(key, ".ok", file -> canReadIr(clang) ? 0 : 1).file() != null;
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
        for (int version = newest; version >= OLDEST_VERSION; version--) {
            candidates.add("clang-" + version);
            candidates.add(MACPORTS_FOLDER + "clang-mp-" + version);
        }

        for (String candidate : candidates) {
            try {
                if (canReadIr(candidate)) return candidate;
            } catch (IOException ex) {
                // @HINT: Not installed, so try the next one
            }
        }
        return null;
    }

    private static String versionOf(String clang) throws IOException, InterruptedException {
        Process process = new ProcessBuilder(clang, "--version").redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        process.waitFor();
        return output;
    }

    private static String describe(String version) {
        return version.lines().findFirst().orElse("unknown version").trim();
    }

    private void explain() throws IOException, InterruptedException {
        int wanted = LlvmIRComposer.getLlvmVersion();
        boolean isMac = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac");
        System.err.println("error: `" + clang + "` is too old for the code that antroc writes (" + describe(versionOf(clang)) + ")");
        System.err.println("    = help: install clang " + wanted
            + (isMac ? " with `brew install llvm@" + wanted + "` or `sudo port install clang-19`; antroc finds it by itself" : ", or point to a newer one with `--clang`"));
    }
}
