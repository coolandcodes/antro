package com.codedev.antro.compiler.frontend.ast.rules;

import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.lexer.Token;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * A function without a name that is a value, as in `def (x .int) .int { retn x * 2; }`.
 * The function inside is called `def`, which is what messages say.
 */
public final class AnonymousFunction extends Expr {
    private final Function function;

    public AnonymousFunction(Function function) {
        this.function = function;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitAnonymousFunction(this);
    }

    @Override
    public Token getAnchor() {
        return function.getName();
    }

    public final Function getFunction() {
        return function;
    }
}
