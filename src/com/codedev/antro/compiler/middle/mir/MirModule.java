package com.codedev.antro.compiler.middle.mir;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The whole program in the mid-level IR.
 */
public final class MirModule {

    private final Map<String, MirFunction> functions = new LinkedHashMap<>();
    private final List<Value.Global> globals = new ArrayList<>();
    private boolean usesActors = false;

    public void add(MirFunction function) {
        functions.put(function.getName(), function);
    }

    public Map<String, MirFunction> getFunctions() {
        return functions;
    }

    /** Null when the function belongs to the C runtime. */
    public MirFunction getFunction(String name) {
        return functions.get(name);
    }

    public List<Value.Global> getGlobals() {
        return globals;
    }

    /** Whether the program starts any actors, and so needs fibres and their checks. */
    public boolean usesActors() {
        return usesActors;
    }

    public void markActorsUsed() {
        usesActors = true;
    }
}
