package com.codedev.antro.compiler.frontend.ast.support;

import com.codedev.antro.compiler.frontend.typing.TypePiece;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Common symbol abstraction for variables, functions, classes and structs.
 */
public abstract class Symbol {

    public enum Kind {
        VARIABLE,
        PARAMETER,
        FUNCTION,
        CLASS,
        STRUCT,
        FIELD
    }

    protected final String name;
    protected final Kind kind;
    protected final TypePiece type;

    protected Symbol(
        String name,
        Kind kind,
        TypePiece type
    ) {
        this.name = name;
        this.kind = kind;
        this.type = type;
    }

    public String getName() {
        return name;
    }

    public Kind getKind() {
        return kind;
    }

    public TypePiece getType() {
        return type;
    }
}