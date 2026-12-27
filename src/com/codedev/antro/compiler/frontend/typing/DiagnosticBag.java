package com.codedev.antro.compiler.frontend.typing;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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
    private final Set<String> seen = new HashSet<>();
    private boolean foundError = false;

    public void error(String fileName, Token token, String message) {
        error(fileName, token, message, null);
    }

    public void error(String fileName, Token token, String message, String help) {
        foundError = true;
        add(new TypeDiagnostic(TypeDiagnostic.Severity.ERROR, fileName, token, message, help));
    }

    public void warning(String fileName, Token token, String message, String help) {
        add(new TypeDiagnostic(TypeDiagnostic.Severity.WARNING, fileName, token, message, help));
    }

    /** @HINT: Code that is compiled more than once has the same problem in every copy; report it once. */
    private void add(TypeDiagnostic diagnostic) {
        String key = diagnostic.getSeverity() + ":" + diagnostic.getFileName() + ":" + diagnostic.getLine() + ":"
            + diagnostic.getColumn() + ":" + diagnostic.getMessage();
        if (seen.add(key)) diagnostics.add(diagnostic);
    }

    public boolean hasErrors() {
        return foundError;
    }

    public List<TypeDiagnostic> getAll() {
        return Collections.unmodifiableList(diagnostics);
    }
}
