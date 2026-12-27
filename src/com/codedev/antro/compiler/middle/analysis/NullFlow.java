package com.codedev.antro.compiler.middle.analysis;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.Instruction.CompareOperator;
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
 * Works out which variables and values cannot be null at each point, from 
 * comparisons such as `x != null` and from what is assigned.
 */
public final class NullFlow extends ForwardAnalysis<NullFlow.State> {

    /** What is known at one point. */
    public static final class State {
        private final Set<Value> known;                       // @INFO: slots and temps that are not null
        private final Map<Value.Temp, Value.Slot> origins;    // @INFO: temps that still equal the variable they came from

        private State(Set<Value> known, Map<Value.Temp, Value.Slot> origins) {
            this.known = known;
            this.origins = origins;
        }
    }

    private final MirFunction function;
    private final Map<Value, Instruction> definitions = new HashMap<>();
    private final Set<Value.Slot> escaping = new HashSet<>();

    public NullFlow(MirFunction function, ControlFlowGraph graph) {
        super(graph);
        this.function = function;
        for (BasicBlock block : graph.getOrder()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction.result() != null) definitions.put(instruction.result(), instruction);
                for (Value operand : instruction.operands()) {
                    boolean isPlace = (instruction instanceof Instruction.Load)
                        || (instruction instanceof Instruction.Store store && store.address() == operand && store.value() != operand);
                    if (!isPlace && operand instanceof Value.Slot slot) escaping.add(slot);
                }
            }
        }
    }

    @Override
    protected State atEntry() {
        return new State(new HashSet<>(), new HashMap<>());
    }

    @Override
    protected State copy(State state) {
        return new State(new HashSet<>(state.known), new HashMap<>(state.origins));
    }

    @Override
    protected boolean merge(State into, State from) {
        boolean changed = into.known.retainAll(from.known);
        return changed | into.origins.entrySet().retainAll(from.origins.entrySet());
    }

    @Override
    protected void apply(BasicBlock block, State state) {
        for (Instruction instruction : block.getInstructions()) apply(instruction, state);
    }

    public void apply(Instruction instruction, State state) {
        switch (instruction) {
            case Instruction.Load load when load.result().type() == MirType.POINTER
                    && load.address() instanceof Value.Slot slot && !escaping.contains(slot) -> {
                state.origins.put(load.result(), slot);
                if (state.known.contains(slot)) state.known.add(load.result());
            }
            case Instruction.Store store when store.address() instanceof Value.Slot slot && slot.content() == MirType.POINTER -> {
                state.origins.values().removeIf(origin -> origin == slot);
                if (isKnown(store.value(), state) && !escaping.contains(slot)) state.known.add(slot); else state.known.remove(slot);
            }
            default -> { }
        }
    }

    public boolean isKnown(Value value, State state) {
        return switch (value) {
            case Value.Constant constant -> false;
            case Value.Temp temp -> state.known.contains(temp) || function.getNeverNull().contains(temp);
            default -> true; // @HINT: everything else is the address of something
        };
    }

    @Override
    protected State along(BasicBlock block, Terminator terminator, int way, State state) {
        State arriving = copy(state);
        if (terminator instanceof Terminator.Branch branch) learn(branch.condition(), way == 0, arriving);
        return arriving;
    }

    /** Take note of what a condition proves when it has a certain outcome. */
    private void learn(Value condition, boolean outcome, State state) {
        Instruction definition = definitions.get(condition);
        if (definition instanceof Instruction.Binary binary && binary.operator() == Instruction.BinaryOperator.XOR
                && binary.right() instanceof Value.Constant one && !one.isZero()) {
            learn(binary.left(), !outcome, state);
        }
        if (!(definition instanceof Instruction.Compare compare) || compare.left().type() != MirType.POINTER
                || !(compare.right() instanceof Value.Constant)) return;
        boolean provesValue = compare.operator() == CompareOperator.EQ ? !outcome : outcome;
        if (!provesValue) return;

        state.known.add(compare.left());
        if (compare.left() instanceof Value.Temp temp && state.origins.containsKey(temp)) state.known.add(state.origins.get(temp));
    }
}
