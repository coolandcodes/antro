package com.codedev.antro.compiler.frontend.ast.rules;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * What a function gives back (e.g., `.int ->> .Err`). The type is null when
 * it is left out, `isVoid` is true for `void`, and `ejects` for `->> .Err`.
 */
public record ReturnSignature(TypeRef type, boolean isVoid, boolean ejects) {

    public static final ReturnSignature NONE = new ReturnSignature(null, false, false);
}
