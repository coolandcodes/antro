package com.codedev.antro.compiler.frontend.ast.vocabulary;

import java.util.concurrent.atomic.AtomicLong;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Hands out the sequential IDs of AST nodes.
 */
final class NodeSequence {
    private static final AtomicLong COUNTER = new AtomicLong();

    private NodeSequence() {}

    static String next() {
        return String.valueOf(COUNTER.incrementAndGet());
    }
}
