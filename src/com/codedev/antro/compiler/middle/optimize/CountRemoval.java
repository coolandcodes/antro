package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
 * Removes the counting of references where it makes no difference.
 *
 * @INFO: Three cases:
 *   - what is part of the program, or null, is not counted at all
 *   - a new value that is only counted, never used, needs not be made
 *   - one reference more and then one less, while nothing in between can take 
 *     away any of the others
 */
final class CountRemoval {

    private CountRemoval() {}

    static boolean run(MirFunction function, Effects effects) {
        boolean changed = removeUnusedValues(function, effects);
        for (BasicBlock block : function.getBlocks()) {
            changed |= block.getInstructions().removeIf(instruction -> counted(instruction) != null && !(counted(instruction) instanceof Value.Temp));
            while (removePair(block, effects)) changed = true;
        }
        return changed;
    }

    private static Value counted(Instruction instruction) {
        return switch (instruction) {
            case Instruction.Retain retain -> retain.value();
            case Instruction.Release release -> release.value();
            default -> null;
        };
    }

    private static boolean removeUnusedValues(MirFunction function, Effects effects) {
        Map<Value, Instruction.Call> made = new HashMap<>();
        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Call call && call.result() != null && effects.canDrop(call.callee())) made.put(call.result(), call);
            }
        }
        if (made.isEmpty()) return false;

        Set<Value> counted = new HashSet<>();
        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                if (counted(instruction) != null) counted.add(counted(instruction));
                else instruction.operands().forEach(made::remove);
            }
            block.getTerminator().operands().forEach(made::remove);
        }
        made.keySet().retainAll(counted);
        if (made.isEmpty()) return false;

        for (BasicBlock block : function.getBlocks()) {
            List<Instruction> kept = new ArrayList<>(block.getInstructions());
            kept.removeIf(instruction -> made.containsKey(counted(instruction)) || (instruction instanceof Instruction.Call call && made.containsKey(call.result())));
            block.setInstructions(kept);
        }
        return true;
    }

    private static boolean removePair(BasicBlock block, Effects effects) {
        List<Instruction> instructions = block.getInstructions();
        Map<Value, Integer> open = new HashMap<>();
        for (int index = 0; index < instructions.size(); index++) {
            switch (instructions.get(index)) {
                case Instruction.Retain retain -> open.put(retain.value(), index);
                case Instruction.Release release -> {
                    Integer start = open.get(release.value());
                    if (start != null) {
                        List<Instruction> kept = new ArrayList<>(instructions);
                        kept.remove(index);
                        kept.remove((int) start);
                        block.setInstructions(kept);
                        return true;
                    }
                    open.clear();
                }
                /* @HINT: A function that changes nothing only lets go of references that it made itself */
                case Instruction.Call call when effects.canWrite(call.callee()) -> open.clear();
                case Instruction.CallValue call -> open.clear();
                case Instruction.YieldPoint point -> open.clear();
                default -> { }
            }
        }
        return false;
    }
}
