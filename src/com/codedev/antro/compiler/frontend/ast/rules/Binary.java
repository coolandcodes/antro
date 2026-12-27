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
 * Represents an operation on two operands (e.g., `a + b`, `x == null`).
 */
public final class Binary extends Expr {
    private final Expr left;
    private final Token operator;
    private final Expr right;

    public Binary(Expr left, Token operator, Expr right) {
        this.left = left;
        this.operator = operator;
        this.right = right;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitBinary(this);
    }

    @Override
    public Token getAnchor() {
        return operator;
    }

    public final Expr getLeft() {
        return left;
    }

    public final Token getOperator() {
        return operator;
    }

    public final Expr getRight() {
        return right;
    }
}
