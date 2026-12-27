package com.codedev.antro.compiler.frontend.ast.rules;

import java.util.List;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Represents a struct or enum value (e.g., `Student[name = "Efosa"]`,
 * `Shape_2D:Circle[radius = 5.1]` or, where the type is known, `[name = "Efosa"]`).
 */
public final class StructLiteral extends Expr {
    private final Expr typeName;
    private final List<FieldInit> fields;
    private final Token bracket;

    public StructLiteral(Expr typeName, List<FieldInit> fields, Token bracket) {
        this.typeName = typeName;
        this.fields = List.copyOf(fields);
        this.bracket = bracket;
    }

    @Override
    public <R> R accept(Expr.Visitor<R> visitor) {
        return visitor.visitStructLiteral(this);
    }

    @Override
    public Token getAnchor() {
        return bracket;
    }

    /** Can be null. */
    public final Expr getTypeName() {
        return typeName;
    }

    public final List<FieldInit> getFields() {
        return fields;
    }

    public final Token getBracket() {
        return bracket;
    }
}
