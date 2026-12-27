package com.codedev.antro.compiler.frontend.ast.rules;

import java.util.List;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Represents the entry point: `begin: (void) ... end;`.
 */
public final class MainBlock extends Stmt {
    private final Token token;
    private final List<Parameter> parameters;
    private final ReturnSignature returnSignature;
    private final Block body;

    public MainBlock(Token token, List<Parameter> parameters, ReturnSignature returnSignature, Block body) {
        this.token = token;
        this.parameters = List.copyOf(parameters);
        this.returnSignature = returnSignature;
        this.body = body;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitMainBlock(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    public final List<Parameter> getParameters() {
        return parameters;
    }

    public final ReturnSignature getReturnSignature() {
        return returnSignature;
    }

    public final Block getBody() {
        return body;
    }
}
