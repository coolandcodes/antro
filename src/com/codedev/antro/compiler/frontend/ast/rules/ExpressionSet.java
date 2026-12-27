package com.codedev.antro.compiler.frontend.ast.rules;

import java.util.List;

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
 * Represents an expression used as a statement (e.g., `x += 5;`, `call: f();`).
 */
public final class ExpressionSet extends Stmt {
    private final Token token;
    private final List<Expr> expressions;

    public ExpressionSet(Token token, List<Expr> expressions) {
        this.token = token;
        this.expressions = List.copyOf(expressions);
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitExpressionSet(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final List<Expr> getExpressions() {
        return expressions;
    }
}
