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
 * Represents `require: "module/path" as name;`.
 */
public final class Require extends Stmt {
    private final Token path;
    private final Token alias;

    public Require(Token path, Token alias) {
        this.path = path;
        this.alias = alias;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitRequire(this);
    }

    @Override
    public Token getAnchor() {
        return path;
    }

    public final Token getPath() {
        return path;
    }

    /** Can be null. */
    public final Token getAlias() {
        return alias;
    }
}
