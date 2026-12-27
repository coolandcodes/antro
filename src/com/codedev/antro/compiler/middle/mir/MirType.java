package com.codedev.antro.compiler.middle.mir;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The type of a value in the mid-level IR. By now only the size and the way a 
 * value is passed matter; `.str`, arrays and structs are all just pointers.
 *
 * @param inner the type of the value in a `PAIR` (a value with an error).
 */
public record MirType(Kind kind, MirType inner) {

    public enum Kind { VOID, I1, I8, I16, I32, I64, F32, F64, POINTER, ANY, PAIR }

    public static final MirType VOID = new MirType(Kind.VOID, null);
    public static final MirType I1 = new MirType(Kind.I1, null);
    public static final MirType I8 = new MirType(Kind.I8, null);
    public static final MirType I16 = new MirType(Kind.I16, null);
    public static final MirType I32 = new MirType(Kind.I32, null);
    public static final MirType I64 = new MirType(Kind.I64, null);
    public static final MirType F32 = new MirType(Kind.F32, null);
    public static final MirType F64 = new MirType(Kind.F64, null);
    public static final MirType POINTER = new MirType(Kind.POINTER, null);
    public static final MirType ANY = new MirType(Kind.ANY, null);

    public static MirType pairOf(MirType value) {
        return new MirType(Kind.PAIR, value);
    }

    public boolean isInteger() {
        return kind.ordinal() >= Kind.I1.ordinal() && kind.ordinal() <= Kind.I64.ordinal();
    }

    public boolean isFloating() {
        return kind == Kind.F32 || kind == Kind.F64;
    }

    public int bits() {
        return switch (kind) {
            case I1 -> 1;
            case I8 -> 8;
            case I16 -> 16;
            case I32, F32 -> 32;
            default -> 64;
        };
    }

    @Override
    public String toString() {
        return kind == Kind.PAIR ? "(" + inner + ", error)" : kind.name().toLowerCase();
    }
}
