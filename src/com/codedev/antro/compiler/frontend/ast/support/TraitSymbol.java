package com.codedev.antro.compiler.frontend.ast.support;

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
 * A `trait`: the fields and functions that an implementation promises to have.
 * The fields are the members of the type.
 */
public final class TraitSymbol extends ComplexTypeSymbol {

    /** The trait in "actors.module" that turns an implementation into an actor. */
    public static final String ACTOR = "Actor";

    /** The trait in "actors.module" for an actor that wants to know when one that it started gave up. */
    public static final String SUPERVISOR = "Supervisor";

    /** The trait in "actors.module" that says how often an actor can panic. */
    public static final String RESTART_LIMIT = "RestartLimit";

    private final Map<String, CallableTypeSymbol> functions = new LinkedHashMap<>();
    private final boolean fromActorsModule;

    public TraitSymbol(String name, String fileName, boolean fromActorsModule) {
        super(name, Symbol.Kind.TRAIT, fileName);
        this.fromActorsModule = fromActorsModule;
    }

    public boolean defineFunction(CallableTypeSymbol function) {
        return functions.putIfAbsent(function.getName(), function) == null;
    }

    public Map<String, CallableTypeSymbol> getFunctions() {
        return functions;
    }

    public boolean isActor() {
        return fromActorsModule && getName().equals(ACTOR);
    }

    public boolean isSupervisor() {
        return fromActorsModule && getName().equals(SUPERVISOR);
    }

    public boolean isRestartLimit() {
        return fromActorsModule && getName().equals(RESTART_LIMIT);
    }

    /** The name of every field and function. */
    public List<String> getMemberNames() {
        List<String> names = new ArrayList<>(getMembers().keySet());
        names.addAll(functions.keySet());
        return names;
    }
}
