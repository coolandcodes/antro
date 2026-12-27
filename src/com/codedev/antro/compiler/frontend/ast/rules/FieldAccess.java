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
 * Represents access to a field or an enum variant (e.g., `error:message`, `ShipState:SINK`).
 */
public final class FieldAccess extends Expr {
    private final Expr target;
    private final Token field;

    public FieldAccess(Expr target, Token field) {
        this.target = target;
        this.field = field;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitFieldAccess(this);
    }

    @Override
    public Token getAnchor() {
        return field;
    }

    public final Expr getTarget() {
        return target;
    }

    public final Token getField() {
        return field;
    }
}
