package com.codedev.antro.compiler.middle.mir;

import java.util.List;

import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.Symbol;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * How a struct, enum item or object lies in memory.
 *
 * @param identity what makes the type unique (its declaration or enum item).
 * @param declaration the type that the program knows; null for memory that only the compiler uses.
 * @param isActor whether the second field is the actor that the object belongs to.
 * @param fields the type of every field, with the header first.
 * @param tags the runtime tag of every field that can hold a reference, -1 for
 * `.any`, or -2 where there is nothing to count or to copy.
 */
public record TypeLayout(Object identity, ComplexTypeSymbol declaration, List<MirType> fields, List<Integer> tags, boolean isActor) {

    public static final int NO_TAG = -2;

    /** What the runtime calls the type of a function that is a value. */
    public static final ComplexTypeSymbol FUNCTION = new ComplexTypeSymbol("function", Symbol.Kind.STRUCT, null);

    /** A function without an environment. One with an environment starts the same: its type, and the address of its code. */
    public static final TypeLayout PLAIN_FUNCTION = new TypeLayout(
        "function", FUNCTION, List.of(MirType.POINTER, MirType.POINTER), List.of(NO_TAG, NO_TAG), false);

    /** Whether a field can hold a reference to a value that is counted. */
    public boolean isCounted(int index) {
        return tags.get(index) != NO_TAG;
    }

    public String name() {
        return declaration == null ? "message" : declaration.getName();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof TypeLayout that && identity == that.identity && fields.size() == that.fields.size();
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(identity);
    }
}
