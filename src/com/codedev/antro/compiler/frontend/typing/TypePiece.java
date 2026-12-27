package com.codedev.antro.compiler.frontend.typing;

import java.util.Objects;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */


/**
 * 
 */
public final class TypePiece {

    public enum Kind {

        INT,
        FLOAT,
        STRING,
        ARRAY,
        BOOLEAN,
        NIL,
        VOID,

        FUNCTION,
        CLASS,
        STRUCT,

        ANY,
        UNKNOWN
    }

    private final Kind kind;
    private final TypePiece elementType;
    private final String name;

    private TypePiece(
        Kind kind,
        TypePiece elementType,
        String name
    ) {
        this.kind = Objects.requireNonNull(kind, "Error: type kind is null");
        this.elementType = elementType;
        this.name = name;
    }

    public static final TypePiece INT =
        new TypePiece(Kind.INT, null, null);

    public static final TypePiece FLOAT =
        new TypePiece(Kind.FLOAT, null, null);

    public static final TypePiece STRING =
        new TypePiece(Kind.STRING, null, null);

    public static final TypePiece BOOLEAN =
        new TypePiece(Kind.BOOLEAN, null, null);

    public static final TypePiece NIL =
        new TypePiece(Kind.NIL, null, null);

    public static final TypePiece VOID =
        new TypePiece(Kind.VOID, null, null);

    public static final TypePiece ANY =
        new TypePiece(Kind.ANY, null, null);

    public static final TypePiece UNKNOWN =
        new TypePiece(Kind.UNKNOWN, null, null);

    public static TypePiece array(TypePiece elementType) {
        return new TypePiece(
            Kind.ARRAY,
            Objects.requireNonNull(elementType, "Error: complement type is null"),
            null
        );
    }

    public static TypePiece classType(String name) {
        return new TypePiece(Kind.CLASS, null, name);
    }

    public static TypePiece structType(String name) {
        return new TypePiece(Kind.STRUCT, null, name);
    }

    public Kind getKind() {
        return kind;
    }

    public TypePiece getElementType() {
        return elementType;
    }

    public String getName() {
        return name;
    }

    public boolean isNumeric() {
        return kind == Kind.INT || kind == Kind.FLOAT;
    }

    public boolean isUnknown() {
        return kind == Kind.UNKNOWN || kind == Kind.ANY;
    }

    @Override
    public boolean equals(Object other) {

        if (this == other) return true;

        if (!(other instanceof TypePiece)) return false;

        TypePiece that = (TypePiece) other;

        return kind == that.kind
            && Objects.equals(elementType, that.elementType)
            && Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, elementType, name);
    }

    @Override
    public String toString() {

        if (kind == Kind.ARRAY) {
            return ".arr<" + elementType + ">";
        }

        if (name != null) {
            return name;
        }

        return kind.name().toLowerCase();
    }
}