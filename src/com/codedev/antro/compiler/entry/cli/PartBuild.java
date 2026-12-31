package com.codedev.antro.compiler.entry.cli;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import com.codedev.antro.compiler.backend.codegen.BuildCache;
import com.codedev.antro.compiler.backend.codegen.LlvmIRComposer;
import com.codedev.antro.compiler.backend.codegen.NativeBuilder;
import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.EnumVariant;
import com.codedev.antro.compiler.frontend.ast.support.GenericSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ImplementationSymbol;
import com.codedev.antro.compiler.frontend.ast.support.Symbol;
import com.codedev.antro.compiler.frontend.ast.support.TraitSymbol;
import com.codedev.antro.compiler.frontend.modules.CompilationUnit;
import com.codedev.antro.compiler.frontend.modules.RuntimeLibrary;
import com.codedev.antro.compiler.frontend.typing.DiagnosticBag;
import com.codedev.antro.compiler.frontend.typing.SemanticModel;
import com.codedev.antro.compiler.middle.analysis.FlowChecker;
import com.codedev.antro.compiler.middle.lowering.AstLowering;
import com.codedev.antro.compiler.middle.mir.MirModule;
import com.codedev.antro.compiler.middle.optimize.Optimizer;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Builds a program from one object file per source file, so that a change only
 * costs the files that it matters to.
 *
 * @INFO: Two questions are asked for every source file:
 *   1. Did it change, or what it can see of the files that it requires? If not, 
 *      its object file is taken from the cache, and no code is made for it.
 *   2. If so, did its code change? A new comment leaves it as it was, and then 
 *      clang has nothing to do.
 *
 * @INFO: Names and types are checked in all files every time. That is quick, and
 * some rules need the whole program.
 */
final class PartBuild {

    private final List<CompilationUnit> units;
    private final SemanticModel model;
    private final RuntimeLibrary library;
    private final DiagnosticBag diagnostics;
    private final NativeBuilder builder;
    private final BuildCache cache;
    private final AstLowering lowering = new AstLowering();
    private final boolean usesActors;
    private final Map<CompilationUnit, String> interfaces = new IdentityHashMap<>();
    private boolean hasClang = false;
    private IOException noClang = null;

    /** The parts of the program in order. The file is null until there is an object file. */
    private final Map<String, Part> parts = new LinkedHashMap<>();

    private static final class Part {
        private final String key; // @INFO: null when the object file must not be found again
        private MirModule module;
        private Path object;

        private Part(String key, Path object) {
            this.key = key;
            this.object = object;
        }
    }

    PartBuild(
        List<CompilationUnit> units, SemanticModel model, RuntimeLibrary library, DiagnosticBag diagnostics, String clang
    ) throws IOException {
        this.units = units;
        this.model = model;
        this.library = library;
        this.diagnostics = diagnostics;
        this.usesActors = AstLowering.usesActors(model);
        this.builder = new NativeBuilder(clang, false, usesActors);
        this.cache = BuildCache.open();
    }

    /**
     * Lower the files that need it, and check the order in which their code runs.
     *
     * @return false when this program cannot be built in parts.
     */
    boolean prepare() throws IOException, InterruptedException {
        if (!lowering.prepareParts(units, model)) return false;
        try {
            hasClang = builder.findClang(cache);
        } catch (IOException ex) {
            noClang = ex; // @HINT: mistakes in the program are more important, so report this after them
        }

        String shared = BuildCache.hash(List.of(compilerVersion(), String.valueOf(builder.getVersion()), describeImplementations()));
        for (CompilationUnit unit : units) {
            List<String> key = new ArrayList<>(List.of("part", shared, unit.getFileName(), String.valueOf(unit == units.get(units.size() - 1))));
            Set<CompilationUnit> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            addSources(unit, seen, key);

            String hash = BuildCache.hash(key);
            Part part = new Part(hash, hasClang ? cache.find(hash, ".o") : null);
            if (part.object == null) {
                int before = diagnostics.getAll().size();
                part.module = lowering.lowerPart(unit);
                new FlowChecker(part.module, diagnostics).check();
                /* @HINT: A warning has to come back in the next build, so do the same work again then */
                if (diagnostics.getAll().size() > before) {
                    Part again = new Part(null, null);
                    again.module = part.module;
                    part = again;
                }
            }
            parts.put(unit.getFileName(), part);
        }
        return true;
    }

    /** @return the exit code of clang. */
    int build(Path executable) throws IOException, InterruptedException {
        if (noClang != null) throw noClang;
        if (!hasClang) return 1;

        Part start = new Part(null, null);
        start.module = lowering.lowerStart();
        parts.put("", start);

        ExecutorService workers = Executors.newFixedThreadPool(Math.max(1, Runtime.getRuntime().availableProcessors()));
        try {
            List<Future<BuildCache.Entry>> made = new ArrayList<>();
            List<Part> waiting = new ArrayList<>();
            for (Map.Entry<String, Part> entry : parts.entrySet()) {
                Part part = entry.getValue();
                if (part.object != null) continue;
                String code = translate(entry.getKey(), part);
                waiting.add(part);
                made.add(workers.submit(() -> builder.compile(cache, code)));
                part.module = null;
            }
            int exitCode = 0;
            for (int index = 0; index < made.size(); index++) {
                BuildCache.Entry entry = made.get(index).get();
                if (entry.file() == null) exitCode = entry.exitCode();
                Part part = waiting.get(index);
                part.object = entry.file();
                if (entry.file() != null && part.key != null) cache.put(part.key, ".o", entry.file());
            }
            if (exitCode != 0) return exitCode;
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof IOException cause) throw cause;
            throw new IllegalStateException(ex.getCause());
        } finally {
            workers.shutdownNow();
        }
        return builder.link(cache, parts.values().stream().map(part -> part.object).toList(), executable);
    }

    private String translate(String name, Part part) throws IOException {
        new Optimizer(part.module, library, false).run();
        try (LlvmIRComposer composer = new LlvmIRComposer(name.isEmpty() ? "antro.start" : name)) {
            if (name.isEmpty()) composer.generateStart(part.module); else composer.generateFrom(part.module);
            return composer.verifyAndGetIR();
        }
    }

    private void addSources(CompilationUnit unit, Set<CompilationUnit> seen, List<String> key) {
        if (!seen.add(unit)) return;
        key.add(unit.getFileName());
        /* @HINT: The first one is the file itself, and the others are what it requires, also through others */
        if (seen.size() == 1) key.addAll(unit.getSourceLines()); else key.add(interfaces.computeIfAbsent(unit, this::describe));
        for (CompilationUnit.Import required : unit.getImports()) {
            key.add(String.valueOf(required.alias()));
            if (required.unit() != null) addSources(required.unit(), seen, key);
        }
    }

    /**
     * What the code of other files can depend on: names, types and the values
     * of constants, but not what a function does. 
     */
    private String describe(CompilationUnit unit) {
        Map<String, Symbol> symbols = new TreeMap<>(unit.getGlobalScope().getSymbols());
        /* @HINT: The code of a generic function, or of one that is inherited, is made again where it is used */
        if (symbols.values().stream().anyMatch(symbol -> symbol instanceof GenericSymbol || isInherited(symbol))) {
            return String.join("\n", unit.getSourceLines());
        }

        StringBuilder text = new StringBuilder();
        if (unit.getProgram().getExport() != null) {
            unit.getProgram().getExport().getItems().forEach(item -> text.append("export ").append(item.getImage()).append('\n'));
        }
        symbols.forEach((name, symbol) -> {
            text.append(name).append(' ').append(symbol.getKind());
            switch (symbol) {
                case CallableTypeSymbol function -> text.append(' ').append(function.asValueType().getUniqueName());
                case BasicTypeSymbol constant -> {
                    text.append(' ').append(constant.getType().getUniqueName()).append(' ').append(constant.getConstantValue());
                    if (constant.getVariant() != null) text.append(" of ").append(constant.getVariant().name());
                    if (constant.getFunction() != null) text.append(" is ").append(constant.getFunction().getUniqueName());
                }
                case ComplexTypeSymbol type -> {
                    type.getMembers().forEach((field, fieldType) -> text.append("\n  ").append(field).append(' ').append(fieldType.getUniqueName()));
                    for (EnumVariant variant : type.getVariants().values()) {
                        text.append("\n  ").append(variant.name()).append(' ').append(variant.value()).append(' ').append(variant.isPublic())
                            .append(' ').append(variant.fieldNames());
                        variant.types().forEach(one -> text.append(' ').append(one.getUniqueName()));
                    }
                    if (type instanceof TraitSymbol trait) {
                        trait.getFunctions().forEach((title, function) ->
                            text.append("\n  ").append(title).append(' ').append(function.asValueType().getUniqueName()));
                    }
                }
                default -> { }
            }
            text.append('\n');
        });
        return text.toString();
    }

    private boolean isInherited(Symbol symbol) {
        if (!(symbol instanceof ImplementationSymbol parent)) return false;
        return parent.isAbstract() || parent.getCompiled().values().stream().anyMatch(member -> member instanceof GenericSymbol)
            || model.getImplementations().stream().anyMatch(one -> one != parent && one.getTree().contains(parent));
    }

    /**
     * Code that uses a trait depends on every implementation, also on those in
     * files that it doesn't require: on what they have, but not on what they do.
     */
    private String describeImplementations() {
        StringBuilder text = new StringBuilder(usesActors ? "actors\n" : "\n");
        for (ImplementationSymbol implementation : model.getImplementations()) {
            text.append(implementation.getUniqueName()).append(implementation.isActor() ? " actor" : "").append('\n');
            for (TraitSymbol trait : implementation.getAllTraits()) text.append("  on ").append(trait.getUniqueName()).append('\n');
            /* @HINT: `inherits { ... };` says which function or field of a parent counts */
            for (TraitSymbol trait : model.getImplementations().stream().flatMap(one -> one.getAllTraits().stream()).distinct().toList()) {
                if (implementation.findMissing(trait) != null) continue;
                text.append("  can be ").append(trait.getUniqueName());
                for (String name : trait.getFunctions().keySet()) {
                    implementation.findPublic(name, ImplementationSymbol::hasPublicMethod).forEach(slot -> text.append(' ').append(slot.owner().getUniqueName()));
                }
                for (String name : trait.getMembers().keySet()) {
                    implementation.findPublic(name, ImplementationSymbol::hasPublicField).forEach(slot -> text.append(' ').append(slot.owner().getUniqueName()));
                }
                text.append('\n');
            }
            for (ImplementationSymbol.Slot slot : implementation.getLayout()) {
                text.append("  ").append(slot.owner().getUniqueName()).append(' ').append(slot.name()).append(' ')
                    .append(slot.owner().getFields().get(slot.name()).type().getUniqueName()).append('\n');
            }
            List<String> functions = new ArrayList<>();
            for (Symbol member : implementation.getCompiled().values()) {
                if (member instanceof CallableTypeSymbol function) {
                    functions.add("  " + function.getUniqueName() + " " + function.asValueType().getUniqueName() + "\n");
                }
            }
            /* @HINT: `new` and `spawn` are only there after something used them, so leave them out */
            functions.stream().filter(line -> !line.contains("::new ") && !line.contains("::spawn ")).sorted().forEach(text::append);
        }
        return text.toString();
    }

    /** Another compiler can make other code from the same source. */
    private static String compilerVersion() throws IOException {
        Path place;
        try {
            place = Path.of(PartBuild.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        } catch (URISyntaxException | IllegalArgumentException | NullPointerException ex) {
            return "unknown " + System.nanoTime(); // @HINT: then nothing is found again, which is slow but never wrong
        }
        if (Files.isRegularFile(place)) return place + " " + Files.size(place) + " " + Files.getLastModifiedTime(place);
        StringBuilder text = new StringBuilder();
        try (Stream<Path> files = Files.walk(place)) {
            for (Path file : files.filter(Files::isRegularFile).sorted().toList()) {
                text.append(file).append(' ').append(Files.size(file)).append(' ').append(Files.getLastModifiedTime(file)).append('\n');
            }
        }
        return text.toString();
    }
}
