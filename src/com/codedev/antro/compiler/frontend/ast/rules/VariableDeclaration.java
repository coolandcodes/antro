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
 * Represents `var`, `const` and `def` value declarations
 * (e.g., `var x .int = 1, y;`, `def: MAX 200;`).
 */
public final class VariableDeclaration extends Stmt {
    private final Token keyword;
    private final boolean isStatic;
    private final List<Declarator> declarators;

    public VariableDeclaration(Token keyword, boolean isStatic, List<Declarator> declarators) {
        this.keyword = keyword;
        this.isStatic = isStatic;
        this.declarators = List.copyOf(declarators);
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitVariableDeclaration(this);
    }

    @Override
    public Token getAnchor() {
        return keyword;
    }

    public final Token getKeyword() {
        return keyword;
    }

    public final boolean isStatic() {
        return isStatic;
    }

    public final List<Declarator> getDeclarators() {
        return declarators;
    }
}
