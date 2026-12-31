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
 * Represents a function or method call expression. The callee is what comes
 * before `::` (e.g., `items` in `call: items::push(1)`) and is null for a plain call.
 */
public final class Call extends Expr {
    private final Token identifier;
    private final Expr callee;
    private final List<TypeRef> typeArguments;
    private final Token closingParen;
    private final List<Expr> arguments;
    private final boolean onValue;

    public Call(Token identifier, Expr callee, List<TypeRef> typeArguments, Token closingParen, List<Expr> arguments) {
        this(identifier, callee, typeArguments, closingParen, arguments, false);
    }

    public Call(
        Token identifier, Expr callee, List<TypeRef> typeArguments, Token closingParen, List<Expr> arguments, boolean onValue
    ) {
        this.identifier = identifier;
        this.callee = callee;
        this.typeArguments = List.copyOf(typeArguments);
        this.closingParen = closingParen;
        this.arguments = List.copyOf(arguments);
        this.onValue = onValue;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitCall(this);
    }

    @Override
    public Token getAnchor() {
        return identifier;
    }

    public final Token getIdentifier() {
        return identifier;
    }

    /** Can be null. */
    public final Expr getCallee() {
        return callee;
    }

    /** Whether the callee itself is the function, as in `call: self:handler(1)` and `call: steps[0](1)`. */
    public final boolean isOnValue() {
        return onValue;
    }

    /** What stands between `<` and `>` after the name of a generic function. */
    public final List<TypeRef> getTypeArguments() {
        return typeArguments;
    }

    public final Token getClosingParen() {
        return closingParen;
    }

    public final List<Expr> getArguments() {
        return arguments;
    }
}
