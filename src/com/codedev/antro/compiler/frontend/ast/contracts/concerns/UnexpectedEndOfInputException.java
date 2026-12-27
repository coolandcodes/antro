package com.codedev.antro.compiler.frontend.ast.contracts.concerns;

import com.codedev.antro.compiler.frontend.lexer.Token;

/* @INFO: `RuntimeException` inheriting from `Exception` was a weird mistake! */
/* @INFO: Also, both `RuntimeException` and `Exception` should have been abstract! */

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Custom unchecked exception thrown by the parser in the specific case where more tokens are expected yet the `EOF` token type is
 * encountered unexpectedly.
 */
public class UnexpectedEndOfInputException extends ParseException {
    private static final long serialVersionUID = 1L;

    public UnexpectedEndOfInputException(String message, Token token) {
        super(message, token);
    }
}
