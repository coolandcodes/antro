package com.codedev.antro.compiler.backend.codegen;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Keeps what clang made, so that the next build doesn't have to make it again.
 *
 * @INFO: The name of every file is a hash of everything that it was made from: 
 * the source, the flags and the version of clang. So a file never goes out of 
 * date; when something changes, the name changes with it.
 */
public final class BuildCache {

    /** Something that writes a file. It gives the exit code of what it ran. */
    @FunctionalInterface
    public interface Maker {
        int make(Path file) throws IOException, InterruptedException;
    }

    /** @param file null when making it failed. */
    public record Entry(Path file, int exitCode, boolean wasMade) {}

    private static final Duration KEPT_FOR = Duration.ofDays(30);

    private final Path folder;

    private BuildCache(Path folder) {
        this.folder = folder;
    }

    /** The cache of this user, or one that lasts for this build only when that one cannot be written. */
    public static BuildCache open() throws IOException {
        try {
            Path folder = location();
            Files.createDirectories(folder);
            if (Files.isWritable(folder)) return new BuildCache(folder);
        } catch (IOException | SecurityException ex) {
            // @HINT: e.g. a home folder that is read-only; building without a cache still works
        }
        Path folder = Files.createTempDirectory("antro-cache");
        folder.toFile().deleteOnExit();
        return new BuildCache(folder);
    }

    /** `ANTRO_CACHE`, or else the folder where the system keeps caches. */
    public static Path location() {
        /* @INFO: The property is for the tests, so that no build before them matters */
        String wanted = System.getProperty("antro.cache", System.getenv("ANTRO_CACHE"));
        if (wanted != null && !wanted.isBlank()) return Path.of(wanted);

        String system = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        Path home = Path.of(System.getProperty("user.home"));
        if (system.contains("mac")) return home.resolve("Library/Caches/antro");
        if (system.contains("win")) {
            String local = System.getenv("LOCALAPPDATA");
            return (local == null ? home.resolve("AppData/Local") : Path.of(local)).resolve("antro/cache");
        }
        String shared = System.getenv("XDG_CACHE_HOME");
        return (shared == null || shared.isBlank() ? home.resolve(".cache") : Path.of(shared)).resolve("antro");
    }

    /** A file that an earlier build left here, or null. */
    public Path find(String key, String extension) throws IOException {
        Path file = folder.resolve(key + extension);
        if (!Files.isRegularFile(file)) return null;
        /* @HINT: `removeOld` goes by the last time that a file was of use */
        if (isOlderThan(file, Duration.ofDays(1))) Files.setLastModifiedTime(file, FileTime.from(Instant.now()));
        return file;
    }

    /** Let a second key lead to the same content. */
    public void put(String key, String extension, Path content) throws IOException, InterruptedException {
        get(key, extension, file -> {
            Files.copy(content, file, StandardCopyOption.REPLACE_EXISTING);
            return 0;
        });
    }

    /** Delete what no build has used for a long time. */
    public void removeOld() throws IOException {
        Path mark = folder.resolve("cleaned");
        if (Files.exists(mark) && !isOlderThan(mark, Duration.ofDays(1))) return;
        Files.deleteIfExists(mark);
        Files.createFile(mark);
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : files.toList()) {
                if (isOurs(file) && isOlderThan(file, KEPT_FOR)) Files.deleteIfExists(file);
            }
        }
    }

    private static boolean isOlderThan(Path file, Duration age) throws IOException {
        return Files.getLastModifiedTime(file).toInstant().isBefore(Instant.now().minus(age));
    }

    /** @HINT: Only what looks like a file of the cache, in case somebody points it at another folder. */
    private static boolean isOurs(Path file) {
        return Files.isRegularFile(file) && file.getFileName().toString().matches("([0-9a-f]{64}|draft\\d+)\\.[a-z]+");
    }

    /** Get a file from the cache, and make it first when it isn't there. */
    public Entry get(String key, String extension, Maker maker) throws IOException, InterruptedException {
        Path known = find(key, extension);
        if (known != null) return new Entry(known, 0, false);
        Path file = folder.resolve(key + extension);

        /* @HINT: Another build can make the same file at this moment, so write it under a name of its own first */
        Path draft = Files.createTempFile(folder, "draft", extension);
        try {
            int exitCode = maker.make(draft);
            if (exitCode != 0) return new Entry(null, exitCode, true);
            try {
                Files.move(draft, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(draft, file, StandardCopyOption.REPLACE_EXISTING);
            }
            return new Entry(file, 0, true);
        } finally {
            Files.deleteIfExists(draft);
        }
    }

    /** Delete everything that this compiler has kept. */
    public static void clear() throws IOException {
        Path folder = location();
        if (!Files.isDirectory(folder)) return;
        try (Stream<Path> files = Files.walk(folder)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                if (isOurs(file)) Files.delete(file);
            }
        }
    }

    public static String hash(List<String> parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                /* @HINT: The length keeps "ab", "c" apart from "a", "bc" */
                digest.update((bytes.length + ":").getBytes(StandardCharsets.UTF_8));
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("every Java has SHA-256", ex);
        }
    }
}
