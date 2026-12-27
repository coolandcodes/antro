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
 * Represents a `do ... while` loop.
 */
public final class DoWhile extends Stmt {
    private final Token token;
    private final Block body;
    private final Expr condition;

    public DoWhile(Token token, Block body, Expr condition) {
        this.token = token;
        this.body = body;
        this.condition = condition;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitDoWhile(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final Block getBody() {
        return body;
    }

    public final Expr getCondition() {
        return condition;
    }
}
