package com.codedev.antro.compiler.middle.optimize;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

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
 * Replaces values in a function by others.
 */
final class Rewriter {

    private Rewriter() {}

    /** Follow a chain of replacements to its end. */
    private static Value resolve(Map<Value, Value> replacements, Value value) {
        Value next;
        while ((next = replacements.get(value)) != null) value = next;
        return value;
    }

    static void replace(MirFunction function, Map<Value, Value> replacements) {
        if (replacements.isEmpty()) return;
        for (BasicBlock block : function.getBlocks()) {
            List<Instruction> instructions = new ArrayList<>(block.getInstructions().size());
            for (Instruction instruction : block.getInstructions()) {
                boolean changes = instruction.operands().stream().anyMatch(replacements::containsKey);
                instructions.add(!changes ? instruction : instruction.with(
                    instruction.result(), Instruction.map(instruction.operands(), value -> resolve(replacements, value))));
            }
            block.setInstructions(instructions);

            Terminator terminator = block.getTerminator();
            if (terminator.operands().stream().anyMatch(replacements::containsKey)) {
                block.setTerminator(terminator.with(
                    Instruction.map(terminator.operands(), value -> resolve(replacements, value)), target -> target));
            }
        }
    }
}
