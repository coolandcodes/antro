package com.codedev.antro.compiler.frontend.typing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */


/**
 * 
 */
public final class TypeDiagnostic {

    public enum Severity {
        ERROR,
        WARNING
    }

    private final Severity severity;
    private final int line;
    private final int column;
    private final String message;

    public TypeDiagnostic(
        Severity severity,
        int line,
        int column,
        String message
    ) {
        this.severity = severity;
        this.line = line;
        this.column = column;
        this.message = message;
    }

    public Severity getSeverity() {
        return severity;
    }

    public int getLine() {
        return line;
    }

    public int getColumn() {
        return column;
    }

    public String getMessage() {
        return message;
    }

    @Override
    public String toString() {

        return severity + " at "
            + line + ":" + column
            + " - " + message;
    }
}