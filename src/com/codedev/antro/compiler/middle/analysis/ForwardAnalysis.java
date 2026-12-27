package com.codedev.antro.compiler.middle.analysis;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;

import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Terminator;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Finds out what is true at the start of every block, by following the paths
 * through the graph until nothing changes.
 *
 * @param <S> what is known at one point. It must be a new object after every 
 * change, or be copied by `copy`.
 */
public abstract class ForwardAnalysis<S> {

    protected final ControlFlowGraph graph;
    private final Map<BasicBlock, S> starts = new HashMap<>();

    protected ForwardAnalysis(ControlFlowGraph graph) {
        this.graph = graph;
    }

    protected abstract S atEntry();

    protected abstract S copy(S state);

    /** Join what is known on two paths into the first. @return whether it changed. */
    protected abstract boolean merge(S into, S from);

    /** Update the state with everything that the block does. */
    protected abstract void apply(BasicBlock block, S state);

    /** What is known on one of the ways out of a block; null when it is never taken. */
    protected S along(BasicBlock block, Terminator terminator, int way, S state) {
        return copy(state);
    }

    public final void run() {
        Map<BasicBlock, Integer> positions = new HashMap<>();
        for (BasicBlock block : graph.getOrder()) positions.put(block, positions.size());

        TreeSet<Integer> pending = new TreeSet<>();
        starts.put(graph.getOrder().get(0), atEntry());
        pending.add(0);

        while (!pending.isEmpty()) {
            BasicBlock block = graph.getOrder().get(pending.pollFirst());
            S state = copy(starts.get(block));
            apply(block, state);

            Terminator terminator = block.getTerminator();
            for (int way = 0; way < terminator.successors().size(); way++) {
                BasicBlock next = terminator.successors().get(way);
                S arriving = along(block, terminator, way, state);
                if (arriving == null) continue;

                S known = starts.get(next);
                if (known == null) {
                    starts.put(next, arriving);
                    pending.add(positions.get(next));
                } else if (merge(known, arriving)) {
                    pending.add(positions.get(next));
                }
            }
        }
    }

    /** What is known at the start of a block; null when no path leads there. */
    public final S at(BasicBlock block) {
        S state = starts.get(block);
        return state == null ? null : copy(state);
    }
}
