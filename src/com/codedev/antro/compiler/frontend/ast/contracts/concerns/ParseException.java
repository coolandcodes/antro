package com.codedev.antro.compiler.frontend.ast.contracts.concerns;

/* @INFO: Deliberately avoiding the use of `java.text.ParseException` */

/* @INFO: `RuntimeException` inheriting from `Exception` was a weird mistake! */
/* @INFO: Also, both `RuntimeException` and `Exception` should have been abstract! */

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.codedev.antro.compiler.frontend.lexer.Token;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Custom unchecked exception to accumulate multiple parsing errors.
 */
public class ParseException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    
    // @INFO: Initialized as an empty list to avoid `NullPointerException`s
    private List<Exception> exceptions = Collections.emptyList();

    private Token token = null;

    /**
     * Constructs a ParseException with only a descriptive message.
     */
    public ParseException(String message) {
        super(message);
    }

    /**
     * Constructs a ParseException for the token that broke a grammar rule.
     */
    public ParseException(String message, Token token) {
        super(message);
        this.token = token;
    }

    /**
     * Returns the token at which parsing failed. Can be null.
     */
    public final Token getToken() {
        return token;
    }

    /**
     * Sets the internal list of exceptions.
     * 
     * @param exceptions The list of collected inner exceptions
     */
    public void setExceptions(List<Exception> exceptions) {
        if (exceptions != null) {
            // @HINT: Defensive copy and make immutable to protect integrity
            this.exceptions = Collections.unmodifiableList(new ArrayList<>(exceptions));
        } else {
            this.exceptions = Collections.emptyList();
        }
    }

    /**
     * Returns an unmodifiable list of the inner exceptions.
     */
    public List<Exception> getExceptions() {
        return exceptions;
    }
}
