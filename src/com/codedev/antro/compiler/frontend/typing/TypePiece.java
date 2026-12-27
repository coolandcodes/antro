package com.codedev.antro.compiler.frontend.typing;

import java.util.Objects;

import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The type of a value. Built-in types are shared constants; struct and enum
 * types point to their declaration, so two types with the same name in 
 * different files are never mixed up.
 */
public final class TypePiece {

    /**
     * @NOTE: The order is shared with the `ANTRO_TAG_*` constants in
     * `antro_runtime.h`. Change both together.
     */
    public enum Kind {
        NIL(".nil"), BOOLEAN(".bool"), CHAR(".char"), UINT8(".uint8"), UINT16(".uint16"), UINT32(".uint32"),
        INT(".int"), LONG(".long"), UINT64(".uint64"), FLOAT(".float"), DOUBLE(".double"),
        STRING(".str"), ARRAY(".arr"), STRUCT(".anystruct"), ENUM("enum"), ERROR(".Err"),

        ERROR_CONTEXT("error context"), VOID("void"),
        ANY(".any"), ANY_NUMBER(".anynumber"), ANY_POINTER(".anypointer"), ANY_STRUCT(".anystruct"), ANY_ARRAY(".anyarray"),
        UNKNOWN("unknown");

        private final String title;

        Kind(String title) {
            this.title = title;
        }
    }

    private final Kind kind;
    private final TypePiece elementType;
    private final long maximumSize;
    private final ComplexTypeSymbol declaration;
    private final boolean nullable;

    private TypePiece(Kind kind, TypePiece elementType, long maximumSize, ComplexTypeSymbol declaration, boolean nullable) {
        this.kind = Objects.requireNonNull(kind, "Error: type kind is null");
        this.elementType = elementType;
        this.maximumSize = maximumSize;
        this.declaration = declaration;
        this.nullable = nullable;
    }

    private static TypePiece basic(Kind kind) {
        return new TypePiece(kind, null, -1, null, false);
    }

    public static final TypePiece NIL = basic(Kind.NIL);
    public static final TypePiece BOOLEAN = basic(Kind.BOOLEAN);
    public static final TypePiece CHAR = basic(Kind.CHAR);
    public static final TypePiece UINT8 = basic(Kind.UINT8);
    public static final TypePiece UINT16 = basic(Kind.UINT16);
    public static final TypePiece UINT32 = basic(Kind.UINT32);
    public static final TypePiece INT = basic(Kind.INT);
    public static final TypePiece LONG = basic(Kind.LONG);
    public static final TypePiece UINT64 = basic(Kind.UINT64);
    public static final TypePiece FLOAT = basic(Kind.FLOAT);
    public static final TypePiece DOUBLE = basic(Kind.DOUBLE);
    public static final TypePiece STRING = basic(Kind.STRING);
    public static final TypePiece ERROR = basic(Kind.ERROR);
    public static final TypePiece ERROR_CONTEXT = basic(Kind.ERROR_CONTEXT);
    public static final TypePiece VOID = basic(Kind.VOID);
    public static final TypePiece ANY = basic(Kind.ANY);
    public static final TypePiece ANY_NUMBER = basic(Kind.ANY_NUMBER);
    public static final TypePiece ANY_POINTER = basic(Kind.ANY_POINTER);
    public static final TypePiece ANY_STRUCT = basic(Kind.ANY_STRUCT);
    public static final TypePiece ANY_ARRAY = basic(Kind.ANY_ARRAY);

    /** Stands in for the type of code that already has an error, so that it is reported once. */
    public static final TypePiece UNKNOWN = basic(Kind.UNKNOWN);

    public static TypePiece array(TypePiece elementType, long maximumSize) {
        Objects.requireNonNull(elementType, "Error: element type is null");
        return new TypePiece(Kind.ARRAY, elementType, maximumSize, null, false);
    }

    public static TypePiece struct(ComplexTypeSymbol declaration) {
        return new TypePiece(Kind.STRUCT, null, -1, declaration, false);
    }

    public static TypePiece enumeration(ComplexTypeSymbol declaration) {
        return new TypePiece(Kind.ENUM, null, -1, declaration, false);
    }

    /**
     * The same type written with a leading `&`, which can also hold null.
     */
    public TypePiece asNullable() {
        return new TypePiece(kind, elementType, maximumSize, declaration, true);
    }

    public Kind getKind() {
        return kind;
    }

    public TypePiece getElementType() {
        return elementType;
    }

    /** The largest number of elements an array can hold, or -1. */
    public long getMaximumSize() {
        return maximumSize;
    }

    public ComplexTypeSymbol getDeclaration() {
        return declaration;
    }

    public boolean is(Kind other) {
        return kind == other;
    }

    public boolean isUnknown() {
        return kind == Kind.UNKNOWN;
    }

    /** Whether the actual type is only known when the program runs. */
    public boolean isDynamic() {
        return switch (kind) {
            case ANY, ANY_NUMBER, ANY_POINTER, ANY_STRUCT, ANY_ARRAY -> true;
            default -> false;
        };
    }

    public boolean isInteger() {
        return switch (kind) {
            case CHAR, UINT8, UINT16, UINT32, INT, LONG, UINT64 -> true;
            default -> false;
        };
    }

    public boolean isSigned() {
        return kind == Kind.CHAR || kind == Kind.INT || kind == Kind.LONG;
    }

    public boolean isFloating() {
        return kind == Kind.FLOAT || kind == Kind.DOUBLE;
    }

    public boolean isNumeric() {
        return isInteger() || isFloating();
    }

    public boolean canBeNull() {
        return nullable || kind == Kind.NIL || kind == Kind.ANY || kind == Kind.ANY_POINTER;
    }

    /** The number of bits in an integer type. */
    public int getBits() {
        return switch (kind) {
            case CHAR, UINT8 -> 8;
            case UINT16 -> 16;
            case UINT32, INT -> 32;
            default -> 64;
        };
    }

    /** Whether a whole number can be stored in this type without changing it. */
    public boolean canHold(long value) {
        return switch (kind) {
            case CHAR -> value >= Byte.MIN_VALUE && value <= Byte.MAX_VALUE;
            case UINT8 -> value >= 0 && value <= 0xFF;
            case UINT16 -> value >= 0 && value <= 0xFFFF;
            case UINT32 -> value >= 0 && value <= 0xFFFFFFFFL;
            case INT -> value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
            case LONG -> true;
            case UINT64 -> value >= 0;
            case FLOAT -> Math.abs(value) <= 1L << 24;
            case DOUBLE -> Math.abs(value) <= 1L << 53;
            default -> false;
        };
    }

    /**
     * Whether every value of `source` fits in this numeric type unchanged.
     */
    public boolean canWidenFrom(TypePiece source) {
        if (!isNumeric() || !source.isNumeric() || kind == source.kind) return false;

        if (kind == Kind.DOUBLE) return source.kind == Kind.FLOAT || source.getBits() <= 32;
        if (kind == Kind.FLOAT) return source.isInteger() && source.getBits() <= 16;
        if (source.isFloating()) return false;
        if (isSigned()) return source.getBits() < getBits();
        return !source.isSigned() && source.getBits() < getBits();
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        if (!(other instanceof TypePiece that)) return false;

        return kind == that.kind
            && declaration == that.declaration
            && nullable == that.nullable
            && maximumSize == that.maximumSize
            && Objects.equals(elementType, that.elementType);
    }

    /** Whether both are the same type apart from one of them allowing null. */
    public boolean isSameApartFromNull(TypePiece that) {
        return kind == that.kind && declaration == that.declaration && maximumSize == that.maximumSize
            && Objects.equals(elementType, that.elementType);
    }

    @Override
    public int hashCode() {
        return Objects.hash(kind, elementType, System.identityHashCode(declaration), nullable, maximumSize);
    }

    @Override
    public String toString() {
        String text = switch (kind) {
            case ARRAY -> elementType + (maximumSize < 0 ? "[]" : "[=" + maximumSize + "]");
            case STRUCT, ENUM -> "." + declaration.getName();
            default -> kind.title;
        };
        return nullable ? "&" + text : text;
    }
}
