package com.codedev.antro.compiler.frontend.ast.support;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.codedev.antro.compiler.frontend.typing.TypePiece;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * This represents struct and enum declarations processed on the AST.
 */
public class ComplexTypeSymbol extends Symbol {

    // @INFO: In the order of declaration, which is also the order in memory
    private final Map<String, TypePiece> members = new LinkedHashMap<>();
    private final Map<String, EnumVariant> variants = new LinkedHashMap<>();
    private final String fileName;

    // @INFO: Set when this is a copy of a generic type
    private GenericSymbol origin = null;
    private List<TypePiece> typeArguments = List.of();

    public ComplexTypeSymbol(String name, Symbol.Kind kind, String fileName) {
        super(name, kind, null);
        this.fileName = fileName;
        this.type = kind == Symbol.Kind.ENUM ? TypePiece.enumeration(this) : TypePiece.struct(this);
    }

    public boolean defineMember(String memberName, TypePiece memberType) {
        return members.putIfAbsent(memberName, memberType) == null;
    }

    public TypePiece resolveMember(String memberName) {
        return members.get(memberName);
    }

    public Map<String, TypePiece> getMembers() {
        return members;
    }

    public boolean defineVariant(EnumVariant variant) {
        return variants.putIfAbsent(variant.name(), variant) == null;
    }

    public EnumVariant resolveVariant(String variantName) {
        return variants.get(variantName);
    }

    public Map<String, EnumVariant> getVariants() {
        return variants;
    }

    public void setOrigin(GenericSymbol generic, List<TypePiece> arguments) {
        this.origin = generic;
        this.typeArguments = List.copyOf(arguments);
    }

    /** The generic type that this is a copy of, or null. */
    public GenericSymbol getOrigin() {
        return origin;
    }

    public List<TypePiece> getTypeArguments() {
        return typeArguments;
    }

    public String getFileName() {
        return fileName;
    }
}
