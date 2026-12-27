package com.codedev.antro.compiler.frontend.ast.rules;

import java.util.List;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Represents a `match` expression, usable as a statement or as a value.
 */
public final class Match extends Expr {
    private final Token token;
    private final Variable subject;
    private final TypeRef subjectType;
    private final Token variant;
    private final List<MatchArm> arms;

    public Match(Token token, Variable subject, TypeRef subjectType, Token variant, List<MatchArm> arms) {
        this.token = token;
        this.subject = subject;
        this.subjectType = subjectType;
        this.variant = variant;
        this.arms = List.copyOf(arms);
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitMatch(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final Variable getSubject() {
        return subject;
    }

    public final TypeRef getSubjectType() {
        return subjectType;
    }

    /** Can be null. */
    public final Token getVariant() {
        return variant;
    }

    public final List<MatchArm> getArms() {
        return arms;
    }
}
