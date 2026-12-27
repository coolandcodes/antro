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
 * A Literal expression represents a constant value in the source code,
 * such as a number, a string, or a boolean (e.g., 42, "hello", or true).
 * The format is the built-in type of the literal (e.g., `.int`).
 */
public final class Literal extends Expr {
    private final Token token;
    private final Object value;
    private final String format;

    public Literal(Token token, Object value, String format) {
        this.token = token;
        this.value = value;
        this.format = format;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitLiteral(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    /** Can be null. */
    public final Object getValue() {
        return value;
    }

    public final String getFormat() {
        return format;
    }
}
