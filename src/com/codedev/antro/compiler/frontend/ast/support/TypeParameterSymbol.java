package com.codedev.antro.compiler.frontend.ast.support;

import com.codedev.antro.compiler.frontend.typing.TypePiece;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * What a type parameter such as `T` stands for in one copy of generic code.
 */
public final class TypeParameterSymbol extends Symbol {

    public TypeParameterSymbol(String name, TypePiece type) {
        super(name, Symbol.Kind.TYPE_PARAMETER, type);
    }
}
