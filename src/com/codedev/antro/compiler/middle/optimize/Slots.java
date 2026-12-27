package com.codedev.antro.compiler.middle.optimize;

import java.util.HashSet;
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
 * What happens to the slots of a function.
 */
final class Slots {

    private Slots() {}

    /** The slots whose address goes somewhere, so that others can read or change them. */
    static Set<Value.Slot> findEscaping(MirFunction function) {
        Set<Value.Slot> escaping = new HashSet<>();
        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Load) continue;
                if (instruction instanceof Instruction.Store store) {
                    if (store.value() instanceof Value.Slot slot) escaping.add(slot);
                    continue;
                }
                for (Value operand : instruction.operands()) {
                    if (operand instanceof Value.Slot slot) escaping.add(slot);
                }
            }
            for (Value operand : block.getTerminator().operands()) {
                if (operand instanceof Value.Slot slot) escaping.add(slot);
            }
        }
        return escaping;
    }
}
