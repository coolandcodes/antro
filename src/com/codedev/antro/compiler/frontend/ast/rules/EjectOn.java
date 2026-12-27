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
 * Represents `eject_on error;` as a statement of its own.
 */
public final class EjectOn extends Stmt {
    private final Token token;
    private final Variable errorVariable;

    public EjectOn(Token token, Variable errorVariable) {
        this.token = token;
        this.errorVariable = errorVariable;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitEjectOn(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final Variable getErrorVariable() {
        return errorVariable;
    }
}
