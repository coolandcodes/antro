package com.codedev.antro.compiler.frontend.ast.rules;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Represents `synchronize_on: x;`, `release_on: x;` and `yield_if_needed;`.
 */
public final class Synchronize extends Stmt {
    private final Token token;
    private final Expr target;

    public Synchronize(Token token, Expr target) {
        this.token = token;
        this.target = target;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitSynchronize(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    /** Can be null. */
    public final Expr getTarget() {
        return target;
    }
}
