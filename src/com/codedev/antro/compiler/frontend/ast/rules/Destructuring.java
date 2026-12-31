package com.codedev.antro.compiler.frontend.ast.rules;

import java.util.List;

import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;
import com.codedev.antro.compiler.frontend.lexer.Token;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * `var { id: user_id, ... } = user;` or `const [first, second] = scores;`
 *
 * @INFO: The parser already takes the pattern apart. `source` stores the value 
 * under a name that no program can write, and every part is an ordinary 
 * declaration that reads from it (or a pattern of its own). What is left for 
 * the type checker is whether the pattern fits the value.
 */
public final class Destructuring extends Stmt {
    private final Token bracket;
    private final boolean isArray;
    private final VariableDeclaration source;
    private final List<Token> names;
    private final Token rest;
    private final List<Stmt> parts;

    /**
     * @param names the fields that the pattern takes; for an array, one token for every element.
     * @param rest the `...`, or null when the pattern has to name everything.
     */
    public Destructuring(Token bracket, boolean isArray, VariableDeclaration source, List<Token> names, Token rest, List<Stmt> parts) {
        this.bracket = bracket;
        this.isArray = isArray;
        this.source = source;
        this.names = List.copyOf(names);
        this.rest = rest;
        this.parts = List.copyOf(parts);
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitDestructuring(this);
    }

    @Override
    public Token getAnchor() {
        return bracket;
    }

    public final boolean isArray() {
        return isArray;
    }

    public final VariableDeclaration getSource() {
        return source;
    }

    public final List<Token> getNames() {
        return names;
    }

    /** Can be null. */
    public final Token getRest() {
        return rest;
    }

    public final List<Stmt> getParts() {
        return parts;
    }
}
