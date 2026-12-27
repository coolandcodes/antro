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
 * Represents a loop over a range or an array
 * (e.g., `for (i in 0..8)`, `for (item in items)`).
 * The end is only set for a range, and is not part of it.
 */
public final class ForIn extends Stmt {
    private final Token token;
    private final Token identifier;
    private final Expr iterable;
    private final Expr rangeEnd;
    private final Block body;

    public ForIn(Token token, Token identifier, Expr iterable, Expr rangeEnd, Block body) {
        this.token = token;
        this.identifier = identifier;
        this.iterable = iterable;
        this.rangeEnd = rangeEnd;
        this.body = body;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitForIn(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final Token getIdentifier() {
        return identifier;
    }

    public final Expr getIterable() {
        return iterable;
    }

    /** Can be null. */
    public final Expr getRangeEnd() {
        return rangeEnd;
    }

    public final Block getBody() {
        return body;
    }
}
