package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
 * The write barrier of the state cache only does something at the first change 
 * to an object in a message. A function runs inside one message, so a second 
 * barrier for the same object has nothing to do when the first one always 
 * comes before it. The same goes for an object that the function just made.
 */
final class BarrierRemoval {

    private BarrierRemoval() {}

    static void run(MirFunction function) {
        ControlFlowGraph graph = new ControlFlowGraph(function);
        Map<Value, List<BasicBlock>> covered = new HashMap<>();

        for (BasicBlock block : graph.getOrder()) {
            List<Instruction> kept = new ArrayList<>();
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Call call && call.callee().equals("antro_alloc_block")) {
                    covered.computeIfAbsent(call.result(), key -> new ArrayList<>()).add(block);
                }
                if (instruction instanceof Instruction.Barrier barrier) {
                    List<BasicBlock> places = covered.computeIfAbsent(barrier.base(), key -> new ArrayList<>());
                    if (places.stream().anyMatch(place -> graph.dominates(place, block))) continue;
                    places.add(block);
                }
                kept.add(instruction);
            }
            block.setInstructions(kept);
        }
    }
}
