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
 * Represents a `trait` declaration.
 */
public final class Trait extends Stmt {
    private final Token name;
    private final Token inheritedName;
    private final List<Token> inheritedFields;
    private final List<FieldDeclaration> fields;
    private final List<Function> functions;

    public Trait(Token name, Token inheritedName, List<Token> inheritedFields, List<FieldDeclaration> fields, List<Function> functions) {
        this.name = name;
        this.inheritedName = inheritedName;
        this.inheritedFields = List.copyOf(inheritedFields);
        this.fields = List.copyOf(fields);
        this.functions = List.copyOf(functions);
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitTrait(this);
    }

    @Override
    public Token getAnchor() {
        return name;
    }

    public final Token getName() {
        return name;
    }

    /** Can be null. */
    public final Token getInheritedName() {
        return inheritedName;
    }

    public final List<Token> getInheritedFields() {
        return inheritedFields;
    }

    public final List<FieldDeclaration> getFields() {
        return fields;
    }

    public final List<Function> getFunctions() {
        return functions;
    }
}
