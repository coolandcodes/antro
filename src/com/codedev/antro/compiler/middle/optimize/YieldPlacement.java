package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.codedev.antro.compiler.middle.analysis.ControlFlowGraph;
import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.MirModule;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Puts the places in where a fibre can let others run: at the end of every 
 * turn of a loop, and at the start of every function that can call itself. 
 * Everything else ends by itself after a while.
 */
final class YieldPlacement {

    private YieldPlacement() {}

    static void run(MirModule module) {
        for (MirFunction function : module.getFunctions().values()) {
            Set<BasicBlock> ends = new HashSet<>();
            for (ControlFlowGraph.BackEdge edge : new ControlFlowGraph(function).getBackEdges()) ends.add(edge.from());
            for (BasicBlock block : ends) block.getInstructions().add(new Instruction.YieldPoint());
            if (callsItself(module, function)) function.getEntry().getInstructions().add(0, new Instruction.YieldPoint());
        }
    }

    private static boolean callsItself(MirModule module, MirFunction function) {
        Set<String> seen = new HashSet<>();
        Deque<MirFunction> pending = new ArrayDeque<>(List.of(function));
        while (!pending.isEmpty()) {
            for (BasicBlock block : pending.pop().getBlocks()) {
                for (Instruction instruction : block.getInstructions()) {
                    if (instruction instanceof Instruction.CallValue) return true; // @HINT: nobody knows, so better be safe
                    if (!(instruction instanceof Instruction.Call call)) continue;
                    if (call.callee().equals(function.getName())) return true;
                    MirFunction callee = module.getFunction(call.callee());
                    /* @HINT: A function of another file can come back to this one */
                    if (callee == null && call.callee().startsWith("antro.")) return true;
                    if (callee != null && seen.add(call.callee())) pending.push(callee);
                }
            }
        }
        return false;
    }
}
