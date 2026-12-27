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
 * Represents a `struct` declaration.
 */
public final class Struct extends Stmt {
    private final Token name;
    private final List<TypeParameter> typeParameters;
    private final List<FieldDeclaration> fields;

    public Struct(Token name, List<TypeParameter> typeParameters, List<FieldDeclaration> fields) {
        this.name = name;
        this.typeParameters = List.copyOf(typeParameters);
        this.fields = List.copyOf(fields);
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitStruct(this);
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

    public final List<FieldDeclaration> getFields() {
        return fields;
    }
}
