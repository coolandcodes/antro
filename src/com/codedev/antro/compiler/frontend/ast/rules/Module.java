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
 * Represents `package: "name";`.
 */
public final class Module extends Stmt {
    private final Token path;

    public Module(Token path) {
        this.path = path;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitModule(this);
    }

    @Override
    public Token getAnchor() {
        return path;
    }

    public final Token getPath() {
        return path;
    }
}
