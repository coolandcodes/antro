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
 * Represents a function definition (e.g., `def: doSomething() { ... };` ).
 * It stores the name of the function being defined as well as
 * the list of parameters and the set of statements that make up
 * the body of the function definition.
 */
public final class Function extends Stmt {
    private final Token name;
    private final List<TypeParameter> typeParameters;
    private final List<Parameter> parameters;
    private final ReturnSignature returnSignature;
    private final Block body;
    private final boolean global;
    private final boolean effectMarked;

    public Function(
        Token name, List<TypeParameter> typeParameters, List<Parameter> parameters, ReturnSignature returnSignature, Block body,
        boolean global, boolean effectMarked
    ) {
        this.name = name;
        this.typeParameters = List.copyOf(typeParameters);
        this.parameters = List.copyOf(parameters);
        this.returnSignature = returnSignature;
        this.body = body;
        this.global = global;
        this.effectMarked = effectMarked;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitFunction(this);
    }

    @Override
    public Token getAnchor() {
        return name;
    }

    public final Token getName() {
        return name;
    }

    /** Empty unless the function is generic. */
    public final List<TypeParameter> getTypeParameters() {
        return typeParameters;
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

    public final boolean isGlobal() {
        return global;
    }

    public final boolean isEffectMarked() {
        return effectMarked;
    }
}
