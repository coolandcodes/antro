package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.codedev.antro.compiler.middle.analysis.ControlFlowGraph;
import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.Terminator;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Dead code elimination on the level of blocks: drops blocks that nothing 
 * leads to, skips blocks that only jump on, and joins blocks that always 
 * follow each other.
 */
final class GraphCleaner {

    private GraphCleaner() {}

    static boolean run(MirFunction function) {
        boolean changed = false;
        while (cleanOnce(function)) changed = true;
        return changed;
    }

    private static boolean cleanOnce(MirFunction function) {
        boolean changed = false;
        for (BasicBlock block : function.getBlocks()) {
            Terminator terminator = block.getTerminator();
            if (terminator instanceof Terminator.Branch branch) {
                if (branch.condition() instanceof Value.Constant known) {
                    block.setTerminator(new Terminator.Jump(known.isZero() ? branch.otherwise() : branch.then()));
                    changed = true;
                } else if (branch.then() == branch.otherwise()) {
                    block.setTerminator(new Terminator.Jump(branch.then()));
                    changed = true;
                }
            }
        }

        for (BasicBlock block : function.getBlocks()) {
            Terminator before = block.getTerminator();
            Terminator after = before.with(before.operands(), GraphCleaner::skipEmpty);
            if (!after.successors().equals(before.successors())) {
                block.setTerminator(after);
                changed = true;
            }
        }

        ControlFlowGraph graph = new ControlFlowGraph(function);
        if (graph.getOrder().size() != function.getBlocks().size()) changed = true;
        Set<BasicBlock> joined = new HashSet<>();
        for (BasicBlock block : graph.getOrder()) {
            while (!joined.contains(block) && block.getTerminator() instanceof Terminator.Jump jump && jump.target() != block
                    && jump.target() != function.getEntry() && graph.getPredecessors(jump.target()).size() == 1) {
                BasicBlock next = jump.target();
                List<Instruction> all = new ArrayList<>(block.getInstructions());
                all.addAll(next.getInstructions());
                block.setInstructions(all);
                block.setTerminator(next.getTerminator());
                joined.add(next);
                changed = true;
            }
        }
        List<BasicBlock> kept = new ArrayList<>(graph.getOrder());
        kept.removeAll(joined);
        function.setBlocks(kept);
        return changed;
    }

    private static BasicBlock skipEmpty(BasicBlock target) {
        BasicBlock current = target;
        /* @HINT: The limit is for empty blocks that jump in a circle, as in `while (true) { }` */
        for (int steps = 0; steps < 64; steps++) {
            if (!current.getInstructions().isEmpty() || !(current.getTerminator() instanceof Terminator.Jump jump)
                    || jump.target() == current) return current;
            current = jump.target();
        }
        return target;
    }
}
