package com.codedev.antro.compiler.frontend.ast.rules;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Represents a `pause` block, which holds back a panic inside a `defer` block.
 */
public final class Pause extends Stmt {
    private final Token token;
    private final Token errorName;
    private final Block body;

    public Pause(Token token, Token errorName, Block body) {
        this.token = token;
        this.errorName = errorName;
        this.body = body;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitPause(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final Token getErrorName() {
        return errorName;
    }

    public final Block getBody() {
        return body;
    }
}
