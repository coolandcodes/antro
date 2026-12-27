package com.codedev.antro.compiler.frontend.ast.support;

import java.util.List;

import com.codedev.antro.compiler.frontend.typing.TypePiece;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * One item of an enum.
 *
 * @param index its position in the enum.
 * @param fieldNames the names of its payload; empty when the payload is given by position.
 * @param value the number given with `= ...`, or null.
 */
public record EnumVariant(
    ComplexTypeSymbol owner, String name, int index, boolean isPublic,
    List<String> fieldNames, List<TypePiece> types, Long value
) {}
