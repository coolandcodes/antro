package com.codedev.antro.compiler.middle.analysis;

import java.util.HashSet;
import java.util.Set;

import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Works out which marked events have happened at each point, always or maybe.
 */
final class EventFlow extends ForwardAnalysis<EventFlow.State> {

    static final class State {
        private final Set<String> always;
        private final Set<String> maybe;

        private State(Set<String> always, Set<String> maybe) {
            this.always = always;
            this.maybe = maybe;
        }

        boolean always(String event) {
            return always.contains(event);
        }

        boolean maybe(String event) {
            return maybe.contains(event);
        }
    }

    EventFlow(ControlFlowGraph graph) {
        super(graph);
    }

    @Override
    protected State atEntry() {
        return new State(new HashSet<>(), new HashSet<>());
    }

    @Override
    protected State copy(State state) {
        return new State(new HashSet<>(state.always), new HashSet<>(state.maybe));
    }

    @Override
    protected boolean merge(State into, State from) {
        boolean changed = into.always.retainAll(from.always);
        return changed | into.maybe.addAll(from.maybe);
    }

    @Override
    protected void apply(BasicBlock block, State state) {
        for (Instruction instruction : block.getInstructions()) apply(instruction, state);
    }

    void apply(Instruction instruction, State state) {
        if (instruction instanceof Instruction.Mark mark) {
            state.always.add(mark.event());
            state.maybe.add(mark.event());
        }
    }
}
