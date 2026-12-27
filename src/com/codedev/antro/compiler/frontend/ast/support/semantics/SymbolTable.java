package com.codedev.antro.compiler.frontend.ast.support.semantics;

import java.util.HashMap;
import java.util.Map;

import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */


/**
 * 
 */
public final class SymbolTable {

    private final LexicalScopeChain globalScope =
        new LexicalScopeChain(null);

    private final Map<String, CallableTypeSymbol> functions =
        new HashMap<>();

    private final Map<String, BasicTypeSymbol> bTypes =
        new HashMap<>();

    private final Map<String, ComplexTypeSymbol> cTypes =
        new HashMap<>();

    public LexicalScopeChain getGlobalScope() {
        return globalScope;
    }

    public boolean defineFunction(CallableTypeSymbol function) {

        if (functions.containsKey(function.getName())) {
            return false;
        }

        functions.put(function.getName(), function);

        return true;
    }

    public CallableTypeSymbol resolveFunction(String name) {
        return functions.get(name);
    }

    public boolean defineBasicType(BasicTypeSymbol bType) {

        if (bTypes.containsKey(bType.getName())) {
            return false;
        }

        bTypes.put(bType.getName(), bType);

        return true;
    }

    public boolean defineComplexType(ComplexTypeSymbol cType) {

        if (cTypes.containsKey(cType.getName())) {
            return false;
        }

        cTypes.put(cType.getName(), cType);

        return true;
    }

    public BasicTypeSymbol resolveBasicType(String name) {
        return bTypes.get(name);
    }

    public ComplexTypeSymbol resolveComplexType(String name) {
        return cTypes.get(name);
    }

    public Map<String, CallableTypeSymbol> getFunctions() {
        return functions;
    }

    public Map<String, BasicTypeSymbol> getTypes() {
        return bTypes;
    }

    public Map<String, ComplexTypeSymbol> getTypes() {
        return cTypes;
    }
}