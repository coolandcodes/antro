package com.codedev.antro.compiler.frontend.ast;

import com.codedev.antro.compiler.frontend.ast.rules.*;
import com.codedev.antro.compiler.frontend.ast.rules.Module;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Visits a whole subtree in source order. An analysis extends this class and
 * overrides only the nodes that it cares about.
 */
public class StatementSubTreeResolver implements Stmt.Visitor<Void>, Expr.Visitor<Void> {

    protected final void walk(Stmt stmt) {
        if (stmt != null) stmt.accept(this);
    }

    protected final void walk(Expr expr) {
        if (expr != null) expr.accept(this);
    }

    @Override
    public Void visitBinary(Binary expr) {
        walk(expr.getLeft());
        walk(expr.getRight());
        return null;
    }

    @Override
    public Void visitUnary(Unary expr) {
        walk(expr.getRight());
        return null;
    }

    @Override
    public Void visitLiteral(Literal expr) {
        return null;
    }

    @Override
    public Void visitFormattedString(FormattedString expr) {
        for (Expr child : expr.getParts()) walk(child);
        return null;
    }

    @Override
    public Void visitVariable(Variable expr) {
        return null;
    }

    @Override
    public Void visitFieldAccess(FieldAccess expr) {
        walk(expr.getTarget());
        return null;
    }

    @Override
    public Void visitIndex(Index expr) {
        walk(expr.getTarget());
        walk(expr.getPosition());
        return null;
    }

    @Override
    public Void visitAssignment(Assignment expr) {
        walk(expr.getLeft());
        walk(expr.getRight());
        return null;
    }

    @Override
    public Void visitTernary(Ternary expr) {
        walk(expr.getCondition());
        walk(expr.getThenValue());
        walk(expr.getElseValue());
        return null;
    }

    @Override
    public Void visitCall(Call expr) {
        walk(expr.getCallee());
        for (Expr child : expr.getArguments()) walk(child);
        return null;
    }

    @Override
    public Void visitTrial(Trial expr) {
        walk(expr.getPrefix());
        walk(expr.getCallExpression());
        walk(expr.getEjectVariable());
        walk(expr.getUseBlock());
        return null;
    }

    @Override
    public Void visitArrayLiteral(ArrayLiteral expr) {
        for (Expr child : expr.getElements()) walk(child);
        return null;
    }

    @Override
    public Void visitStructLiteral(StructLiteral expr) {
        walk(expr.getTypeName());
        for (FieldInit field : expr.getFields()) walk(field.value());
        return null;
    }

    @Override
    public Void visitMatch(Match expr) {
        walk(expr.getSubject());
        for (MatchArm arm : expr.getArms()) {
            walk(arm.literal());
            walk(arm.pattern());
            walk(arm.value());
            walk(arm.body());
        }
        return null;
    }

    /** @HINT: Goes through `visitFunction`, so that whoever leaves out local functions leaves these out too. */
    @Override
    public Void visitAnonymousFunction(AnonymousFunction expr) {
        return visitFunction(expr.getFunction());
    }

    @Override
    public Void visitExpressionSet(ExpressionSet stmt) {
        for (Expr child : stmt.getExpressions()) walk(child);
        return null;
    }

    @Override
    public Void visitVariableDeclaration(VariableDeclaration stmt) {
        for (Declarator declarator : stmt.getDeclarators()) walk(declarator.value());
        return null;
    }

    @Override
    public Void visitDestructuring(Destructuring stmt) {
        walk(stmt.getSource());
        for (Stmt part : stmt.getParts()) walk(part);
        return null;
    }

    @Override
    public Void visitBlock(Block stmt) {
        for (Stmt child : stmt.getStatements()) walk(child);
        return null;
    }

    @Override
    public Void visitIf(If stmt) {
        walk(stmt.getCondition());
        walk(stmt.getIfBranch());
        for (If child : stmt.getElseIfBranches()) walk(child);
        walk(stmt.getElseBranch());
        return null;
    }

    @Override
    public Void visitWhile(While stmt) {
        walk(stmt.getCondition());
        walk(stmt.getBody());
        return null;
    }

    @Override
    public Void visitDowhile(Dowhile stmt) {
        walk(stmt.getBody());
        walk(stmt.getCondition());
        return null;
    }

    @Override
    public Void visitFor(For stmt) {
        walk(stmt.getInitializer());
        walk(stmt.getCondition());
        walk(stmt.getIncrement());
        walk(stmt.getBody());
        return null;
    }

    @Override
    public Void visitForIn(ForIn stmt) {
        walk(stmt.getIterable());
        walk(stmt.getRangeEnd());
        walk(stmt.getBody());
        return null;
    }

    @Override
    public Void visitSwitch(Switch stmt) {
        walk(stmt.getExpression());
        for (SwitchCase branch : stmt.getCaseBranches()) {
            for (Expr label : branch.labels()) walk(label);
            walk(branch.body());
        }
        walk(stmt.getDefaultBranch());
        return null;
    }

    @Override
    public Void visitFunction(Function stmt) {
        walk(stmt.getBody());
        return null;
    }

    @Override
    public Void visitReturn(Return stmt) {
        walk(stmt.getValue());
        return null;
    }

    @Override
    public Void visitBreak(Break stmt) {
        return null;
    }

    @Override
    public Void visitContinue(Continue stmt) {
        return null;
    }

    @Override
    public Void visitPanicOn(PanicOn stmt) {
        walk(stmt.getErrorVariable());
        return null;
    }

    @Override
    public Void visitEjectOn(EjectOn stmt) {
        walk(stmt.getErrorVariable());
        return null;
    }

    @Override
    public Void visitDefer(Defer stmt) {
        walk(stmt.getBody());
        return null;
    }

    @Override
    public Void visitInvariants(Invariants stmt) {
        walk(stmt.getBody());
        return null;
    }

    @Override
    public Void visitPause(Pause stmt) {
        walk(stmt.getBody());
        return null;
    }

    @Override
    public Void visitSynchronize(Synchronize stmt) {
        walk(stmt.getTarget());
        return null;
    }

    @Override
    public Void visitFieldDefinition(FieldDefinition stmt) {
        walk(stmt.getValue());
        return null;
    }

    @Override
    public Void visitStruct(Struct stmt) {
        return null;
    }

    @Override
    public Void visitEnumeration(Enumeration stmt) {
        for (EnumItem item : stmt.getItems()) walk(item.value());
        return null;
    }

    @Override
    public Void visitTrait(Trait stmt) {
        for (Function child : stmt.getFunctions()) walk(child);
        return null;
    }

    @Override
    public Void visitImplementation(Implementation stmt) {
        for (ImplementationItem item : stmt.getItems()) {
            walk(item.function());
            walk(item.assignment());
        }
        return null;
    }

    @Override
    public Void visitRequire(Require stmt) {
        return null;
    }

    @Override
    public Void visitModule(Module stmt) {
        return null;
    }

    @Override
    public Void visitExport(Export stmt) {
        return null;
    }

    @Override
    public Void visitMainBlock(MainBlock stmt) {
        walk(stmt.getBody());
        return null;
    }

    @Override
    public Void visitProgram(Program stmt) {
        walk(stmt.getModule());
        for (Require child : stmt.getRequires()) walk(child);
        for (Stmt child : stmt.getDefinitions()) walk(child);
        walk(stmt.getMainBlock());
        walk(stmt.getExport());
        return null;
    }
}
