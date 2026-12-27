package com.codedev.antro.compiler.frontend.ast.support;

import com.codedev.antro.compiler.frontend.ast.rules.Program;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The result of parsing one source file.
 */
public class ParseTree {
  private final Program root;
  
  public ParseTree (Program prog) {
    this.root = prog;
  }

  public final Program getRoot () {
    return root;
  }
}
