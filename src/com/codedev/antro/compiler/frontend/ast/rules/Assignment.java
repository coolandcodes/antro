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
 * Represents an assignment expression (e.g., x = 5, x:y += 2).
 */
public final class Assignment extends Expr {
    private final Expr left;
    private final Token operator;
    private final Expr right;

    public Assignment(Expr left, Token operator, Expr right) {
        this.left = left;
        this.operator = operator;
        this.right = right;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitAssignment(this);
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
