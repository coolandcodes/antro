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
 * Represents a for loop and all its parts including the statments
 * within its body. The three parts of the header can each be empty.
 */
public final class For extends Stmt {
    private final Token token;
    private final Stmt initializer;
    private final Expr condition;
    private final Expr increment;
    private final Block body;

    public For(Token token, Stmt initializer, Expr condition, Expr increment, Block body) {
        this.token = token;
        this.initializer = initializer;
        this.condition = condition;
        this.increment = increment;
        this.body = body;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitFor(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    /** Can be null. */
    public final Stmt getInitializer() {
        return initializer;
    }

    /** Can be null. */
    public final Expr getCondition() {
        return condition;
    }

    /** Can be null. */
    public final Expr getIncrement() {
        return increment;
    }

    public final Block getBody() {
        return body;
    }
}
