package com.codedev.antro.compiler.frontend.ast.vocabulary;

import com.codedev.antro.compiler.frontend.ast.rules.AnonymousFunction;
import com.codedev.antro.compiler.frontend.ast.rules.Binary;
import com.codedev.antro.compiler.frontend.ast.rules.Unary;
import com.codedev.antro.compiler.frontend.ast.rules.Literal;
import com.codedev.antro.compiler.frontend.ast.rules.FormattedString;
import com.codedev.antro.compiler.frontend.ast.rules.Variable;
import com.codedev.antro.compiler.frontend.ast.rules.FieldAccess;
import com.codedev.antro.compiler.frontend.ast.rules.Index;
import com.codedev.antro.compiler.frontend.ast.rules.Assignment;
import com.codedev.antro.compiler.frontend.ast.rules.Ternary;
import com.codedev.antro.compiler.frontend.ast.rules.Call;
import com.codedev.antro.compiler.frontend.ast.rules.Trial;
import com.codedev.antro.compiler.frontend.ast.rules.ArrayLiteral;
import com.codedev.antro.compiler.frontend.ast.rules.StructLiteral;
import com.codedev.antro.compiler.frontend.ast.rules.Match;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The base of every expression in the AST. Nodes are immutable once constructed.
 */
public abstract class Expr implements Attribution {

    private final String nodeId = NodeSequence.next();

    public interface Visitor<R> {
        R visitBinary(Binary expr);
        R visitUnary(Unary expr);
        R visitLiteral(Literal expr);
        R visitFormattedString(FormattedString expr);
        R visitVariable(Variable expr);
        R visitFieldAccess(FieldAccess expr);
        R visitIndex(Index expr);
        R visitAssignment(Assignment expr);
        R visitTernary(Ternary expr);
        R visitCall(Call expr);
        R visitTrial(Trial expr);
        R visitArrayLiteral(ArrayLiteral expr);
        R visitStructLiteral(StructLiteral expr);
        R visitMatch(Match expr);
        R visitAnonymousFunction(AnonymousFunction expr);
    }

    public abstract <R> R accept(Visitor<R> visitor);

    @Override
    public String getVocabularyTitle() {
        return "com.codedev.antro.compiler.frontend.ast.vocabulary.Expr";
    }

    @Override
    public final String getNodeId() {
        return nodeId;
    }
}
