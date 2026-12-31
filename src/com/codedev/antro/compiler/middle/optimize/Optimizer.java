package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.codedev.antro.compiler.frontend.modules.RuntimeLibrary;
import com.codedev.antro.compiler.middle.analysis.ControlFlowGraph;
import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.MirModule;
import com.codedev.antro.compiler.middle.mir.Terminator;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Runs the optimizations on the mid-level IR, in an order in which each one 
 * makes work for the next.
 *
 * @INFO: LLVM runs after this and does the general work on registers, loops 
 * and arithmetic. The steps here are about what only this compiler knows: that 
 * a function never panics, that a value is never null, that a call to the 
 * runtime has no effect, and which implementation a trait stands for.
 */
public final class Optimizer {

    private static final int ROUNDS = 3;

    private final MirModule module;
    private final RuntimeLibrary library;
    private final boolean isEnabled;

    public Optimizer(MirModule module, RuntimeLibrary library, boolean isEnabled) {
        this.module = module;
        this.library = library;
        this.isEnabled = isEnabled;
    }

    public void run() {
        for (MirFunction function : module.getFunctions().values()) removeNotes(function);

        if (isEnabled) {
            Effects effects = new Effects(module, library);
            for (int round = 0; round < ROUNDS; round++) {
                for (MirFunction function : module.getFunctions().values()) simplify(function, effects);
                removeUnusedFunctions();
                effects = new Effects(module, library);

                boolean changed = false;
                Inliner inliner = new Inliner(module, effects);
                for (MirFunction function : fromTheInside()) changed |= inliner.run(function);
                removeUnusedFunctions();
                effects = new Effects(module, library);
                if (!changed && round > 0) break;
            }
            for (MirFunction function : module.getFunctions().values()) {
                simplify(function, effects);
                BarrierRemoval.run(function);
            }
            removeUnusedFunctions();
            StackPlacement.run(module);
        }
        if (module.usesActors()) YieldPlacement.run(module);
    }

    private void simplify(MirFunction function, Effects effects) {
        for (int turn = 0; turn < 6; turn++) {
            boolean changed = removePanicChecks(function, effects);
            changed |= GraphCleaner.run(function);
            changed |= ConstantPropagation.run(function);
            changed |= CopyPropagation.run(function);
            changed |= CallResolver.run(function);
            changed |= CountRemoval.run(function, effects);
            changed |= ScalarReplacement.run(function);
            changed |= GraphCleaner.run(function);
            changed |= DeadCode.run(function, effects);
            if (!changed) return;
        }
    }

    /** After a call that never panics there is nothing to check. */
    private boolean removePanicChecks(MirFunction function, Effects effects) {
        boolean changed = false;
        for (BasicBlock block : function.getBlocks()) {
            if (block.getTerminator() instanceof Terminator.CheckPanic check && !effects.canPanic(check.callee())) {
                block.setTerminator(new Terminator.Jump(check.next()));
                changed = true;
            }
        }
        return changed;
    }

    private void removeNotes(MirFunction function) {
        for (BasicBlock block : function.getBlocks()) {
            block.getInstructions().removeIf(Instruction::isNote);
            if (block.getTerminator() instanceof Terminator.MissingValue) block.setTerminator(new Terminator.Never());
        }
        function.setBlocks(new ArrayList<>(new ControlFlowGraph(function).getOrder()));
    }

    /** Functions that call no others first, so that a function is small before it is moved into its callers. */
    private List<MirFunction> fromTheInside() {
        List<MirFunction> order = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (MirFunction function : module.getFunctions().values()) visit(function, seen, order);
        return order;
    }

    private void visit(MirFunction function, Set<String> seen, List<MirFunction> order) {
        if (function == null || !seen.add(function.getName())) return;
        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Call call) visit(module.getFunction(call.callee()), seen, order);
            }
        }
        order.add(function);
    }

    /** Drop functions that nothing calls any more. */
    private void removeUnusedFunctions() {
        Set<String> used = new HashSet<>();
        Deque<MirFunction> pending = new ArrayDeque<>();
        /* @HINT: A file without `begin` is not a program, so its functions stay for `--emit-ir` */
        boolean isProgram = module.getFunction("antro.begin") != null;
        for (MirFunction function : module.getFunctions().values()) {
            boolean isRoot = isProgram ? function.getName().equals("antro.begin") || function.getName().equals("antro.constants") : true;
            if (isRoot && used.add(function.getName())) pending.push(function);
        }
        while (!pending.isEmpty()) {
            for (BasicBlock block : pending.pop().getBlocks()) {
                for (Instruction instruction : block.getInstructions()) {
                    if (instruction instanceof Instruction.Call call) use(call.callee(), used, pending);
                    instruction.operands().forEach(operand -> useAddress(operand, used, pending));
                }
                block.getTerminator().operands().forEach(operand -> useAddress(operand, used, pending));
            }
        }
        module.getFunctions().keySet().retainAll(used);
    }

    private void useAddress(Value operand, Set<String> used, Deque<MirFunction> pending) {
        if (operand instanceof Value.FunctionAddress address) use(address.name(), used, pending);
        if (operand instanceof Value.FunctionObject function) use(function.name(), used, pending);
    }

    private void use(String name, Set<String> used, Deque<MirFunction> pending) {
        MirFunction function = module.getFunction(name);
        if (function != null && used.add(name)) pending.push(function);
    }
}
