package com.codedev.antro.compiler.frontend.analysis;

import com.codedev.antro.compiler.frontend.ast.StatementSubTreeResolver;
import com.codedev.antro.compiler.frontend.ast.rules.*;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;
import com.codedev.antro.compiler.frontend.typing.DiagnosticBag;
import com.codedev.antro.compiler.frontend.typing.SemanticModel;
import com.codedev.antro.compiler.frontend.typing.TypePiece;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Stage 3: safe return (control-flow completeness).
 *
 * Makes sure that a function with a return type cannot reach the end of its 
 * body: every path has to return, eject, panic or loop forever. The same goes 
 * for the `match` items and `use` blocks whose value is used.
 */
public final class SafeReturn {

    private final SemanticModel model;
    private final DiagnosticBag diagnostics;

    public SafeReturn(SemanticModel model, DiagnosticBag diagnostics) {
        this.model = model;
        this.diagnostics = diagnostics;
    }

    public void check() {
        for (SemanticModel.FunctionBody function : model.getFunctions()) {
            CallableTypeSymbol symbol = function.symbol();
            Block body = function.mainBlock() != null ? function.mainBlock().getBody() : function.function().getBody();
            String fileName = function.unit().getFileName();
            TypePiece result = symbol.getReturnType();

            if (!result.is(TypePiece.Kind.VOID) && !result.isUnknown() && canFinish(body)) {
                diagnostics.error(fileName,
                    function.mainBlock() != null ? function.mainBlock().getToken() : function.function().getName(),
                    "`" + symbol.getName() + "` can end without returning a value of type `" + result + "`",
                    "add a `retn` at the end, or in every branch");
            }

            new StatementSubTreeResolver() {
                @Override
                public Void visitFunction(Function stmt) {
                    return null; // @HINT: a local function is in the list of functions too
                }

                @Override
                public Void visitMatch(Match expr) {
                    for (MatchArm arm : expr.getArms()) {
                        if (arm.body() != null && model.isValueUsed(expr) && canFinish(arm.body())) {
                            diagnostics.error(fileName, arm.token(), "this `match` item can end without giving a value",
                                "add a `retn` with the value");
                        }
                    }
                    return super.visitMatch(expr);
                }

                @Override
                public Void visitTrial(Trial expr) {
                    TypePiece type = model.getType(expr);
                    if (expr.getUseBlock() != null && model.isValueUsed(expr) && !type.is(TypePiece.Kind.VOID)
                            && !type.isUnknown() && canFinish(expr.getUseBlock())) {
                        diagnostics.error(fileName, expr.getUseBlock().getToken(),
                            "this `use` block can end without giving a value of type `" + type + "`",
                            "end it with `retn`, `panic_on` or `eject_on`");
                    }
                    return super.visitTrial(expr);
                }
            }.visitBlock(body);
        }
    }

    /**
     * Whether the code after a statement can be reached through it.
     */
    private boolean canFinish(Stmt statement) {
        return switch (statement) {
            case Block block -> {
                for (Stmt child : block.getStatements()) {
                    if (!canFinish(child)) yield false;
                }
                yield true;
            }
            case Return result -> false;
            case PanicOn panic -> false;
            case EjectOn eject -> false;
            case Break stop -> false;
            case Continue next -> false;
            case Invariants guard -> canFinish(guard.getBody());
            case If branch -> {
                if (branch.getElseBranch() == null || canFinish(branch.getIfBranch())) yield true;
                for (If elseIf : branch.getElseIfBranches()) {
                    if (canFinish(elseIf.getIfBranch())) yield true;
                }
                yield canFinish(branch.getElseBranch());
            }
            case While loop -> !isAlways(loop.getCondition()) || hasBreak(loop.getBody());
            case DoWhile loop -> hasBreak(loop.getBody())
                || (!isAlways(loop.getCondition()) && (canFinish(loop.getBody()) || hasContinue(loop.getBody())));
            case For loop -> (loop.getCondition() != null && !isAlways(loop.getCondition())) || hasBreak(loop.getBody());
            case Switch branches -> {
                if (branches.getDefaultBranch() == null) yield true;
                for (SwitchCase branch : branches.getCaseBranches()) {
                    if (hasBreak(branch.body()) || canFinish(branch.body())) yield true;
                }
                yield hasBreak(branches.getDefaultBranch()) || canFinish(branches.getDefaultBranch());
            }
            default -> true;
        };
    }

    private boolean isAlways(Expr condition) {
        return Boolean.TRUE.equals(model.getConstant(condition));
    }

    /** Whether a `break` in this body leaves the loop or `switch` that it belongs to. */
    private boolean hasBreak(Block body) {
        boolean[] found = new boolean[1];
        new StatementSubTreeResolver() {
            @Override public Void visitBreak(Break stmt) { found[0] = true; return null; }
            @Override public Void visitWhile(While stmt) { return null; }
            @Override public Void visitDoWhile(DoWhile stmt) { return null; }
            @Override public Void visitFor(For stmt) { return null; }
            @Override public Void visitForIn(ForIn stmt) { return null; }
            @Override public Void visitSwitch(Switch stmt) { return null; }
            @Override public Void visitFunction(Function stmt) { return null; }
        }.visitBlock(body);
        return found[0];
    }

    private boolean hasContinue(Block body) {
        boolean[] found = new boolean[1];
        new StatementSubTreeResolver() {
            @Override public Void visitContinue(Continue stmt) { found[0] = true; return null; }
            @Override public Void visitWhile(While stmt) { return null; }
            @Override public Void visitDoWhile(DoWhile stmt) { return null; }
            @Override public Void visitFor(For stmt) { return null; }
            @Override public Void visitForIn(ForIn stmt) { return null; }
            @Override public Void visitFunction(Function stmt) { return null; }
        }.visitBlock(body);
        return found[0];
    }
}
