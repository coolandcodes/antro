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
 * Represents one source file.
 */
public final class Program extends Stmt {
    private final Token token;
    private final Module module;
    private final List<Require> requires;
    private final List<Stmt> definitions;
    private final MainBlock mainBlock;
    private final Export export;

    public Program(Token token, Module module, List<Require> requires, List<Stmt> definitions, MainBlock mainBlock, Export export) {
        this.token = token;
        this.module = module;
        this.requires = List.copyOf(requires);
        this.definitions = List.copyOf(definitions);
        this.mainBlock = mainBlock;
        this.export = export;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitProgram(this);
    }

    @Override
    public Token getAnchor() {
        return token;
    }

    public final Token getToken() {
        return token;
    }

    /** Can be null. */
    public final Module getModule() {
        return module;
    }

    public final List<Require> getRequires() {
        return requires;
    }

    public final List<Stmt> getDefinitions() {
        return definitions;
    }

    /** Can be null. */
    public final MainBlock getMainBlock() {
        return mainBlock;
    }

    /** Can be null. */
    public final Export getExport() {
        return export;
    }
}
