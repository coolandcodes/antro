package com.codedev.antro.compiler.frontend.ast.support;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.codedev.antro.compiler.frontend.ast.rules.TypeParameter;
import com.codedev.antro.compiler.frontend.ast.support.semantics.LexicalScopeChain;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;
import com.codedev.antro.compiler.frontend.modules.CompilationUnit;
import com.codedev.antro.compiler.frontend.typing.TypePiece;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * A generic struct, enum or function. It is compiled once for every different
 * set of types that it is used with (monomorphization).
 */
public final class GenericSymbol extends Symbol {

    private final Stmt definition;
    private final List<TypeParameter> parameters;
    private final CompilationUnit unit;
    private final LexicalScopeChain scope;
    private final Map<List<TypePiece>, Symbol> copies = new HashMap<>();

    // @INFO: Set for a generic function of an implementation
    private ImplementationSymbol receiver = null;
    private ImplementationSymbol owner = null;
    private String home = "";

    /**
     * @param scope where it is defined, which is where its names are looked up.
     */
    public GenericSymbol(String name, Stmt definition, List<TypeParameter> parameters, CompilationUnit unit, LexicalScopeChain scope) {
        super(name, Symbol.Kind.GENERIC, TypePiece.UNKNOWN);
        this.definition = definition;
        this.parameters = parameters;
        this.unit = unit;
        this.scope = scope;
    }

    public GenericSymbol asMember(ImplementationSymbol self, ImplementationSymbol writtenIn) {
        this.receiver = self;
        this.owner = writtenIn;
        return this;
    }

    /** Where it is defined, when that is inside a function; otherwise empty. */
    public String getHome() {
        return home;
    }

    public void setHome(String home) {
        this.home = home + "/";
    }

    public Stmt getDefinition() {
        return definition;
    }

    public List<TypeParameter> getParameters() {
        return parameters;
    }

    public CompilationUnit getUnit() {
        return unit;
    }

    public LexicalScopeChain getScope() {
        return scope;
    }

    public Map<List<TypePiece>, Symbol> getCopies() {
        return copies;
    }

    public ImplementationSymbol getReceiver() {
        return receiver;
    }

    public ImplementationSymbol getOwner() {
        return owner;
    }
}
