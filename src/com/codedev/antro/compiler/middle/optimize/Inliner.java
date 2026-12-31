package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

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
 * Function inlining: puts the body of small functions in the place of calls 
 * to them. That saves the call, and the other optimizations then see both 
 * sides, for example that an argument is constant or that no error comes back.
 */
final class Inliner {

    private static final int SMALL = 40;
    private static final int CALLED_ONCE = 200;
    private static final int LARGEST_CALLER = 4000;

    private final MirModule module;
    private final Effects effects;
    private final Map<String, Integer> callers = new HashMap<>();

    Inliner(MirModule module, Effects effects) {
        this.module = module;
        this.effects = effects;
        for (MirFunction function : module.getFunctions().values()) {
            for (BasicBlock block : function.getBlocks()) {
                for (Instruction instruction : block.getInstructions()) {
                    if (instruction instanceof Instruction.Call call) callers.merge(call.callee(), 1, Integer::sum);
                }
            }
        }
    }

    boolean run(MirFunction caller) {
        boolean changed = false;
        for (int index = 0; index < caller.getBlocks().size() && caller.countInstructions() < LARGEST_CALLER; index++) {
            BasicBlock block = caller.getBlocks().get(index);
            for (int at = 0; at < block.getInstructions().size(); at++) {
                if (!(block.getInstructions().get(at) instanceof Instruction.Call call) || !shouldInline(caller, call)) continue;
                inline(caller, block, at, call);
                changed = true;
                break; // @HINT: the rest of the block is in a new block, which the outer loop reaches later
            }
        }
        return changed;
    }

    private boolean shouldInline(MirFunction caller, Instruction.Call call) {
        MirFunction callee = module.getFunction(call.callee());
        if (callee == null || callee == caller || callee.isExported() || effects.isRecursive(callee.getName())) return false;
        int limit = callers.getOrDefault(callee.getName(), 0) == 1 ? CALLED_ONCE : SMALL;
        if (callee.countInstructions() > limit) return false;

        /* @HINT: A function counts its own regions, from the depth at its start; that does not survive a move */
        return callee.getBlocks().stream().flatMap(block -> block.getInstructions().stream())
            .noneMatch(instruction -> instruction instanceof Instruction.Call inner && inner.callee().equals("antro_region_reset"));
    }

    private void inline(MirFunction caller, BasicBlock block, int at, Instruction.Call call) {
        MirFunction callee = module.getFunction(call.callee());
        Map<Value, Value> values = new HashMap<>();
        Map<BasicBlock, BasicBlock> blocks = new IdentityHashMap<>();
        for (int index = 0; index < callee.getParameters().size(); index++) {
            values.put(callee.getParameters().get(index), call.arguments().get(index));
        }

        BasicBlock rest = caller.newBlock(block.getName() + ".rest");
        rest.setInstructions(new ArrayList<>(block.getInstructions().subList(at + 1, block.getInstructions().size())));
        rest.setTerminator(block.getTerminator());
        block.setInstructions(new ArrayList<>(block.getInstructions().subList(0, at)));

        /* @HINT: The slots of the callee start as zero in every call */
        for (Value.Slot slot : callee.getSlots()) {
            Value.Slot copy = caller.newSlot(slot.content(), slot.name(), slot.symbol());
            values.put(slot, copy);
            if (callee.getTexts().contains(slot)) caller.getTexts().add(copy);
            block.getInstructions().add(new Instruction.Store(new Value.Constant(slot.content(), null), copy, null));
        }
        Value.Slot result = call.result() == null ? null : caller.newSlot(call.returnType(), "inlined", null);
        for (BasicBlock source : callee.getBlocks()) blocks.put(source, caller.newBlock(source.getName()));

        /* @HINT: Make every new temp first, because a block can come before the one that makes its values */
        for (BasicBlock source : callee.getBlocks()) {
            for (Instruction instruction : source.getInstructions()) {
                if (instruction.result() == null) continue;
                Value.Temp copy = caller.newTemp(instruction.result().type());
                values.put(instruction.result(), copy);
                if (callee.getNeverNull().contains(instruction.result())) caller.getNeverNull().add(copy);
                if (callee.getTexts().contains(instruction.result())) caller.getTexts().add(copy);
            }
        }

        for (BasicBlock source : callee.getBlocks()) {
            BasicBlock target = blocks.get(source);
            for (Instruction instruction : source.getInstructions()) {
                Value.Temp copy = instruction.result() == null ? null : (Value.Temp) values.get(instruction.result());
                target.getInstructions().add(instruction.with(
                    copy, Instruction.map(instruction.operands(), value -> values.getOrDefault(value, value))));
            }
            if (source.getTerminator() instanceof Terminator.Return leave) {
                if (result != null) {
                    target.getInstructions().add(new Instruction.Store(
                        values.getOrDefault(leave.value(), leave.value()), result, null));
                }
                target.setTerminator(new Terminator.Jump(rest));
            } else {
                target.setTerminator(source.getTerminator().with(
                    Instruction.map(source.getTerminator().operands(), value -> values.getOrDefault(value, value)), blocks::get));
            }
        }
        block.setTerminator(new Terminator.Jump(blocks.get(callee.getEntry())));
        if (result != null) rest.getInstructions().add(0, new Instruction.Load(call.result(), result, null, false));
    }
}
