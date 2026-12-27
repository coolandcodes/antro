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

    private final Map<String, CallableTypeSymbol> functions = new LinkedHashMap<>();
    private final boolean actor;

    public TraitSymbol(String name, String fileName, boolean actor) {
        super(name, Symbol.Kind.TRAIT, fileName);
        this.actor = actor;
    }

    public boolean defineFunction(CallableTypeSymbol function) {
        return functions.putIfAbsent(function.getName(), function) == null;
    }

    public Map<String, CallableTypeSymbol> getFunctions() {
        return functions;
    }

    public boolean isActor() {
        return actor;
    }

    /** The name of every field and function. */
    public List<String> getMemberNames() {
        List<String> names = new ArrayList<>(getMembers().keySet());
        names.addAll(functions.keySet());
        return names;
    }
}
