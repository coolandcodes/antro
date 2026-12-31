package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.frontend.modules.RuntimeLibrary;
import com.codedev.antro.compiler.middle.analysis.ControlFlowGraph;
import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.MirModule;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Works out for every function whether it can panic and whether it has any 
 * effect besides its result. LLVM cannot find this out, because it does not 
 * know what the functions of the runtime do.
 *
 * @INFO: Three facts per function:
 *   - `panics`: it can start a panic, by itself or through a call
 *   - `writes`: it can change something that others see, or do I/O
 *   - `loops`: it might never end, so a call to it cannot just be dropped
 */
final class Effects {

    /** Functions of the runtime that only make a new value from their arguments. */
    private static final Set<String> PURE = Set.of(
        "antro_alloc_block", "antro_arr_new", "antro_arr_length", "antro_arr_contains", "antro_arr_join",
        "antro_str_concat", "antro_to_str", "antro_any_equal", "antro_any_is",
        "antro_error_new", "antro_err_message", "antro_err_cause", "antro_err_is_ejected", "antro_err_unwrap",
        "antro_get_type", "antro_copy", "antro_clone", "antro_own", "antro_is_remote", "antro_region_depth",
        "fabs", "pow", "sqrt", "floor", "ceil", "round", "sin", "cos", "tan", "asin", "acos", "atan", "atan2",
        "exp", "log", "log2", "log10"
    );

    /** Functions of the runtime that can panic but have no other effect. */
    private static final Set<String> ONLY_PANIC = Set.of(
        "antro_arr_at", "antro_arr_slice", "antro_any_require", "antro_any_to_double", "antro_any_to_integer",
        "antro_any_to_pointer", "antro_any_compare"
    );

    /** Functions of the runtime that have an effect but never panic. */
    private static final Set<String> ONLY_WRITE = Set.of(
        "antro_panic_again", "antro_eject", "antro_report", "antro_take_panic", "antro_send", "antro_message_new", "antro_message_free",
        "antro_stack_drop", "antro_copy_any", "antro_clone_any", "antro_own_any", "antro_arr_reverse", "antro_actor_new", "antro_actor_supervise",
        "antro_region_enter", "antro_region_leave", "antro_region_reset", "antro_yield_now"
    );

    private record Facts(boolean panics, boolean writes, boolean loops) {}

    private final MirModule module;
    private final RuntimeLibrary library;
    private final Map<String, Facts> facts = new HashMap<>();

    Effects(MirModule module, RuntimeLibrary library) {
        this.module = module;
        this.library = library;
        update();
    }

    /** Look at every function again. The first guess is that none has an effect; calls correct that. */
    void update() {
        facts.clear();
        for (String name : module.getFunctions().keySet()) facts.put(name, new Facts(false, false, false));
        boolean changed = true;
        while (changed) {
            changed = false;
            for (MirFunction function : module.getFunctions().values()) {
                Facts found = look(function);
                changed |= !found.equals(facts.put(function.getName(), found));
            }
        }
    }

    private Facts look(MirFunction function) {
        Facts before = facts.get(function.getName());
        boolean panics = before.panics(), writes = before.writes(), loops = before.loops();
        ControlFlowGraph graph = new ControlFlowGraph(function);
        loops |= !graph.getBackEdges().isEmpty();

        for (BasicBlock block : graph.getOrder()) {
            for (Instruction instruction : block.getInstructions()) {
                switch (instruction) {
                    case Instruction.Store store -> writes |= !(store.address() instanceof Value.Slot);
                    case Instruction.Barrier barrier -> writes = true;
                    case Instruction.Call call -> {
                        panics |= canPanic(call.callee());
                        writes |= canWrite(call.callee());
                        /* @HINT: A function that calls itself might never end */
                        loops |= call.callee().equals(function.getName()) || (facts.containsKey(call.callee()) && facts.get(call.callee()).loops());
                    }
                    case Instruction.CallValue call -> panics = writes = loops = true;
                    default -> { }
                }
            }
        }
        return new Facts(panics, writes, loops || isInCircle(function.getName()));
    }

    private final Map<String, Boolean> circles = new HashMap<>();

    /** Whether a function can call itself through others. */
    private boolean isInCircle(String name) {
        return circles.computeIfAbsent(name, start -> {
            Set<String> seen = new HashSet<>();
            Deque<String> pending = new ArrayDeque<>(List.of(start));
            while (!pending.isEmpty()) {
                MirFunction function = module.getFunction(pending.pop());
                if (function == null) continue;
                for (BasicBlock block : function.getBlocks()) {
                    for (Instruction instruction : block.getInstructions()) {
                        if (!(instruction instanceof Instruction.Call call)) continue;
                        if (call.callee().equals(start)) return true;
                        if (seen.add(call.callee())) pending.push(call.callee());
                    }
                }
            }
            return false;
        });
    }

    boolean isRecursive(String name) {
        return isInCircle(name);
    }

    boolean canPanic(String name) {
        if (facts.containsKey(name)) return facts.get(name).panics();
        if (PURE.contains(name) || ONLY_WRITE.contains(name)) return false;
        return !library.isHarmless(name);
    }

    boolean canWrite(String name) {
        if (facts.containsKey(name)) return facts.get(name).writes();
        return !PURE.contains(name) && !ONLY_PANIC.contains(name) && !library.isPure(name);
    }

    /** Whether a call whose result nobody uses can be left out. */
    boolean canDrop(String name) {
        if (canPanic(name) || canWrite(name)) return false;
        return !facts.containsKey(name) || !facts.get(name).loops();
    }
}
