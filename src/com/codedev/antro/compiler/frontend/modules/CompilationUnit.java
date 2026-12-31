package com.codedev.antro.compiler.frontend.modules;

import java.util.ArrayList;
import java.util.List;

import com.codedev.antro.compiler.frontend.ast.rules.Program;
import com.codedev.antro.compiler.frontend.ast.support.semantics.LexicalScopeChain;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * One parsed source file, together with what it requires and exports.
 */
public final class CompilationUnit {

    /**
     * One `require` statement. Exactly one of the module name (for a part of
     * the C runtime) and the unit (for another source file) is set.
     */
    public record Import(String alias, String runtimeModule, CompilationUnit unit) {}

    private final String fileName;
    private final List<String> sourceLines;
    private final Program program;
    private final List<Import> imports = new ArrayList<>();
    private final LexicalScopeChain globalScope = new LexicalScopeChain(null);

    public CompilationUnit(String fileName, List<String> sourceLines, Program program) {
        this.fileName = fileName;
        this.sourceLines = List.copyOf(sourceLines);
        this.program = program;
    }

    /** Whether the file belongs to the standard library, which is part of the compiler. */
    public boolean isStandard() {
        return fileName.startsWith("<antro>/");
    }

    public String getFileName() {
        return fileName;
    }

    public List<String> getSourceLines() {
        return sourceLines;
    }

    public Program getProgram() {
        return program;
    }

    public List<Import> getImports() {
        return imports;
    }

    public LexicalScopeChain getGlobalScope() {
        return globalScope;
    }

    /**
     * Whether other files can use a name. Types are exported with their dot
     * (e.g., `.Student`).
     */
    public boolean exports(String name) {
        if (program.getExport() == null) return false;

        for (Token item : program.getExport().getItems()) {
            if (item.getType() == TokenType.STAR || item.getImage().equals(name)) return true;
        }
        return false;
    }

    /** Whether a name is in the list itself, and not only covered by `*`. */
    public boolean exportsByName(String name) {
        return program.getExport() != null
            && program.getExport().getItems().stream().anyMatch(item -> item.getImage().equals(name));
    }
}
