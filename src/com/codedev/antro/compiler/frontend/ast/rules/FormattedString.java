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
 * Represents a formatted string (e.g., f"{x} items"): string literals
 * and the embedded expressions, in order.
 */
public final class FormattedString extends Expr {
    private final Token token;
    private final List<Expr> parts;

    public FormattedString(Token token, List<Expr> parts) {
        this.token = token;
        this.parts = List.copyOf(parts);
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitFormattedString(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final List<Expr> getParts() {
        return parts;
    }
}
