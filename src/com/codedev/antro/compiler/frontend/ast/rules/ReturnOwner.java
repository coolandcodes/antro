package com.codedev.antro.compiler.frontend.ast.rules;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * What receives the value of a `retn` statement.
 */
public enum ReturnOwner {
    FUNCTION, MATCH_ARM, USE_BLOCK
}
