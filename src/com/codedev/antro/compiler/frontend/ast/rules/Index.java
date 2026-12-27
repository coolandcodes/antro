package com.codedev.antro.compiler.frontend.ast.rules;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Represents access to an array element (e.g., `items[0]`).
 */
public final class Index extends Expr {
    private final Expr target;
    private final Expr position;
    private final Token bracket;

    public Index(Expr target, Expr position, Token bracket) {
        this.target = target;
        this.position = position;
        this.bracket = bracket;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitIndex(this);
    }

    @Override
    public Token getAnchor() {
        return bracket;
    }

    public final Expr getTarget() {
        return target;
    }

    public final Expr getPosition() {
        return position;
    }

    public final Token getBracket() {
        return bracket;
    }
}
