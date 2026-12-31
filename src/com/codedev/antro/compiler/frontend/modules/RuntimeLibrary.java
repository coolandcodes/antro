package com.codedev.antro.compiler.frontend.modules;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;

import java.nio.charset.StandardCharsets;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.typing.TypePiece;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * What the C runtime offers to Antro code, read from `signatures.txt`.
 */
public final class RuntimeLibrary {

    private static final String SIGNATURES = "/runtime/signatures.txt";

    private static final Map<String, TypePiece> TYPES = Map.ofEntries(
        Map.entry("void", TypePiece.VOID),
        Map.entry(".any", TypePiece.ANY),
        Map.entry(".str", TypePiece.STRING),
        Map.entry(".bool", TypePiece.BOOLEAN),
        Map.entry(".char", TypePiece.CHAR),
        Map.entry(".int", TypePiece.INT),
        Map.entry(".long", TypePiece.LONG),
        Map.entry(".double", TypePiece.DOUBLE),
        Map.entry(".Err", TypePiece.ERROR),
        Map.entry(".int[]", TypePiece.array(TypePiece.INT, -1)),
        Map.entry(".str[]", TypePiece.array(TypePiece.STRING, -1)),
        Map.entry(".Err[]", TypePiece.array(TypePiece.ERROR, -1))
    );

    private final Map<String, CallableTypeSymbol> functions = new HashMap<>();
    private final Map<String, CallableTypeSymbol.RuntimeBinding> bindings = new HashMap<>();
    private final Set<String> moduleNames = new HashSet<>();

    public RuntimeLibrary() {
        try (InputStream stream = RuntimeLibrary.class.getResourceAsStream(SIGNATURES)) {
            if (stream == null) {
                throw new IllegalStateException("The compiler is missing its runtime files: " + SIGNATURES);
            }
            BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.isBlank() && !line.startsWith("#")) define(line);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private void define(String line) {
        String[] parts = line.split("\\|", -1);
        String module = parts[0].trim();
        String name = parts[1].trim();
        List<TypePiece> parameters = new ArrayList<>();
        for (String type : parts[2].trim().split(" ")) {
            if (!type.isEmpty()) parameters.add(typeOf(type));
        }
        TypePiece result = typeOf(parts[3].trim());
        Set<String> flags = Set.of(parts[4].trim().split(" "));
        String symbol = parts[5].trim();

        String moduleName = module.equals("core") ? null : module;
        if (moduleName != null) moduleNames.add(moduleName);

        boolean effectful = flags.contains("io");
        if (flags.contains("fails")) {
            define("UNSAFE_" + name, parameters, result, true,
                new CallableTypeSymbol.RuntimeBinding(moduleName, symbol, effectful, false, true));
            define("FATAL_" + name, parameters, result, false,
                new CallableTypeSymbol.RuntimeBinding(moduleName, symbol, effectful, true, true));
        } else {
            define(name, parameters, result, false,
                new CallableTypeSymbol.RuntimeBinding(moduleName, symbol, effectful, flags.contains("panics"), false));
        }
    }

    private void define(
        String name, List<TypePiece> parameters, TypePiece result, boolean ejects, CallableTypeSymbol.RuntimeBinding binding
    ) {
        bindings.putIfAbsent(binding.symbolName(), binding.fails()
            ? new CallableTypeSymbol.RuntimeBinding(binding.moduleName(), binding.symbolName(), binding.effectful(), false, true) : binding);
        functions.put(name, new CallableTypeSymbol(name, parameters, result, ejects, null, null, binding));
    }

    private TypePiece typeOf(String text) {
        TypePiece type = TYPES.get(text);
        if (type == null) throw new IllegalStateException("Unknown type in " + SIGNATURES + ": " + text);
        return type;
    }

    /** Whether a C function is known here and never starts a panic. */
    public boolean isHarmless(String symbol) {
        return bindings.containsKey(symbol) && !bindings.get(symbol).panics();
    }

    /** Whether a C function only works out a result from its arguments, apart from a possible panic. */
    public boolean isPure(String symbol) {
        CallableTypeSymbol.RuntimeBinding binding = bindings.get(symbol);
        return binding != null && !binding.effectful() && !binding.fails() && !symbol.startsWith("antro_random")
            && ("sys.module/str".equals(binding.moduleName()) || "sys.module/math".equals(binding.moduleName()));
    }

    public boolean hasModule(String name) {
        return moduleNames.contains(name);
    }

    /**
     * @param name a plain name, or a name with the type that it is called on 
     * (e.g., `str::trim`).
     */
    public CallableTypeSymbol resolve(String name) {
        return functions.get(name);
    }
}
