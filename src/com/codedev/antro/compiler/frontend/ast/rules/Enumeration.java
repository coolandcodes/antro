package com.codedev.antro.compiler.frontend.ast.rules;

import java.util.List;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Represents an `enum` declaration.
 */
public final class Enumeration extends Stmt {
    private final Token name;
    private final List<TypeParameter> typeParameters;
    private final List<EnumItem> items;

    public Enumeration(Token name, List<TypeParameter> typeParameters, List<EnumItem> items) {
        this.name = name;
        this.typeParameters = List.copyOf(typeParameters);
        this.items = List.copyOf(items);
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitEnumeration(this);
    }

    @Override
    public Token getAnchor() {
        return name;
    }

    public final Token getName() {
        return name;
    }

    public final List<TypeParameter> getTypeParameters() {
        return typeParameters;
    }

    public final List<EnumItem> getItems() {
        return items;
    }
}
