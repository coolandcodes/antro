package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.middle.analysis.ControlFlowGraph;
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
 * Dead code elimination inside blocks: values that nothing uses, writes to
 * variables that nobody reads afterwards, and calls that have no effect.
 */
final class DeadCode {

    private DeadCode() {}

    static boolean run(MirFunction function, Effects effects) {
        boolean changed = removeDeadStores(function);
        while (removeUnused(function, effects)) changed = true;
        return changed;
    }

    /**
     * @INFO: This is the liveness analysis: which slots are read later on some 
     * path. It runs against the direction of the program.
     */
    private static boolean removeDeadStores(MirFunction function) {
        Set<Value.Slot> escaping = Slots.findEscaping(function);
        ControlFlowGraph graph = new ControlFlowGraph(function);
        List<BasicBlock> order = graph.getOrder();
        Map<BasicBlock, Set<Value.Slot>> liveAtStart = new HashMap<>();
        for (BasicBlock block : order) liveAtStart.put(block, new HashSet<>());

        boolean moved = true;
        while (moved) {
            moved = false;
            for (int index = order.size() - 1; index >= 0; index--) {
                BasicBlock block = order.get(index);
                Set<Value.Slot> live = liveAfter(block, liveAtStart);
                List<Instruction> instructions = block.getInstructions();
                for (int at = instructions.size() - 1; at >= 0; at--) step(instructions.get(at), live);
                moved |= liveAtStart.get(block).addAll(live);
            }
        }

        boolean changed = false;
        for (BasicBlock block : order) {
            Set<Value.Slot> live = liveAfter(block, liveAtStart);
            List<Instruction> kept = new ArrayList<>();
            List<Instruction> instructions = block.getInstructions();
            for (int at = instructions.size() - 1; at >= 0; at--) {
                Instruction instruction = instructions.get(at);
                if (instruction instanceof Instruction.Store store && store.address() instanceof Value.Slot slot
                        && !escaping.contains(slot) && !live.contains(slot)) {
                    changed = true;
                    continue;
                }
                step(instruction, live);
                kept.add(instruction);
            }
            java.util.Collections.reverse(kept);
            block.setInstructions(kept);
        }
        return changed;
    }

    private static Set<Value.Slot> liveAfter(BasicBlock block, Map<BasicBlock, Set<Value.Slot>> liveAtStart) {
        Set<Value.Slot> live = new HashSet<>();
        for (BasicBlock next : block.getTerminator().successors()) live.addAll(liveAtStart.get(next));
        return live;
    }

    private static void step(Instruction instruction, Set<Value.Slot> live) {
        if (instruction instanceof Instruction.Store store && store.address() instanceof Value.Slot slot) live.remove(slot);
        if (instruction instanceof Instruction.Load load && load.address() instanceof Value.Slot slot) live.add(slot);
    }

    private static boolean removeUnused(MirFunction function, Effects effects) {
        Set<Value> used = new HashSet<>();
        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) used.addAll(instruction.operands());
            used.addAll(block.getTerminator().operands());
        }
        boolean changed = false;
        for (BasicBlock block : function.getBlocks()) {
            List<Instruction> kept = new ArrayList<>(block.getInstructions());
            changed |= kept.removeIf(instruction -> {
                if (instruction.isNote()) return true;
                if (instruction.result() != null && used.contains(instruction.result())) return false;
                return instruction instanceof Instruction.Call call ? effects.canDrop(call.callee()) : instruction.isPure();
            });
            block.setInstructions(kept);
        }
        return changed;
    }
}
