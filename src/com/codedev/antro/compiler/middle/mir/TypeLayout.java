package com.codedev.antro.compiler.middle.mir;

import java.util.List;

import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;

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
 * @param tags the runtime tag of every field, or -2 where there is nothing to 
 * copy when a value is sent to another actor.
 */
public record TypeLayout(Object identity, ComplexTypeSymbol declaration, List<MirType> fields, List<Integer> tags, boolean isActor) {

    public static final int NO_TAG = -2;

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
