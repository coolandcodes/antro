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
 * Represents an `impl` block. `init` and `entry` are held as
 * functions of that name.
 */
public final class Implementation extends Stmt {
    private final Token name;
    private final boolean isAbstract;
    private final Token traitName;
    private final List<ImplementationItem> items;

    public Implementation(Token name, boolean isAbstract, Token traitName, List<ImplementationItem> items) {
        this.name = name;
        this.isAbstract = isAbstract;
        this.traitName = traitName;
        this.items = List.copyOf(items);
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitImplementation(this);
    }

    @Override
    public Token getAnchor() {
        return name;
    }

    public final Token getName() {
        return name;
    }

    public final boolean isAbstract() {
        return isAbstract;
    }

    /** Can be null. */
    public final Token getTraitName() {
        return traitName;
    }

    public final List<ImplementationItem> getItems() {
        return items;
    }
}
