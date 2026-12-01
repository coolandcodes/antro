package com.codedev.antro.compiler.frontend.typing;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * 
 */
public final class TypeMapper {

    private TypeMapper() {}

    public static TypePiece fromToken(Token token) {

        if (token == null) {
            return TypePiece.ANY;
        }

        switch (token.getType()) {

            case TYPE_INT:
                return TypePiece.INT;

            case TYPE_FLT:
                return TypePiece.FLOAT;

            case TYPE_STR:
                return TypePiece.STRING;

            case TYPE_BOOL:
                return TypePiece.BOOLEAN;

            case TYPE_NIL:
                return TypePiece.NIL;

            case TYPE_ARR:
                return TypePiece.array(TypePiece.UNKNOWN);

            default:
                return TypePiece.UNKNOWN;
        }
    }
}