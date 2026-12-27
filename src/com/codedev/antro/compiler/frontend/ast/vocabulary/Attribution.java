package com.codedev.antro.compiler.frontend.ast.vocabulary;

import com.codedev.antro.compiler.frontend.lexer.Token;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * What every AST node can say about itself.
 */
public interface Attribution {
    String getVocabularyTitle();

    /**
     * The unique, sequential ID of the node. Later stages key what they find 
     * out about a node by this ID and never write to the node itself.
     */
    String getNodeId();

    /**
     * The token that stands for the node in error messages.
     */
    Token getAnchor();
}
