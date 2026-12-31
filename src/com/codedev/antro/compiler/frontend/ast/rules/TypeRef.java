package com.codedev.antro.compiler.frontend.ast.rules;

import java.util.List;

import com.codedev.antro.compiler.frontend.lexer.Token;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * A type as written in the source (e.g., `.int`, `&.Node<T>`, `.str[]`, `.uint8[=2]`).
 *
 * @param name the type token, or an identifier for a generic parameter.
 * @param arguments what is between `<` and `>`.
 * @param dimensions one entry per `[]`; the entry is the maximum size, or -1.
 * @param reference whether the type was written with a leading `&`.
 * @param signature what follows `.fn`, or null.
 * @param group the type between `(` and `)`, as in `(.fn(.int) .int)[]`, or null.
 */
public record TypeRef(
    Token name, List<TypeRef> arguments, List<Long> dimensions, boolean reference, Signature signature, TypeRef group
) {

    /**
     * The rest of a function type such as `<%IO> .fn(.str) .int ->> .Err`.
     *
     * @param result null for `void`.
     */
    public record Signature(List<TypeRef> parameters, TypeRef result, boolean ejects, boolean effectful) {}

    public TypeRef(Token name, List<TypeRef> arguments, List<Long> dimensions, boolean reference) {
        this(name, arguments, dimensions, reference, null, null);
    }
}
