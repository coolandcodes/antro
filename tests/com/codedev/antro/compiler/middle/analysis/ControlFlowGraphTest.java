package com.codedev.antro.compiler.middle.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.MirType;
import com.codedev.antro.compiler.middle.mir.Terminator;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * @INFO: The graph that every test looks at:
 *
 *   entry -> test -> body -> step -> test    (a loop)
 *            test -> end
 *            body -> end                     (a `break`)
 *   dead  -> end                             (nothing leads to `dead`)
 */
class ControlFlowGraphTest {

    private MirFunction function;
    private BasicBlock entry, test, body, step, end, dead;
    private ControlFlowGraph graph;

    @BeforeEach
    void buildGraph() {
        function = new MirFunction("sample", List.of(MirType.I1), MirType.VOID, null);
        entry = function.newBlock("entry");
        test = function.newBlock("test");
        body = function.newBlock("body");
        step = function.newBlock("step");
        end = function.newBlock("end");
        dead = function.newBlock("dead");

        entry.setTerminator(new Terminator.Jump(test));
        test.setTerminator(new Terminator.Branch(function.getParameters().get(0), body, end));
        body.setTerminator(new Terminator.Branch(function.getParameters().get(0), step, end));
        step.setTerminator(new Terminator.Jump(test));
        end.setTerminator(new Terminator.Return(null));
        dead.setTerminator(new Terminator.Jump(end));
        graph = new ControlFlowGraph(function);
    }

    @AfterEach
    void dropGraph() {
        function = null;
        graph = null;
    }

    @Test
    void leavesOutBlocksThatNothingLeadsTo() {
        int reachable = function.getBlocks().size() - 1;
        assertEquals(reachable, graph.getOrder().size());
        assertFalse(graph.isReachable(dead));
        assertFalse(graph.getPredecessors(end).contains(dead));
    }

    @Test
    void putsEveryBlockAfterItsDominator() {
        for (BasicBlock block : graph.getOrder()) {
            BasicBlock dominator = graph.getDominator(block);
            if (dominator == null) continue;
            assertTrue(graph.getOrder().indexOf(dominator) < graph.getOrder().indexOf(block));
        }
    }

    @Test
    void findsTheBlockThatEveryPathGoesThrough() {
        assertNull(graph.getDominator(entry));
        assertEquals(test, graph.getDominator(end));
        assertTrue(graph.dominates(test, step));
        assertFalse(graph.dominates(body, end));
    }

    @Test
    void findsTheLoop() {
        List<ControlFlowGraph.BackEdge> edges = graph.getBackEdges();
        ControlFlowGraph.BackEdge expected = new ControlFlowGraph.BackEdge(step, test);
        assertEquals(List.of(expected), edges);
        assertEquals(Set.of(test, body, step), graph.getLoop(expected));
    }
}
