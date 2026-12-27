package com.codedev.antro.compiler.middle.analysis;

import java.util.HashSet;
import java.util.Set;

import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Works out which variables have a value at each point: on every path
 * (`assigned`), and on some path (`touched`).
 */
final class AssignmentFlow extends ForwardAnalysis<AssignmentFlow.State> {

    static final class State {
        private final Set<Value.Slot> assigned;
        private final Set<Value.Slot> touched;

        private State(Set<Value.Slot> assigned, Set<Value.Slot> touched) {
            this.assigned = assigned;
            this.touched = touched;
        }

        boolean isAssigned(Value.Slot slot) {
            return assigned.contains(slot);
        }

        boolean isTouched(Value.Slot slot) {
            return touched.contains(slot);
        }
    }

    AssignmentFlow(ControlFlowGraph graph) {
        super(graph);
    }

    @Override
    protected State atEntry() {
        return new State(new HashSet<>(), new HashSet<>());
    }

    @Override
    protected State copy(State state) {
        return new State(new HashSet<>(state.assigned), new HashSet<>(state.touched));
    }

    @Override
    protected boolean merge(State into, State from) {
        boolean changed = into.assigned.retainAll(from.assigned);
        return changed | into.touched.addAll(from.touched);
    }

    @Override
    protected void apply(BasicBlock block, State state) {
        for (Instruction instruction : block.getInstructions()) apply(instruction, state);
    }

    void apply(Instruction instruction, State state) {
        if (instruction instanceof Instruction.Declare declare) {
            /* @HINT: In a loop, every turn starts with a new variable */
            state.assigned.remove(declare.slot());
            state.touched.remove(declare.slot());
        }
        if (instruction instanceof Instruction.Store store && store.address() instanceof Value.Slot slot) {
            state.assigned.add(slot);
            state.touched.add(slot);
        }
    }
}
