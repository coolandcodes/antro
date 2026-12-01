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
 * 
 */
public final class LexicalScopeChain {

    /* @HINT: */
    private final LexicalScopeChain parent;

    /* @HINT: symbol table slice */
    private final Map<String, Symbol> symbols = new HashMap<>();

    public LexicalScopeChain(LexicalScopeChain parent) {
        this.parent = parent;
    }

    public boolean define(Symbol symbol) {
        if (symbol == null || symbols.containsKey(symbol.getName())) {
            return false;
        }

        symbols.put(symbol.getName(), symbol);

        return true;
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