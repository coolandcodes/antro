package com.codedev.antro.compiler.frontend.ast.rules;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * One arm of a `match`. Exactly one of the patterns is set, and exactly one
 * of `value` and `body`.
 *
 * @param token the first token of the arm.
 * @param type a type pattern, with an optional enum variant.
 * @param literal a literal or a constant to compare with.
 * @param catchAll whether the pattern is `_`.
 */
public record MatchArm(Token token, TypeRef type, Token variant, Destructuring pattern, Expr literal, boolean catchAll, Expr value, Block body) {}
