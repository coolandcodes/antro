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
 * Represents a variable access expression (e.g., `x` or `myVar`).
 * It stores the name token which is used to look up the variable.
 */
public final class Variable extends Expr {
    private final Token identifier;

    public Variable(Token identifier) {
        this.identifier = identifier;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitVariable(this);
    }

    @Override
    public Token getAnchor() {
        return identifier;
    }

    public final Token getIdentifier() {
        return identifier;
    }
}
