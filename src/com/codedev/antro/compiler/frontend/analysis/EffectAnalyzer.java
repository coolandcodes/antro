package com.codedev.antro.compiler.frontend.analysis;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

import com.codedev.antro.compiler.frontend.ast.ExpressionSubTreePrinter;
import com.codedev.antro.compiler.frontend.ast.StatementSubTreeResolver;
import com.codedev.antro.compiler.frontend.ast.rules.*;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.typing.BuildMode;
import com.codedev.antro.compiler.frontend.typing.DiagnosticBag;
import com.codedev.antro.compiler.frontend.typing.SemanticModel;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Works out what functions do besides giving back a value, and checks the 
 * rules that depend on it:
 *
 *   - the `<%IO>` marker on `def` functions
 *   - the naming convention (`UNSAFE_`, `FATAL_`, `UNSTABLE_`, 
 *     `UNSTABLE_FATAL_`, `EFFECTFUL_`)
 *   - what may happen between `synchronize_on` and `release_on`
 *
 * @INFO: I/O starts at the functions of the C runtime that do it, and passes
 * from every function to its callers over the call graph.
 */
public final class EffectAnalyzer {

    /** What one function does itself, before looking at what it calls. */
    private static final class Facts {
        private final SemanticModel.FunctionBody body;
        private final Set<CallableTypeSymbol> callees = new HashSet<>();
        private Token directEffect = null;
        private Token directPanic = null;
        private boolean hasLoop = false;

        private Facts(SemanticModel.FunctionBody body) {
            this.body = body;
        }

        private String fileName() {
            return body.unit().getFileName();
        }
    }

    private final SemanticModel model;
    private final BuildMode mode;
    private final DiagnosticBag diagnostics;
    private final Map<CallableTypeSymbol, Facts> graph = new LinkedHashMap<>();

    // @INFO: Kept apart from the AST, as every result of an analysis
    private Set<CallableTypeSymbol> effectful = Set.of();
    private Set<CallableTypeSymbol> looping = Set.of();

    public EffectAnalyzer(SemanticModel model, BuildMode mode, DiagnosticBag diagnostics) {
        this.model = model;
        this.mode = mode;
        this.diagnostics = diagnostics;
    }

    public void check() {
        for (SemanticModel.FunctionBody body : model.getFunctions()) {
            graph.put(body.symbol(), collect(body));
        }
        effectful = spread(facts -> facts.directEffect != null);
        looping = spread(facts -> facts.hasLoop);

        for (Facts facts : graph.values()) {
            checkMarker(facts);
            checkNames(facts);
            checkRegions(facts);
        }
    }

    /** Whether a function does I/O, by itself or through what it calls. */
    public boolean doesIO(CallableTypeSymbol symbol) {
        return symbol.getBinding() != null ? symbol.getBinding().effectful() : effectful.contains(symbol);
    }

    private Block blockOf(SemanticModel.FunctionBody body) {
        return body.mainBlock() != null ? body.mainBlock().getBody() : body.function().getBody();
    }

    private Facts collect(SemanticModel.FunctionBody body) {
        Facts facts = new Facts(body);
        new StatementSubTreeResolver() {
            @Override
            public Void visitCall(Call expr) {
                CallableTypeSymbol callee = model.getCall(expr);
                if (callee != null) {
                    facts.callees.add(callee);
                    if (callee.getBinding() != null && callee.getBinding().effectful() && facts.directEffect == null) {
                        facts.directEffect = expr.getIdentifier();
                    }
                    if (callee.getName().startsWith("UNSTABLE_")) {
                        diagnostics.warning(facts.fileName(), expr.getIdentifier(),
                            "`" + callee.getName() + "` is unstable and may change before its release", null);
                    }
                }
                return super.visitCall(expr);
            }

            @Override
            public Void visitPanicOn(PanicOn stmt) {
                if (facts.directPanic == null) facts.directPanic = stmt.getToken();
                return super.visitPanicOn(stmt);
            }

            @Override
            public Void visitTrial(Trial expr) {
                /* @HINT: A `panic_on` in a `use` block is the usual way out, so the function needs no prefix for it */
                Token outer = facts.directPanic;
                super.visitTrial(expr);
                facts.directPanic = outer;
                return null;
            }

            @Override
            public Void visitFunction(Function stmt) {
                return null; // @HINT: a local function has facts of its own
            }

            @Override public Void visitWhile(While stmt) { facts.hasLoop = true; return super.visitWhile(stmt); }
            @Override public Void visitDoWhile(DoWhile stmt) { facts.hasLoop = true; return super.visitDoWhile(stmt); }
            @Override public Void visitFor(For stmt) { facts.hasLoop = true; return super.visitFor(stmt); }
            @Override public Void visitForIn(ForIn stmt) { facts.hasLoop = true; return super.visitForIn(stmt); }
        }.visitBlock(blockOf(body));
        return facts;
    }

    /** Pass a property from functions to their callers until nothing changes. */
    private Set<CallableTypeSymbol> spread(Predicate<Facts> startsWith) {
        Set<CallableTypeSymbol> found = new HashSet<>();
        for (Facts facts : graph.values()) {
            if (startsWith.test(facts)) found.add(facts.body.symbol());
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            for (Facts facts : graph.values()) {
                if (!found.contains(facts.body.symbol()) && facts.callees.stream().anyMatch(found::contains)) {
                    changed |= found.add(facts.body.symbol());
                }
            }
        }
        return found;
    }

    /* =========================
       MARKER AND NAMES
       ========================= */

    private void checkMarker(Facts facts) {
        Function function = facts.body.function();
        if (function == null || !function.isGlobal()) return;

        String name = function.getName().getImage();
        if (function.isEffectMarked()) {
            if (!effectful.contains(facts.body.symbol())) {
                diagnostics.warning(facts.fileName(), function.getName(), "`" + name + "` is marked `<%IO>` but does no I/O",
                    "remove the marker");
            }
            return;
        }
        if (facts.directEffect == null) return;

        String message = "`" + name + "` does I/O through `" + facts.directEffect.getImage() + "` but is not marked for it";
        String help = "write it as `def: <%IO> " + name + "(...)`";
        if (mode.isProduction()) {
            diagnostics.error(facts.fileName(), function.getName(), message, help);
        } else {
            diagnostics.warning(facts.fileName(), function.getName(), message, help);
        }
    }

    private void checkNames(Facts facts) {
        Function function = facts.body.function();
        if (function == null) return;

        String name = function.getName().getImage();
        boolean isFatal = name.startsWith("FATAL_") || name.startsWith("UNSTABLE_FATAL_");
        boolean isUnstable = name.startsWith("UNSTABLE_");
        boolean isUnsafe = name.startsWith("UNSAFE_");
        boolean ejects = facts.body.symbol().canEject();

        if (isUnsafe && !ejects) {
            warnName(facts, "`" + name + "` is called `UNSAFE_` but cannot eject an error", "add `->> .Err`, or drop the prefix");
        }
        if (isFatal && ejects) {
            warnName(facts, "`" + name + "` is called `FATAL_` but ejects an error instead of panicking", "use the prefix `UNSAFE_`");
        }
        if (ejects && !isUnsafe && !isUnstable && !isFatal) {
            warnName(facts, "`" + name + "` can eject an error but its name does not show it", "call it `UNSAFE_" + name + "`");
        }
        if (facts.directPanic != null && !isFatal) {
            warnName(facts, "`" + name + "` can panic but its name does not show it", "call it `FATAL_" + name + "`");
        }
        if (facts.directEffect != null && !isUnsafe && !isFatal && !name.startsWith("EFFECTFUL_")) {
            warnName(facts, "`" + name + "` has side effects but its name does not show it", "call it `EFFECTFUL_" + name + "`");
        }
    }

    private void warnName(Facts facts, String message, String help) {
        diagnostics.warning(facts.fileName(), facts.body.function().getName(), message, help);
    }

    /* =========================
       SYNCHRONIZED REGIONS
       ========================= */

    /**
     * @HINT: A region starts and ends in the same block, so it can be found by
     * walking the statements of each block once.
     */
    private void checkRegions(Facts facts) {
        new StatementSubTreeResolver() {
            private final List<Synchronize> open = new ArrayList<>();

            @Override
            public Void visitBlock(Block stmt) {
                int outside = open.size();
                for (Stmt child : stmt.getStatements()) {
                    if (child instanceof Synchronize sync) {
                        handle(sync, outside);
                    } else {
                        walk(child);
                    }
                }
                while (open.size() > outside) {
                    Synchronize unmatched = open.remove(open.size() - 1);
                    diagnostics.error(facts.fileName(), unmatched.getToken(),
                        "this `synchronize_on` has no `release_on: " + print(unmatched) + ";` in the same block");
                }
                return null;
            }

            private void handle(Synchronize sync, int outside) {
                /* @TODO: Compile these once the runtime has fibres */
                diagnostics.error(facts.fileName(), sync.getToken(),
                    "`" + sync.getToken().getImage() + "` is parsed but cannot be compiled yet; it needs fibres in the runtime");

                switch (sync.getToken().getType()) {
                    case SYNC -> open.add(sync);
                    case RELEASE -> {
                        for (int index = open.size() - 1; index >= outside; index--) {
                            if (print(open.get(index)).equals(print(sync))) {
                                open.remove(index);
                                return;
                            }
                        }
                        diagnostics.error(facts.fileName(), sync.getToken(),
                            "this `release_on` has no `synchronize_on: " + print(sync) + ";` before it in the same block");
                    }
                    default -> {
                        if (!open.isEmpty()) {
                            diagnostics.error(facts.fileName(), sync.getToken(),
                                "a fibre cannot yield between `synchronize_on` and `release_on`", "move it after the `release_on`");
                        }
                    }
                }
            }

            private String print(Synchronize sync) {
                return new ExpressionSubTreePrinter().print(sync.getTarget());
            }

            private void warnLoop(Token at, boolean endless) {
                if (open.isEmpty()) return;
                diagnostics.warning(facts.fileName(), at,
                    endless ? "endless loop inside a synchronized region; the region is never released"
                        : "loop inside a synchronized region; the fibre cannot yield until the loop ends",
                    "move the loop outside the region, or release and synchronize again inside it");
            }

            private boolean isEndless(Expr condition, Block body) {
                if (condition != null && !Boolean.TRUE.equals(model.getConstant(condition))) return false;
                boolean[] leaves = new boolean[1];
                new StatementSubTreeResolver() {
                    @Override public Void visitBreak(Break stmt) { leaves[0] = true; return null; }
                    @Override public Void visitReturn(Return stmt) { leaves[0] = true; return null; }
                }.visitBlock(body);
                return !leaves[0];
            }

            @Override
            public Void visitWhile(While stmt) {
                warnLoop(stmt.getToken(), isEndless(stmt.getCondition(), stmt.getBody()));
                return super.visitWhile(stmt);
            }

            @Override
            public Void visitDoWhile(DoWhile stmt) {
                warnLoop(stmt.getToken(), isEndless(stmt.getCondition(), stmt.getBody()));
                return super.visitDoWhile(stmt);
            }

            @Override
            public Void visitFor(For stmt) {
                warnLoop(stmt.getToken(), isEndless(stmt.getCondition(), stmt.getBody()));
                return super.visitFor(stmt);
            }

            @Override
            public Void visitForIn(ForIn stmt) {
                warnLoop(stmt.getToken(), false);
                return super.visitForIn(stmt);
            }

            @Override
            public Void visitCall(Call expr) {
                CallableTypeSymbol callee = model.getCall(expr);
                if (callee != null && !open.isEmpty()) {
                    if (doesIO(callee)) {
                        diagnostics.error(facts.fileName(), expr.getIdentifier(),
                            "`" + callee.getName() + "` does I/O, which would stop every fibre on this core until the region ends",
                            "move the call outside the region");
                    } else if (looping.contains(callee)) {
                        diagnostics.warning(facts.fileName(), expr.getIdentifier(),
                            "`" + callee.getName() + "` has a loop, and the fibre cannot yield inside a synchronized region",
                            "move the call outside the region");
                    }
                }
                return super.visitCall(expr);
            }

            @Override
            public Void visitFunction(Function stmt) {
                return null;
            }
        }.visitBlock(blockOf(facts.body));
    }
}
