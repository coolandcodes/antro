package com.codedev.antro.compiler.frontend.typing;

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
 * Collects the problems that every analysis stage finds.
 */
public final class DiagnosticBag {

    private final List<TypeDiagnostic> diagnostics = new ArrayList<>();
    private boolean foundError = false;

    public void error(String fileName, Token token, String message) {
        error(fileName, token, message, null);
    }

    public void error(String fileName, Token token, String message, String help) {
        foundError = true;
        diagnostics.add(new TypeDiagnostic(TypeDiagnostic.Severity.ERROR, fileName, token, message, help));
    }

    public void warning(String fileName, Token token, String message, String help) {
        diagnostics.add(new TypeDiagnostic(TypeDiagnostic.Severity.WARNING, fileName, token, message, help));
    }

    public boolean hasErrors() {
        return foundError;
    }

    public List<TypeDiagnostic> getAll() {
        return Collections.unmodifiableList(diagnostics);
    }
}
