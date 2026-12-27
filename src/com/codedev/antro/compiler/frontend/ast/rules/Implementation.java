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
    private final List<Token> parentNames;
    private final List<Token> inheritedNames;
    private final List<ImplementationItem> items;

    public Implementation(Token name, boolean isAbstract, List<Token> parentNames, List<Token> inheritedNames, List<ImplementationItem> items) {
        this.name = name;
        this.isAbstract = isAbstract;
        this.parentNames = List.copyOf(parentNames);
        this.inheritedNames = List.copyOf(inheritedNames);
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

    /** The traits and abstract implementations after `on`. */
    public final List<Token> getParentNames() {
        return parentNames;
    }

    /** The names (or `*`) in the `inherits` block. */
    public final List<Token> getInheritedNames() {
        return inheritedNames;
    }

    public final List<ImplementationItem> getItems() {
        return items;
    }
}
