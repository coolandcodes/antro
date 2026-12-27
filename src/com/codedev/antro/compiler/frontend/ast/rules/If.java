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
 * Represents an if statement (e.g., `if (...) { ... } else { ... }`)
 * It stores the `if` condition, the then block (i.e. a set of statments)
 * as well as the `else` block and any `else if` conditions and block.
 */
public final class If extends Stmt {
    private final Token token;
    private final Expr condition;
    private final Block ifBranch;
    private final List<If> elseIfBranches;
    private final Block elseBranch;

    public If(Token token, Expr condition, Block ifBranch, List<If> elseIfBranches, Block elseBranch) {
        this.token = token;
        this.condition = condition;
        this.ifBranch = ifBranch;
        this.elseIfBranches = List.copyOf(elseIfBranches);
        this.elseBranch = elseBranch;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitIf(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final Expr getCondition() {
        return condition;
    }

    public final Block getIfBranch() {
        return ifBranch;
    }

    public final List<If> getElseIfBranches() {
        return elseIfBranches;
    }

    /** Can be null. */
    public final Block getElseBranch() {
        return elseBranch;
    }
}
