package com.codedev.antro.compiler.frontend.ast.support;

import com.codedev.antro.compiler.frontend.ast.rules.Program;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * 
 */
public class ParseTree {
  private Program root = null;
  
  public ParseTree (Program prog) {
    this.root = prog;
  }
}
