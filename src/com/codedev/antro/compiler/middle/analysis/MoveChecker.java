package com.codedev.antro.compiler.middle.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.typing.DiagnosticBag;
import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Decides for every place where a variable gives its value to a new owner 
 * whether that is a move.
 *
 * @INFO: It is one when nothing can read the variable afterwards, on any path.
 * Then the new owner gets the reference that the variable had, and nothing is 
 * counted. The variable is left empty, which is also what tells the code at the
 * end of the function that there is nothing to free: the same as the drop flags
 * of Rust.
 *
 * When the variable is still used, there have to be two references. That is 
 * fine for a type that is shared, like a string. For one that is affine, the 
 * later use is a mistake.
 *
 * @NOTE: Such a use is a warning for one release, so that programs can be 
 * updated. The program still works, because the value is counted.
 */
final class MoveChecker {

    private final MirFunction function;
    private final ControlFlowGraph graph;
    private final DiagnosticBag diagnostics;
    private final String fileName;

    private final Set<Value.Slot> slots = Collections.newSetFromMap(new IdentityHashMap<>());

    /** What a value was read from: itself for what a variable gave, or that for what was worked out from it. */
    private final Map<Value, Value.Temp> origins = new HashMap<>();
    private final Map<Value.Temp, Value.Slot> readFrom = new HashMap<>();
    private final Set<Value> usedValues = new HashSet<>();

    /** What is needed later on: variables, and values that were read from them. */
    private static final class State {
        private final Set<Value.Slot> slots = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<Value> values = new HashSet<>();

        private boolean add(State other) {
            return slots.addAll(other.slots) | values.addAll(other.values);
        }
    }

    MoveChecker(MirFunction function, ControlFlowGraph graph, DiagnosticBag diagnostics, String fileName) {
        this.function = function;
        this.graph = graph;
        this.diagnostics = diagnostics;
        this.fileName = fileName;
    }

    void run() {
        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Take take) slots.add(take.slot());
            }
        }
        if (slots.isEmpty()) return;
        findOrigins();

        Map<BasicBlock, State> starts = new HashMap<>();
        boolean isNew = true;
        while (isNew) {
            isNew = false;
            for (int index = graph.getOrder().size() - 1; index >= 0; index--) {
                BasicBlock block = graph.getOrder().get(index);
                State state = atEnd(block, starts);
                for (int at = block.getInstructions().size() - 1; at >= 0; at--) apply(block.getInstructions().get(at), state);
                isNew |= starts.computeIfAbsent(block, key -> new State()).add(state);
            }
        }

        Set<BasicBlock> reachable = new HashSet<>(graph.getOrder());
        for (BasicBlock block : function.getBlocks()) {
            State state = reachable.contains(block) ? atEnd(block, starts) : new State();
            List<Instruction> changed = new ArrayList<>();
            for (int at = block.getInstructions().size() - 1; at >= 0; at--) {
                Instruction instruction = block.getInstructions().get(at);
                changed.add(instruction instanceof Instruction.Take take ? settle(take, state, block, at) : instruction);
                apply(instruction, state);
            }
            Collections.reverse(changed);
            block.setInstructions(changed);
        }
    }

    private void findOrigins() {
        for (BasicBlock block : graph.getOrder()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Load load && load.address() instanceof Value.Slot slot && slots.contains(slot)) {
                    origins.put(load.result(), load.result());
                    readFrom.put(load.result(), slot);
                } else if (instruction instanceof Instruction.Cast || instruction instanceof Instruction.Insert
                        || instruction instanceof Instruction.FieldAddress || instruction instanceof Instruction.ElementAddress
                        || instruction instanceof Instruction.Select) {
                    for (Value operand : instruction.operands()) {
                        if (origins.containsKey(operand)) origins.put(instruction.result(), origins.get(operand));
                    }
                }
                if (!(instruction instanceof Instruction.Release)) usedValues.addAll(instruction.operands());
            }
            usedValues.addAll(block.getTerminator().operands());
        }
    }

    private State atEnd(BasicBlock block, Map<BasicBlock, State> starts) {
        State state = new State();
        for (BasicBlock next : block.getTerminator().successors()) {
            if (starts.containsKey(next)) state.add(starts.get(next));
        }
        for (Value operand : block.getTerminator().operands()) use(operand, state);
        return state;
    }

    /** Whether the only thing that happens to a value is that it is let go of. */
    private boolean isCleanup(Instruction.Load load) {
        return !usedValues.contains(load.result());
    }

    private void use(Value value, State state) {
        if (origins.containsKey(value)) state.values.add(value);
        if (value instanceof Value.Slot slot && slots.contains(slot)) state.slots.add(slot);
    }

    private void apply(Instruction instruction, State state) {
        if (instruction.result() != null) state.values.remove(instruction.result());
        switch (instruction) {
            case Instruction.Store store when store.address() instanceof Value.Slot slot -> {
                state.slots.remove(slot);
                use(store.value(), state);
            }
            case Instruction.Load load when load.address() instanceof Value.Slot slot -> {
                if (slots.contains(slot) && !isCleanup(load)) state.slots.add(slot);
            }
            case Instruction.Take take -> {
                state.slots.add(take.slot());
                use(take.value(), state);
            }
            default -> instruction.operands().forEach(operand -> use(operand, state));
        }
    }

    private Instruction settle(Instruction.Take take, State after, BasicBlock block, int position) {
        if (after.slots.contains(take.slot())) {
            if (take.isAffine()) report(take, block, position);
            return new Instruction.Retain(take.value());
        }
        /* @HINT: Something else that was read from the variable can still be on its way, as in `f(a, (b = a))` */
        for (Value value : after.values) {
            Value.Temp origin = origins.get(value);
            if (readFrom.get(origin) == take.slot() && !origin.equals(take.read())) return new Instruction.Retain(take.value());
        }
        return new Instruction.Store(new Value.Constant(take.slot().content(), null), take.slot(), null);
    }

    /** Point at the first use after the move. */
    private void report(Instruction.Take take, BasicBlock block, int position) {
        Deque<BasicBlock> pending = new ArrayDeque<>();
        Set<BasicBlock> seen = new HashSet<>();
        Token use = findUse(take.slot(), block, position + 1);
        if (use == null && !isStored(take.slot(), block, position + 1)) pending.addAll(block.getTerminator().successors());

        while (use == null && !pending.isEmpty()) {
            BasicBlock next = pending.poll();
            if (!seen.add(next)) continue;
            use = findUse(take.slot(), next, 0);
            if (use == null && !isStored(take.slot(), next, 0)) pending.addAll(next.getTerminator().successors());
        }
        if (use == null) return;

        String name = take.slot().name();
        boolean isLoop = use.getLineNumber() == take.at().getLineNumber() && use.getColumnNumber() == take.at().getColumnNumber();
        diagnostics.warning(fileName, use, isLoop
                ? "`" + name + "` is moved here on every turn of the loop, but it can only be moved once"
                : "`" + name + "` was moved on line " + take.at().getLineNumber() + ", so it should not be used here",
            (isLoop ? "make a new value on every turn" : "use it before that line, or read it from its new place")
                + "; the next release of antroc makes this an error");
    }

    private Token findUse(Value.Slot slot, BasicBlock block, int from) {
        for (int index = from; index < block.getInstructions().size(); index++) {
            switch (block.getInstructions().get(index)) {
                case Instruction.Load load when load.address() == slot && load.at() != null && !isCleanup(load) -> { return load.at(); }
                case Instruction.Take take when take.slot() == slot -> { return take.at(); }
                case Instruction.Store store when store.address() == slot -> { return null; }
                default -> { }
            }
        }
        return null;
    }

    private boolean isStored(Value.Slot slot, BasicBlock block, int from) {
        for (int index = from; index < block.getInstructions().size(); index++) {
            if (block.getInstructions().get(index) instanceof Instruction.Store store && store.address() == slot) return true;
        }
        return false;
    }
}
