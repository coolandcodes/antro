package com.codedev.antro.compiler.frontend.ast.rules;

import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * A field that `init` gives its first value, as in `priv |> age = $age;`.
 */
public final class FieldDefinition extends Stmt {
    private final Token visibility;
    private final Token name;
    private final TypeRef type;
    private final Expr value;

    public FieldDefinition(Token visibility, Token name, TypeRef type, Expr value) {
        this.visibility = visibility;
        this.name = name;
        this.type = type;
        this.value = value;
    }

    @Override
    public <R> R accept(Stmt.Visitor<R> visitor) {
        return visitor.visitFieldDefinition(this);
    }

    @Override
    public Token getAnchor() {
        return name;
    }

    public final boolean isPublic() {
        return visibility.getImage().equals("publ");
    }

    public final Token getName() {
        return name;
    }

    /** Null when the type is that of the value. */
    public final TypeRef getType() {
        return type;
    }

    public final Expr getValue() {
        return value;
    }
}
