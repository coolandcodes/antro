package com.codedev.antro.compiler.frontend.lexer;

import java.util.Objects;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * A simple class to model regular grammar tokens
 */
public class Token implements Cloneable {

    private final TokenType type;
    private final String lexeme;
    private final int line;
    private final int column;

    public Token(TokenType type, String lexeme, int line, int column) {
        this.type = type;
        this.lexeme = lexeme;
        this.line = line;
        this.column = column;
    }

    /** Copy constructor: the single place where copying logic lives. */
    private Token(Token other) {
        this(other.type, other.lexeme, other.line, other.column);
    }

    /**
     * Returns type
     */
    public final TokenType getType() {
        return this.type;
    }

    /**
     * Returns lexeme/image
     */
    public final String getImage() {
        return this.lexeme;
    }

    /**
     * Returns line number
     */
    public final int getLineNumber() {
        return this.line;
    }

    /**
     * Returns column number
     */
    public final int getColumnNumber() {
        return this.column;
    }

    @Override
    public final Token clone() {
        try {
            return (Token) super.clone();
        } catch (CloneNotSupportedException e) {
            //return new Token(this.type, this.lexeme, this.line, this.column);
            /**
             * @NOTE:
             * 
             * Idempotent: it never mutates this token, and for any token t,
             * `t.clone().equals(t)` and `t.clone().clone().equals(t.clone())` hold.
             * Covariant return, no other `CloneNotSupportedException` needed.
             */
            return new Token(this);
        }
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof Token)) return false;
        Token t = (Token) o;
        // @INFO: Value equality, which `new LexemeQueue().pushBackToken(...)` relies on
        return type == t.type
                && line == t.line
                && column == t.column
                && Objects.equals(lexeme, t.lexeme);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, lexeme, line, column);
    }

    @Override
    public final String toString() {
        return "Token kind: " + this.type +
               ", Token image: '" + this.lexeme +
               "'-> at line: " + this.line +
               "-> on column: " + this.column;
    }
}
