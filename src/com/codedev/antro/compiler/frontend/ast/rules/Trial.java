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
 * Represents a call that handles an ejected error
 * (e.g., `call: f() -> eject_on error -> use { ... }`).
 */
public final class Trial extends Expr {
    private final Expr prefix;
    private final Call callExpression;
    private final Variable ejectVariable;
    private final Block useBlock;
    private final Token arrow;

    public Trial(Expr prefix, Call callExpression, Variable ejectVariable, Block useBlock, Token arrow) {
        this.prefix = prefix;
        this.callExpression = callExpression;
        this.ejectVariable = ejectVariable;
        this.useBlock = useBlock;
        this.arrow = arrow;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitTrial(this);
    }

    @Override
    public Token getAnchor() {
        return arrow;
    }

    /** Can be null. */
    public final Expr getPrefix() {
        return prefix;
    }

    public final Call getCallExpression() {
        return callExpression;
    }

    /** Can be null. */
    public final Variable getEjectVariable() {
        return ejectVariable;
    }

    /** Can be null. */
    public final Block getUseBlock() {
        return useBlock;
    }

    public final Token getArrow() {
        return arrow;
    }
}
