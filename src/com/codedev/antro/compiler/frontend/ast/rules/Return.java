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
 * Represents `retn`. The owner says what receives the value: the
 * function, the `match` arm or the `use` block that it is written in.
 */
public final class Return extends Stmt {
    private final Token token;
    private final Expr value;
    private final ReturnOwner owner;

    public Return(Token token, Expr value, ReturnOwner owner) {
        this.token = token;
        this.value = value;
        this.owner = owner;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitReturn(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    /** Can be null. */
    public final Expr getValue() {
        return value;
    }

    public final ReturnOwner getOwner() {
        return owner;
    }
}
