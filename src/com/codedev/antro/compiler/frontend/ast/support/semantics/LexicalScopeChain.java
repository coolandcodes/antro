package com.codedev.antro.compiler.frontend.ast.support.semantics;

import java.util.HashMap;
import java.util.Map;

import com.codedev.antro.compiler.frontend.ast.support.Symbol;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * One scope and the scopes around it. Types are kept under their name with
 * the dot in front (e.g., `.Student`), so they never clash with variables.
 */
public final class LexicalScopeChain {

    private final LexicalScopeChain parent;

    /* @HINT: symbol table slice */
    private final Map<String, Symbol> symbols = new HashMap<>();

    public LexicalScopeChain(LexicalScopeChain parent) {
        this.parent = parent;
    }

    public boolean define(Symbol symbol) {
        return define(symbol.getName(), symbol);
    }

    public boolean define(String name, Symbol symbol) {
        return symbols.putIfAbsent(name, symbol) == null;
    }

    /** Let a name of this scope stand for something else from now on. */
    public void replace(String name, Symbol symbol) {
        symbols.put(name, symbol);
    }

    public Symbol resolveLocal(String name) {
        if (symbols.containsKey(name)) {
            return symbols.get(name);
        }

        return null;
    }

    public Symbol resolve(String name) {
        Symbol symbol = resolveLocal(name);
    
        if (symbol != null) return symbol;
        if (parent != null) return parent.resolve(name);

        return null;
    }

    public LexicalScopeChain getParent() {
        return parent;
    }

    public Map<String, Symbol> getSymbols() {
        return symbols;
    }
}