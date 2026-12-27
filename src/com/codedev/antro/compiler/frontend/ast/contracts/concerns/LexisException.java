package com.codedev.antro.compiler.frontend.ast.contracts.concerns;

/* @INFO: `RuntimeException` inheriting from `Exception` was a weird mistake! */
/* @INFO: Also, both `RuntimeException` and `Exception` should have been abstract! */

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Custom unchecked exception to carry any checked exception exposed by the tokenizer
 */
public class LexisException extends RuntimeException {
    public LexisException(String message, Throwable cause) {
        super(message);
        this.initCause(cause); 
    }
}
