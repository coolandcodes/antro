package com.codedev.antro.compiler.middle.analysis;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ImplementationSymbol;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.typing.DiagnosticBag;
import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.MirModule;
import com.codedev.antro.compiler.middle.mir.Terminator;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Checks the rules that depend on the order in which code runs, on the 
 * control-flow graph of every function:
 *
 *   - code that can never run (a warning)
 *   - definite assignment: a variable has a value on every path before it is 
 *     read, and a `const x;` gets its value once
 *   - safe return: a function, `use` block or `match` item that has to give a
 *     value does so on every path
 *   - null: a variable that can be null is compared with `null` before it is 
 *     used where null is not allowed
 *   - `init`: every parent is set up once, before `self` is used, and every 
 *     field gets a value
 */
public final class FlowChecker {

    private final MirModule module;
    private final DiagnosticBag diagnostics;

    private MirFunction function;
    private ControlFlowGraph graph;
    private String fileName;

    public FlowChecker(MirModule module, DiagnosticBag diagnostics) {
        this.module = module;
        this.diagnostics = diagnostics;
    }

    public void check() {
        for (MirFunction next : module.getFunctions().values()) {
            if (next.getSource() == null) {
                new MoveChecker(next, new ControlFlowGraph(next), diagnostics, null).run();
                continue;
            }
            function = next;
            fileName = next.getSource().unit().getFileName();
            graph = new ControlFlowGraph(next);

            checkUnreachable();
            checkMissingValues();
            checkAssignments();
            checkNulls();
            new MoveChecker(next, graph, diagnostics, fileName).run();
            if (next.getSource().symbol().getRole() == CallableTypeSymbol.Role.INIT) checkInit();
            if (next.getSource().symbol().getRole() == CallableTypeSymbol.Role.ENTRY) checkEntry();
        }
    }

    private void checkUnreachable() {
        for (List<MirFunction.Position> sequence : function.getSequences()) {
            for (int index = 1; index < sequence.size(); index++) {
                if (graph.isReachable(sequence.get(index).block()) || !graph.isReachable(sequence.get(index - 1).block())) continue;
                diagnostics.warning(fileName, sequence.get(index).at(), "this code can never run", "the statement before it never finishes");
                break;
            }
        }
    }

    private void checkMissingValues() {
        for (BasicBlock block : graph.getOrder()) {
            if (block.getTerminator() instanceof Terminator.MissingValue missing) {
                diagnostics.error(fileName, missing.at(), missing.message(), missing.help());
            }
        }
    }

    /* =========================
       DEFINITE ASSIGNMENT
       ========================= */

    private void checkAssignments() {
        AssignmentFlow flow = new AssignmentFlow(graph);
        flow.run();

        Map<Value.Slot, Integer> stores = new HashMap<>();
        for (BasicBlock block : graph.getOrder()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Store store && store.at() != null && store.address() instanceof Value.Slot slot) {
                    stores.merge(slot, 1, Integer::sum);
                }
            }
        }

        Set<BasicTypeSymbol> reported = new HashSet<>();
        for (BasicBlock block : graph.getOrder()) {
            AssignmentFlow.State state = flow.at(block);
            for (Instruction instruction : block.getInstructions()) {
                switch (instruction) {
                    case Instruction.Load load when load.checked() -> checkRead((Value.Slot) load.address(), load.at(), state, reported);
                    case Instruction.Capture capture when !capture.slot().symbol().isInitialized() ->
                        checkRead(capture.slot(), capture.at(), state, reported);
                    case Instruction.Store store when store.at() != null && store.address() instanceof Value.Slot slot
                        && slot.symbol() != null && !slot.symbol().isMutable() && state.isTouched(slot) ->
                        diagnostics.error(fileName, store.at(), "the constant `" + slot.name() + (stores.get(slot) == 1
                            ? "` would get a value on every turn of this loop" : "` may already have a value"));
                    default -> { }
                }
                flow.apply(instruction, state);
            }
        }
    }

    private void checkRead(Value.Slot slot, Token at, AssignmentFlow.State state, Set<BasicTypeSymbol> reported) {
        if (state.isAssigned(slot) || !reported.add(slot.symbol())) return;
        diagnostics.error(fileName, at, "`" + slot.name() + "` may not have a value here",
            state.isTouched(slot) ? "it gets a value on some paths only; give it one on every path" : "give it a value first");
    }

    /* =========================
       NULL
       ========================= */

    private void checkNulls() {
        boolean isNeeded = graph.getOrder().stream()
            .anyMatch(block -> block.getInstructions().stream().anyMatch(Instruction.RequireValue.class::isInstance));
        if (!isNeeded) return;

        NullFlow flow = new NullFlow(function, graph);
        flow.run();
        for (BasicBlock block : graph.getOrder()) {
            NullFlow.State state = flow.at(block);
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.RequireValue require && !flow.isKnown(require.value(), state)) {
                    diagnostics.error(fileName, require.at(), require.message(), require.help());
                }
                flow.apply(instruction, state);
            }
        }
    }

    /* =========================
       INIT AND ENTRY
       ========================= */

    private void checkInit() {
        ImplementationSymbol self = function.getSource().symbol().getOwner();
        List<ImplementationSymbol> parents = self.getParents().stream().filter(parent -> parent.getInit() != null).toList();
        EventFlow flow = new EventFlow(graph);
        flow.run();

        for (BasicBlock block : graph.getOrder()) {
            EventFlow.State state = flow.at(block);
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Mark mark) checkInitEvent(self, parents, mark, state);
                flow.apply(instruction, state);
            }
        }
    }

    private void checkInitEvent(ImplementationSymbol self, List<ImplementationSymbol> parents, Instruction.Mark mark, EventFlow.State state) {
        String event = mark.event();

        if (event.startsWith("super ")) {
            if (state.maybe(event)) {
                diagnostics.error(fileName, mark.at(), "the parent `" + event.substring(6) + "` may already be set up here",
                    "call its `init` exactly once");
            }
            return;
        }
        for (ImplementationSymbol parent : parents) {
            if (state.always("super " + parent.getName())) continue;
            String call = parents.size() == 1 ? "super::init(...)" : "super:" + parent.getName() + "::init(...)";
            if (event.equals("end")) {
                diagnostics.error(fileName, self.getDefinition().getName(),
                    "`" + self.getName() + "` does not set up its parent `" + parent.getName() + "`" + (state.maybe("super " + parent.getName()) ? " on every path" : ""),
                    "add `call: " + call + ";` as the first statement of `init`");
            } else {
                diagnostics.error(fileName, mark.at(), "the parent `" + parent.getName() + "` has to be set up before this",
                    "add `call: " + call + ";` as the first statement of `init`");
            }
            return;
        }

        if (event.startsWith("use ") && self.getFields().containsKey(event.substring(4))) {
            String name = event.substring(4);
            if (!state.always("set " + name)) {
                diagnostics.error(fileName, mark.at(), "the field `" + name + "` may not have a value here",
                    "set it first, with `" + (self.getFields().get(name).isPublic() ? "publ" : "priv") + " |> " + name + " = ...;`");
            }
        }
        if (event.equals("use self") || event.equals("end")) {
            for (String name : self.getFields().keySet()) {
                if (state.always("set " + name)) continue;
                if (event.equals("end")) {
                    diagnostics.error(fileName, self.getFields().get(name).name(),
                        "the field `" + name + "` does not get a value on every path through `init`", null);
                } else {
                    diagnostics.error(fileName, mark.at(), "`self` cannot be used before the field `" + name + "` has a value",
                        "set every field first");
                }
                return;
            }
        }
    }

    private void checkEntry() {
        EventFlow flow = new EventFlow(graph);
        flow.run();
        for (BasicBlock block : graph.getOrder()) {
            EventFlow.State state = flow.at(block);
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Mark mark && mark.event().startsWith("super ") && state.maybe(mark.event())) {
                    diagnostics.error(fileName, mark.at(), "the `entry` of `" + mark.event().substring(6) + "` may already have run here",
                        "call it once at most");
                }
                flow.apply(instruction, state);
            }
        }
    }
}
