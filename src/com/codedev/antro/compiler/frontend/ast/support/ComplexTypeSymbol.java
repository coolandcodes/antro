package com.codedev.antro.compiler.frontend.support;

import java.util.HashMap;
import java.util.Map;

import com.codedev.antro.compiler.frontend.typing.TypePiece;
import com.codedev.antro.compiler.frontend.ast.support.Symbol;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * This represents class and struct declarations processed on the AST.
 */
public final class ComplexTypeSymbol extends Symbol {

    private final ComplexTypeSymbol parent;
    private final Map<String, Symbol> members =
        new HashMap<>();

    public ComplexTypeSymbol(
        String name,
        Symbol.Kind kind,
        ComplexTypeSymbol parent
    ) {
        super(
            name,
            kind,
            kind == Symbol.Kind.CLASS
                ? TypePiece.classType(name)
                : TypePiece.structType(name)
        );

        this.parent = parent;
    }

    public Symbol getParent() {
        return parent;
    }

    public void defineMember(Symbol symbol) {
        members.put(symbol.getName(), symbol);
    }

    public Symbol resolveMember(String name) {

        Symbol symbol = members.containsKey(name) 
            ? members.get(name) : null;

        if (symbol != null) {
            return symbol;
        }

        return parent != null
            ? parent.resolveMember(name)
            : null;
    }

    public Map<String, Symbol> getMembers() {
        return members;
    }
}