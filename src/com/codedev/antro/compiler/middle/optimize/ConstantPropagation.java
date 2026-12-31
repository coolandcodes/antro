package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.middle.analysis.ControlFlowGraph;
import com.codedev.antro.compiler.middle.analysis.ForwardAnalysis;
import com.codedev.antro.compiler.middle.analysis.NullFlow;
import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.MirType;
import com.codedev.antro.compiler.middle.mir.Terminator;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Constant folding and propagation. It follows the paths that can be taken, so
 * a variable is known to be constant even when another value is assigned to it 
 * in code that never runs. Copies of variables and comparisons with null 
 * whose answer is known are replaced too.
 */
final class ConstantPropagation {

    /** What is known at one point: the slots and the results of loads that are constant. */
    private static final class State {
        private final Map<Value, Value> values;

        private State(Map<Value, Value> values) {
            this.values = values;
        }
    }

    private final MirFunction function;
    private final Map<Value, Instruction> definitions = new HashMap<>();
    private final Set<Value.Slot> escaping = new HashSet<>();
    private final Map<Value, Value> replacements = new HashMap<>();

    private ConstantPropagation(MirFunction function) {
        this.function = function;
    }

    static boolean run(MirFunction function) {
        return new ConstantPropagation(function).apply();
    }

    private boolean apply() {
        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction.result() != null) definitions.put(instruction.result(), instruction);
            }
        }
        escaping.addAll(Slots.findEscaping(function));
        ControlFlowGraph graph = new ControlFlowGraph(function);

        ForwardAnalysis<State> flow = new ForwardAnalysis<>(graph) {
            @Override
            protected State atEntry() {
                /* @HINT: Every slot starts as zero */
                Map<Value, Value> zeros = new HashMap<>();
                for (Value.Slot slot : function.getSlots()) {
                    if (!escaping.contains(slot)) zeros.put(slot, new Value.Constant(slot.content(), null));
                }
                return new State(zeros);
            }

            @Override
            protected State copy(State state) {
                return new State(new HashMap<>(state.values));
            }

            @Override
            protected boolean merge(State into, State from) {
                return into.values.entrySet().removeIf(entry -> !same(entry.getValue(), from.values.get(entry.getKey())));
            }

            @Override
            protected void apply(BasicBlock block, State state) {
                for (Instruction instruction : block.getInstructions()) step(instruction, state);
            }

            @Override
            protected State along(BasicBlock block, Terminator terminator, int way, State state) {
                if (terminator instanceof Terminator.Branch branch && evaluate(branch.condition(), state) instanceof Value.Constant known) {
                    if (known.isZero() != (way == 1)) return null;
                }
                return copy(state);
            }
        };
        flow.run();

        /* @HINT: The state at each load is final now, so its answer can be written down */
        Set<BasicBlock> reached = new HashSet<>();
        for (BasicBlock block : graph.getOrder()) {
            State state = flow.at(block);
            if (state == null) continue;
            reached.add(block);
            for (Instruction instruction : block.getInstructions()) {
                if (instruction.result() != null) {
                    Value known = answer(instruction, state);
                    if (known != null && !known.equals(instruction.result())) replacements.put(instruction.result(), known);
                }
                step(instruction, state);
            }
            if (block.getTerminator() instanceof Terminator.Branch branch
                    && evaluate(branch.condition(), state) instanceof Value.Constant known) {
                block.setTerminator(new Terminator.Jump(known.isZero() ? branch.otherwise() : branch.then()));
            }
        }
        removeKnownNullChecks(graph, reached);
        boolean changed = !replacements.isEmpty();
        Rewriter.replace(function, replacements);
        changed |= foldAll();
        return changed;
    }

    private static boolean same(Value left, Value right) {
        if (left instanceof Value.Constant a && right instanceof Value.Constant b) {
            return a.type().equals(b.type()) && (a.equals(b) || (isZeroNumber(a) && isZeroNumber(b)));
        }
        return left.equals(right);
    }

    /** @HINT: `null` as content means zero, but -0.0 is another number */
    private static boolean isZeroNumber(Value.Constant constant) {
        return constant.isZero() || (constant.content() instanceof Double number && Double.doubleToRawLongBits(number) == 0);
    }

    private void step(Instruction instruction, State state) {
        if (instruction instanceof Instruction.Load load) {
            Value known = load.address() instanceof Value.Slot slot ? state.values.get(slot) : null;
            if (known != null) state.values.put(load.result(), known); else state.values.remove(load.result());
            return;
        }
        if (!(instruction instanceof Instruction.Store store) || !(store.address() instanceof Value.Slot slot) || escaping.contains(slot)) return;
        Value value = evaluate(store.value(), state);
        /* @HINT: Only constants: a temp of an earlier turn of a loop would be the wrong one */
        if (value instanceof Value.Constant || value instanceof Value.Text || value instanceof Value.TypeInfo || value instanceof Value.FunctionObject) {
            state.values.put(slot, value);
        } else {
            state.values.remove(slot);
        }
    }

    /** What a value is at this point, when that can be worked out from constants alone. */
    private Value evaluate(Value value, State state) {
        return evaluate(value, state, 0);
    }

    private Value evaluate(Value value, State state, int depth) {
        if (!(value instanceof Value.Temp) || depth > 24) return value;
        Instruction definition = definitions.get(value);
        if (definition instanceof Instruction.Load) return state.values.getOrDefault(value, value);
        if (definition == null || !definition.isPure()) return value;

        List<Value> operands = new ArrayList<>();
        for (Value operand : definition.operands()) operands.add(evaluate(operand, state, depth + 1));
        Value folded = Folder.fold(definition.with(definition.result(), operands), definitions::get);
        return folded == null ? value : folded;
    }

    private Value answer(Instruction instruction, State state) {
        if (instruction instanceof Instruction.Load load && load.address() instanceof Value.Slot slot && !escaping.contains(slot)) {
            return state.values.get(slot);
        }
        Value value = evaluate(instruction.result(), state);
        return value instanceof Value.Constant || value instanceof Value.Text || value instanceof Value.FunctionObject ? value : null;
    }

    private void removeKnownNullChecks(ControlFlowGraph graph, Set<BasicBlock> reached) {
        /* @HINT: The flow of null needs the graph as it was, before any branch was replaced */
        NullFlow flow = new NullFlow(function, new ControlFlowGraph(function));
        flow.run();
        for (BasicBlock block : new ControlFlowGraph(function).getOrder()) {
            NullFlow.State state = flow.at(block);
            if (state == null || !reached.contains(block)) continue;
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Compare compare && compare.left().type() == MirType.POINTER
                        && compare.right() instanceof Value.Constant && flow.isKnown(compare.left(), state)) {
                    boolean isEqual = compare.operator() == Instruction.CompareOperator.EQ;
                    replacements.put(compare.result(), new Value.Constant(MirType.I1, isEqual ? 0L : 1L));
                }
                flow.apply(instruction, state);
            }
        }
    }

    /** Fold until nothing changes, without looking at slots. */
    private boolean foldAll() {
        boolean changed = false;
        for (int turn = 0; turn < 8; turn++) {
            definitions.clear();
            for (BasicBlock block : function.getBlocks()) {
                for (Instruction instruction : block.getInstructions()) {
                    if (instruction.result() != null) definitions.put(instruction.result(), instruction);
                }
            }
            Map<Value, Value> folded = new HashMap<>();
            for (Instruction instruction : definitions.values()) {
                Value value = Folder.fold(instruction, definitions::get);
                if (value != null && !value.equals(instruction.result())) folded.put(instruction.result(), value);
            }
            if (folded.isEmpty()) return changed;
            Rewriter.replace(function, folded);
            for (BasicBlock block : function.getBlocks()) {
                List<Instruction> kept = new ArrayList<>(block.getInstructions());
                kept.removeIf(instruction -> instruction.result() != null && folded.containsKey(instruction.result()));
                block.setInstructions(kept);
            }
            changed = true;
        }
        return changed;
    }
}
