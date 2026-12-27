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
 */
public record TypeRef(Token name, List<TypeRef> arguments, List<Long> dimensions, boolean reference) {}
