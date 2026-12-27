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
 * Represents an operation on one operand (e.g., `!x`, `-x`, `++i`, `i++`).
 */
public final class Unary extends Expr {
    private final Token operator;
    private final Expr right;
    private final boolean postfix;

    public Unary(Token operator, Expr right, boolean postfix) {
        this.operator = operator;
        this.right = right;
        this.postfix = postfix;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitUnary(this);
    }

    @Override
    public Token getAnchor() {
        return operator;
    }

    public final Token getOperator() {
        return operator;
    }

    public final Expr getRight() {
        return right;
    }

    public final boolean isPostfix() {
        return postfix;
    }
}
