package com.codedev.antro.compiler.frontend.ast.rules;

import java.util.List;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Represents an array (e.g., `@{1, 2, 3}` or the empty array `[]`).
 */
public final class ArrayLiteral extends Expr {
    private final Token token;
    private final List<Expr> elements;

    public ArrayLiteral(Token token, List<Expr> elements) {
        this.token = token;
        this.elements = List.copyOf(elements);
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitArrayLiteral(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final List<Expr> getElements() {
        return elements;
    }
}
