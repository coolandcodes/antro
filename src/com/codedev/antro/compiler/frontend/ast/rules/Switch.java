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
 * Represents a `switch` statement. Each case holds all the labels that lead to it.
 */
public final class Switch extends Stmt {
    private final Token token;
    private final Expr expression;
    private final List<SwitchCase> caseBranches;
    private final Block defaultBranch;

    public Switch(Token token, Expr expression, List<SwitchCase> caseBranches, Block defaultBranch) {
        this.token = token;
        this.expression = expression;
        this.caseBranches = List.copyOf(caseBranches);
        this.defaultBranch = defaultBranch;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitSwitch(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final Expr getExpression() {
        return expression;
    }

    public final List<SwitchCase> getCaseBranches() {
        return caseBranches;
    }

    /** Can be null. */
    public final Block getDefaultBranch() {
        return defaultBranch;
    }
}
