package com.codedev.antro.compiler.frontend.support;

import com.codedev.antro.compiler.frontend.typing.TypePiece;
import com.codedev.antro.compiler.frontend.ast.support.Symbol;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * This represents primitive variable type declarations processed on the AST.
 */
public final class BasicTypeSymbol extends Symbol {

    private final boolean mutable;
    private final boolean initialized;

    public BasicTypeSymbol(
        String name,
        TypePiece type,
        boolean mutable,
        boolean initialized
    ) {
        super(name, Symbol.Kind.VARIABLE, type);

        this.mutable = mutable;
        this.initialized = initialized;
    }

    public boolean isMutable() {
        return mutable;
    }

    public boolean isInitialized() {
        return initialized;
    }
}