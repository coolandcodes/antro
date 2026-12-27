package com.codedev.antro.compiler.frontend.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.codedev.antro.compiler.frontend.ast.rules.*;
import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;
import com.codedev.antro.compiler.frontend.typing.DiagnosticBag;
import com.codedev.antro.compiler.frontend.typing.SemanticModel;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Stage 2: definite assignment.
 *
 * Makes sure that a variable has a value on every path before it is read, and
 * that a `const x;` gets its value exactly once.
 *
 * @INFO: This is the forward "must" analysis from the README. Antro has no 
 * `goto`, so walking the tree visits the same paths as a control-flow graph
 * would: branches start from the same state and are merged afterwards.
 */
public final class DefiniteAssignment {

    /** What is known at one point in the program. */
    private static final class State {
        private final Set<BasicTypeSymbol> assigned; // @INFO: has a value on every path
        private final Set<BasicTypeSymbol> touched;  // @INFO: has a value on some path
        private boolean reachable;

        private State(Set<BasicTypeSymbol> assigned, Set<BasicTypeSymbol> touched, boolean reachable) {
            this.assigned = new HashSet<>(assigned);
            this.touched = new HashSet<>(touched);
            this.reachable = reachable;
        }

        private State copy() {
            return new State(assigned, touched, reachable);
        }

        /** Join two paths. A path that never gets here has no say in it. */
        private void merge(State other) {
            if (!other.reachable) {
                return;
            }
            if (!reachable) {
                assigned.clear();
                assigned.addAll(other.assigned);
                touched.clear();
                touched.addAll(other.touched);
                reachable = true;
                return;
            }
            assigned.retainAll(other.assigned);
            touched.addAll(other.touched);
        }
    }

    /** The states at every jump out of a loop, `switch`, `match` or `use` block. */
    private static final class Exits {
        private final List<State> breaks = new ArrayList<>();
        private final List<State> values = new ArrayList<>();
        private final Set<BasicTypeSymbol> before;

        private Exits(Set<BasicTypeSymbol> before) {
            this.before = before;
        }
    }

    private final SemanticModel model;
    private final DiagnosticBag diagnostics;

    private String fileName;
    private State state;

    private Exits breakTarget = null;
    private Exits valueTarget = null;

    // @INFO: What existed before each loop that surrounds the current code
    private final List<Set<BasicTypeSymbol>> loops = new ArrayList<>();
    private Set<BasicTypeSymbol> declared = new HashSet<>();
    private Set<BasicTypeSymbol> reported = new HashSet<>();

    public DefiniteAssignment(SemanticModel model, DiagnosticBag diagnostics) {
        this.model = model;
        this.diagnostics = diagnostics;
    }

    public void check() {
        for (SemanticModel.FunctionBody function : model.getFunctions()) {
            fileName = function.unit().getFileName();
            state = new State(Set.of(), Set.of(), true);
            declared = new HashSet<>();
            reported = new HashSet<>();
            loops.clear();
            breakTarget = valueTarget = null;
            visit(function.mainBlock() != null ? function.mainBlock().getBody() : function.function().getBody());
        }
    }

    /* =========================
       STATEMENTS
       ========================= */

    private void visit(Stmt statement) {
        switch (statement) {
            case null -> { }
            case Block block -> block.getStatements().forEach(this::visit);
            case VariableDeclaration declaration -> {
                for (Declarator declarator : declaration.getDeclarators()) {
                    visit(declarator.value());
                    BasicTypeSymbol symbol = model.getDeclaration(declarator);
                    if (symbol == null) continue;
                    declared.add(symbol);
                    if (declarator.value() != null) {
                        state.assigned.add(symbol);
                        state.touched.add(symbol);
                    } else {
                        /* @HINT: In a loop, every turn starts with a new variable */
                        state.assigned.remove(symbol);
                        state.touched.remove(symbol);
                    }
                }
            }
            case ExpressionSet set -> set.getExpressions().forEach(this::visit);
            case If branch -> visitIf(branch);
            case While loop -> {
                visit(loop.getCondition());
                State exit = state.copy();
                if (isAlways(loop.getCondition())) exit.reachable = false;
                visitLoop(loop.getBody(), null, exit);
            }
            case DoWhile loop -> {
                /* @HINT: The body runs at least once, so what it assigns stays assigned */
                Exits outer = breakTarget;
                breakTarget = new Exits(new HashSet<>(state.touched));
                loops.add(new HashSet<>(declared));
                visit(loop.getBody());
                state.reachable |= containsContinue(loop.getBody());
                visit(loop.getCondition());
                if (isAlways(loop.getCondition())) state.reachable = false;
                breakTarget.breaks.forEach(state::merge);
                loops.remove(loops.size() - 1);
                breakTarget = outer;
            }
            case For loop -> {
                visit(loop.getInitializer());
                visit(loop.getCondition());
                State exit = state.copy();
                if (loop.getCondition() == null || isAlways(loop.getCondition())) exit.reachable = false;
                visitLoop(loop.getBody(), loop.getIncrement(), exit);
            }
            case ForIn loop -> {
                visit(loop.getIterable());
                visit(loop.getRangeEnd());
                visitLoop(loop.getBody(), null, state.copy());
            }
            case Switch branches -> visitSwitch(branches);
            case Return result -> {
                visit(result.getValue());
                if (result.getOwner() != ReturnOwner.FUNCTION && valueTarget != null) valueTarget.values.add(state.copy());
                state.reachable = false;
            }
            case Break stop -> {
                if (breakTarget != null) breakTarget.breaks.add(state.copy());
                state.reachable = false;
            }
            case Continue next -> state.reachable = false;
            case PanicOn panic -> {
                visit(panic.getErrorVariable());
                state.reachable = false;
            }
            case EjectOn eject -> {
                visit(eject.getErrorVariable());
                state.reachable = false;
            }
            case Defer defer -> {
                /* @HINT: It runs later, but only what has a value by now is sure to have one then */
                State before = state.copy();
                visit(defer.getBody());
                state = before;
            }
            case Invariants guard -> visit(guard.getBody());
            case Pause pause -> visit(pause.getBody());
            case Synchronize sync -> visit(sync.getTarget());
            default -> { } // @HINT: local functions and types have nothing to run here
        }
    }

    private void visitIf(If branch) {
        visit(branch.getCondition());
        State otherwise = state.copy();
        visit(branch.getIfBranch());
        State result = state;

        for (If elseIf : branch.getElseIfBranches()) {
            state = otherwise;
            visit(elseIf.getCondition());
            otherwise = state.copy();
            visit(elseIf.getIfBranch());
            result.merge(state);
        }

        state = otherwise;
        visit(branch.getElseBranch());
        result.merge(state);
        state = result;
    }

    private void visitLoop(Block body, Expr increment, State exit) {
        Exits outer = breakTarget;
        breakTarget = new Exits(new HashSet<>(state.touched));
        loops.add(new HashSet<>(declared));

        visit(body);
        state.reachable = true; // @HINT: `continue` leads here too
        visit(increment);

        state = exit;
        breakTarget.breaks.forEach(state::merge);
        loops.remove(loops.size() - 1);
        breakTarget = outer;
    }

    private void visitSwitch(Switch branches) {
        visit(branches.getExpression());
        Exits outer = breakTarget;
        breakTarget = new Exits(state.touched);
        State start = state.copy();

        for (SwitchCase branch : branches.getCaseBranches()) {
            state = start.copy();
            for (Expr label : branch.labels()) visit(label);
            visit(branch.body());
        }

        State end = start.copy();
        if (branches.getDefaultBranch() != null) {
            state = start.copy();
            visit(branches.getDefaultBranch());
            end.reachable = false;
        }
        breakTarget.breaks.forEach(end::merge);
        state = end;
        breakTarget = outer;
    }

    /* =========================
       EXPRESSIONS
       ========================= */

    private void visit(Expr expression) {
        switch (expression) {
            case null -> { }
            case Literal literal -> { }
            case Variable variable -> read(model.getVariable(variable), variable.getAnchor());
            case FormattedString text -> text.getParts().forEach(this::visit);
            case FieldAccess access -> {
                /* @HINT: `ShipState:SINK` and `module:NAME` read no variable */
                if (model.getVariant(access) == null && model.getVariable(access) == null) visit(access.getTarget());
            }
            case Index index -> {
                if (model.getVariant(index) == null) visit(index.getTarget());
                visit(index.getPosition());
            }
            case Unary unary -> visit(unary.getRight());
            case Binary binary -> {
                visit(binary.getLeft());
                boolean isShortcut = binary.getOperator().getType() == TokenType.LOGICAL_AND
                    || binary.getOperator().getType() == TokenType.LOGICAL_OR;
                State shortcut = state.copy();
                visit(binary.getRight());
                if (isShortcut) state.merge(shortcut);
            }
            case Ternary ternary -> {
                visit(ternary.getCondition());
                State otherwise = state.copy();
                visit(ternary.getThenValue());
                State result = state;
                state = otherwise;
                visit(ternary.getElseValue());
                result.merge(state);
                state = result;
            }
            case Assignment assignment -> {
                boolean replaces = assignment.getOperator().getType() == TokenType.ASSIGN
                    && assignment.getLeft() instanceof Variable;
                if (!replaces) visit(assignment.getLeft());
                visit(assignment.getRight());
                if (replaces) assign(model.getVariable(assignment.getLeft()), assignment.getOperator());
            }
            case Call call -> visitCall(call);
            case Trial trial -> {
                visit(trial.getPrefix());
                visitCall(trial.getCallExpression());
                visit(trial.getEjectVariable());
                if (trial.getUseBlock() != null) {
                    State success = state.copy();
                    visitValueBlock(trial.getUseBlock());
                    state.merge(success);
                }
            }
            case ArrayLiteral array -> array.getElements().forEach(this::visit);
            case StructLiteral struct -> struct.getFields().forEach(field -> visit(field.value()));
            case Match match -> visitMatch(match);
            default -> throw new IllegalStateException("Unexpected expression: " + expression.getClass().getSimpleName());
        }
    }

    private void visitCall(Call call) {
        /* @HINT: The callee of `Error::new` and `module::f` is not a value */
        if (call.getCallee() != null && !model.getType(call.getCallee()).isUnknown()) visit(call.getCallee());
        call.getArguments().forEach(this::visit);
    }

    /** A block whose `retn` gives a value to the code around it. */
    private void visitValueBlock(Block block) {
        Exits outer = valueTarget;
        valueTarget = new Exits(state.touched);
        visit(block);
        valueTarget.values.forEach(state::merge);
        valueTarget = outer;
    }

    private void visitMatch(Match match) {
        visit(match.getSubject());
        State start = state.copy();
        State end = start.copy();
        end.reachable = false;
        boolean complete = model.isValueUsed(match);

        for (MatchArm arm : match.getArms()) {
            state = start.copy();
            BasicTypeSymbol known = model.getDeclaration(arm);
            if (known != null) state.assigned.add(known);
            visit(arm.literal());
            visit(arm.value());
            if (arm.body() != null) visitValueBlock(arm.body());
            end.merge(state);
            complete |= arm.catchAll();
        }
        if (!complete) end.merge(start);
        state = end;
    }

    /* =========================
       RULES
       ========================= */

    private void read(BasicTypeSymbol symbol, Token at) {
        if (symbol == null || symbol.isInitialized() || !state.reachable || state.assigned.contains(symbol)) return;
        if (!reported.add(symbol)) return;

        diagnostics.error(fileName, at, "`" + symbol.getName() + "` may not have a value here",
            state.touched.contains(symbol)
                ? "it gets a value on some paths only; give it one on every path"
                : "give it a value first");
    }

    private void assign(BasicTypeSymbol symbol, Token at) {
        if (symbol == null) return;

        if (!symbol.isMutable() && !symbol.isInitialized() && state.reachable) {
            boolean repeats = !loops.isEmpty() && loops.get(loops.size() - 1).contains(symbol);
            if (state.touched.contains(symbol)) {
                diagnostics.error(fileName, at, "the constant `" + symbol.getName() + "` may already have a value");
            } else if (repeats) {
                diagnostics.error(fileName, at, "the constant `" + symbol.getName() + "` would get a value on every turn of this loop");
            }
        }
        state.assigned.add(symbol);
        state.touched.add(symbol);
    }

    private boolean isAlways(Expr condition) {
        return Boolean.TRUE.equals(model.getConstant(condition));
    }

    private boolean containsContinue(Block body) {
        boolean[] found = new boolean[1];
        new com.codedev.antro.compiler.frontend.ast.StatementSubTreeResolver() {
            @Override
            public Void visitContinue(Continue stmt) {
                found[0] = true;
                return null;
            }
        }.visitBlock(body);
        return found[0];
    }
}
