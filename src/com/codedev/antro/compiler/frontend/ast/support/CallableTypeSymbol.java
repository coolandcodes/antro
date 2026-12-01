package com.codedev.antro.compiler.frontend.support;

import java.util.List;
import java.util.ArrayList;

import com.codedev.antro.compiler.frontend.typing.TypePiece;
import com.codedev.antro.compiler.frontend.ast.support.Symbol;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * This represents funnction definitions processed on the AST.
 */
public final class CallableTypeSymbol extends Symbol {

    private final List<TypePiece> parameterTypes;
    private final TypePiece returnType;

    public CallableTypeSymbol(
        String name,
        List<TypePiece> parameterTypes,
        TypePiece returnType
    ) {
        super(name, Symbol.Kind.FUNCTION, TypePiece.UNKNOWN);

        this.parameterTypes =
            new ArrayList<>(parameterTypes);

        this.returnType = returnType;
    }

    public List<TypePiece> getParameterTypes() {
        return parameterTypes;
    }

    public TypePiece getReturnType() {
        return returnType;
    }

    public int getArity() {
        return parameterTypes.size();
    }
}