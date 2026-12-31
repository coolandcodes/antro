package com.codedev.antro.compiler.frontend.ast.vocabulary;

import com.codedev.antro.compiler.frontend.ast.rules.ExpressionSet;
import com.codedev.antro.compiler.frontend.ast.rules.FieldDefinition;
import com.codedev.antro.compiler.frontend.ast.rules.Destructuring;
import com.codedev.antro.compiler.frontend.ast.rules.VariableDeclaration;
import com.codedev.antro.compiler.frontend.ast.rules.Block;
import com.codedev.antro.compiler.frontend.ast.rules.If;
import com.codedev.antro.compiler.frontend.ast.rules.While;
import com.codedev.antro.compiler.frontend.ast.rules.Dowhile;
import com.codedev.antro.compiler.frontend.ast.rules.For;
import com.codedev.antro.compiler.frontend.ast.rules.ForIn;
import com.codedev.antro.compiler.frontend.ast.rules.Switch;
import com.codedev.antro.compiler.frontend.ast.rules.Function;
import com.codedev.antro.compiler.frontend.ast.rules.Return;
import com.codedev.antro.compiler.frontend.ast.rules.Break;
import com.codedev.antro.compiler.frontend.ast.rules.Continue;
import com.codedev.antro.compiler.frontend.ast.rules.PanicOn;
import com.codedev.antro.compiler.frontend.ast.rules.EjectOn;
import com.codedev.antro.compiler.frontend.ast.rules.Defer;
import com.codedev.antro.compiler.frontend.ast.rules.Invariants;
import com.codedev.antro.compiler.frontend.ast.rules.Pause;
import com.codedev.antro.compiler.frontend.ast.rules.Synchronize;
import com.codedev.antro.compiler.frontend.ast.rules.Struct;
import com.codedev.antro.compiler.frontend.ast.rules.Enumeration;
import com.codedev.antro.compiler.frontend.ast.rules.Trait;
import com.codedev.antro.compiler.frontend.ast.rules.Implementation;
import com.codedev.antro.compiler.frontend.ast.rules.Require;
import com.codedev.antro.compiler.frontend.ast.rules.Module;
import com.codedev.antro.compiler.frontend.ast.rules.Export;
import com.codedev.antro.compiler.frontend.ast.rules.MainBlock;
import com.codedev.antro.compiler.frontend.ast.rules.Program;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The base of every statement in the AST. Nodes are immutable once constructed.
 */
public abstract class Stmt implements Attribution {

    private final String nodeId = NodeSequence.next();

    public interface Visitor<R> {
        R visitExpressionSet(ExpressionSet stmt);
        R visitVariableDeclaration(VariableDeclaration stmt);
        R visitDestructuring(Destructuring stmt);
        R visitBlock(Block stmt);
        R visitIf(If stmt);
        R visitWhile(While stmt);
        R visitDowhile(Dowhile stmt);
        R visitFor(For stmt);
        R visitForIn(ForIn stmt);
        R visitSwitch(Switch stmt);
        R visitFunction(Function stmt);
        R visitReturn(Return stmt);
        R visitBreak(Break stmt);
        R visitContinue(Continue stmt);
        R visitPanicOn(PanicOn stmt);
        R visitEjectOn(EjectOn stmt);
        R visitDefer(Defer stmt);
        R visitInvariants(Invariants stmt);
        R visitPause(Pause stmt);
        R visitSynchronize(Synchronize stmt);
        R visitFieldDefinition(FieldDefinition stmt);
        R visitStruct(Struct stmt);
        R visitEnumeration(Enumeration stmt);
        R visitTrait(Trait stmt);
        R visitImplementation(Implementation stmt);
        R visitRequire(Require stmt);
        R visitModule(Module stmt);
        R visitExport(Export stmt);
        R visitMainBlock(MainBlock stmt);
        R visitProgram(Program stmt);
    }

    public abstract <R> R accept(Visitor<R> visitor);

    @Override
    public String getVocabularyTitle() {
        return "com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt";
    }

    @Override
    public final String getNodeId() {
        return nodeId;
    }
}
