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
 * Represents a conditional expression (e.g., `c ? a : b`).
 */
public final class Ternary extends Expr {
    private final Expr condition;
    private final Expr thenValue;
    private final Expr elseValue;
    private final Token operator;

    public Ternary(Expr condition, Expr thenValue, Expr elseValue, Token operator) {
        this.condition = condition;
        this.thenValue = thenValue;
        this.elseValue = elseValue;
        this.operator = operator;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitTernary(this);
    }

    @Override
    public Token getAnchor() {
        return operator;
    }

    public final Expr getCondition() {
        return condition;
    }

    public final Expr getThenValue() {
        return thenValue;
    }

    public final Expr getElseValue() {
        return elseValue;
    }

    public final Token getOperator() {
        return operator;
    }
}
