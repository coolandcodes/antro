package com.codedev.antro.compiler.middle.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.MirFunction;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The shape of a function: which blocks lead where, which can be reached, 
 * which must come first (dominators) and which form loops.
 *
 * @NOTE: This is a snapshot. Make a new one after changing the blocks.
 */
public final class ControlFlowGraph {

    /** An edge from inside a loop back to its first block. */
    public record BackEdge(BasicBlock from, BasicBlock header) {}

    // @INFO: Reachable blocks only, each one before the blocks it leads to (loops aside)
    private final List<BasicBlock> order = new ArrayList<>();
    private final Map<BasicBlock, Integer> positions = new HashMap<>();
    private final Map<BasicBlock, List<BasicBlock>> predecessors = new HashMap<>();
    private final int[] dominators;

    public ControlFlowGraph(MirFunction function) {
        sort(function.getEntry());
        for (BasicBlock block : order) predecessors.put(block, new ArrayList<>());
        for (BasicBlock block : order) {
            for (BasicBlock next : block.getTerminator().successors()) predecessors.get(next).add(block);
        }
        dominators = findDominators();
    }

    /** Reverse postorder, without recursion because generated code can be very long. */
    private void sort(BasicBlock entry) {
        Deque<BasicBlock> path = new ArrayDeque<>();
        Deque<Iterator<BasicBlock>> pending = new ArrayDeque<>();
        Set<BasicBlock> seen = new HashSet<>();
        Deque<BasicBlock> finished = new ArrayDeque<>();

        path.push(entry);
        pending.push(entry.getTerminator().successors().iterator());
        seen.add(entry);

        while (!path.isEmpty()) {
            if (pending.peek().hasNext()) {
                BasicBlock next = pending.peek().next();
                if (seen.add(next)) {
                    path.push(next);
                    pending.push(next.getTerminator().successors().iterator());
                }
            } else {
                finished.push(path.pop());
                pending.pop();
            }
        }
        order.addAll(finished);
        for (int index = 0; index < order.size(); index++) positions.put(order.get(index), index);
    }

    /**
     * @INFO: Cooper, Harvey and Kennedy, "A Simple, Fast Dominance Algorithm".
     */
    private int[] findDominators() {
        int[] found = new int[order.size()];
        java.util.Arrays.fill(found, -1);
        found[0] = 0;

        boolean changed = true;
        while (changed) {
            changed = false;
            for (int index = 1; index < order.size(); index++) {
                int common = -1;
                for (BasicBlock previous : predecessors.get(order.get(index))) {
                    int position = positions.get(previous);
                    if (found[position] < 0) continue;
                    common = common < 0 ? position : intersect(found, position, common);
                }
                if (found[index] != common) {
                    found[index] = common;
                    changed = true;
                }
            }
        }
        return found;
    }

    private int intersect(int[] found, int left, int right) {
        while (left != right) {
            while (left > right) left = found[left];
            while (right > left) right = found[right];
        }
        return left;
    }

    public List<BasicBlock> getOrder() {
        return order;
    }

    public boolean isReachable(BasicBlock block) {
        return positions.containsKey(block);
    }

    public List<BasicBlock> getPredecessors(BasicBlock block) {
        return predecessors.getOrDefault(block, List.of());
    }

    /** The closest block that every path to this one goes through; null for the entry. */
    public BasicBlock getDominator(BasicBlock block) {
        int position = positions.get(block);
        return position == 0 ? null : order.get(dominators[position]);
    }

    /** Whether every path to the second block goes through the first. */
    public boolean dominates(BasicBlock first, BasicBlock second) {
        int target = positions.get(first), position = positions.get(second);
        while (position > target) position = dominators[position];
        return position == target;
    }

    /** The edges that close a loop. */
    public List<BackEdge> getBackEdges() {
        List<BackEdge> edges = new ArrayList<>();
        for (BasicBlock block : order) {
            for (BasicBlock next : block.getTerminator().successors()) {
                if (positions.get(next) <= positions.get(block) && dominates(next, block)) edges.add(new BackEdge(block, next));
            }
        }
        return edges;
    }

    /** Every block of the loop that an edge closes. */
    public Set<BasicBlock> getLoop(BackEdge edge) {
        Set<BasicBlock> loop = new HashSet<>(List.of(edge.header()));
        Deque<BasicBlock> pending = new ArrayDeque<>(List.of(edge.from()));
        while (!pending.isEmpty()) {
            BasicBlock block = pending.pop();
            if (loop.add(block)) pending.addAll(getPredecessors(block));
        }
        return loop;
    }
}
