package com.codedev.antro.compiler.middle.optimize;

import java.util.HashMap;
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
 * Uses a value directly where it would be read back from the variable that it 
 * was just stored in: inside one block, or anywhere after the only store.
 */
final class CopyPropagation {

    private record OnlyStore(BasicBlock block, Value value, int count) {}

    private CopyPropagation() {}

    static boolean run(MirFunction function) {
        Set<Value.Slot> escaping = Slots.findEscaping(function);
        ControlFlowGraph graph = new ControlFlowGraph(function);
        Map<Value.Slot, OnlyStore> stores = new HashMap<>();
        for (BasicBlock block : graph.getOrder()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Store store && store.address() instanceof Value.Slot slot) {
                    int count = stores.containsKey(slot) ? 2 : 1;
                    stores.put(slot, new OnlyStore(block, store.value(), count));
                }
            }
        }

        Map<Value, Value> replacements = new HashMap<>();
        for (BasicBlock block : graph.getOrder()) {
            Map<Value.Slot, Value> latest = new HashMap<>();
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Store store && store.address() instanceof Value.Slot slot) {
                    latest.put(slot, store.value());
                }
                if (!(instruction instanceof Instruction.Load load) || !(load.address() instanceof Value.Slot slot)
                        || escaping.contains(slot)) continue;

                OnlyStore only = stores.get(slot);
                if (latest.containsKey(slot)) {
                    replacements.put(load.result(), latest.get(slot));
                } else if (only != null && only.count() == 1 && only.block() != block && graph.dominates(only.block(), block)) {
                    replacements.put(load.result(), only.value());
                } else {
                    latest.put(slot, load.result());
                }
            }
        }
        /* @HINT: That a variable is never null says nothing about the value before it was checked, so do not pass it on */
        Rewriter.replace(function, replacements);
        for (BasicBlock block : function.getBlocks()) {
            block.getInstructions().removeIf(instruction -> instruction.result() != null && replacements.containsKey(instruction.result()));
        }
        return !replacements.isEmpty();
    }
}
