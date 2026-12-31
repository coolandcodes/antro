package com.codedev.antro.compiler.middle.optimize;

import java.util.HashMap;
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
 * Turns a call through a value into a plain call where the function is known.
 *
 * @INFO: That is so when the value is made in the same function, which happens 
 * a lot after a function such as `map` was moved into its caller. The plain
 * call can then be moved in as well, and the environment turns into variables.
 */
final class CallResolver {

    private CallResolver() {}

    static boolean run(MirFunction function) {
        Map<Value, Value> places = new HashMap<>();  // @INFO: where the address of the code is, and the value that it belongs to
        Map<Value, String> made = new HashMap<>();
        boolean hasCalls = false;
        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                hasCalls |= instruction instanceof Instruction.CallValue;
                if (instruction instanceof Instruction.FieldAddress address && address.position() == 1) places.put(address.result(), address.base());
            }
        }
        if (!hasCalls) return false;

        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Store store && store.value() instanceof Value.FunctionAddress code
                        && places.containsKey(store.address())) made.put(places.get(store.address()), code.name());
            }
        }

        Map<Value, String> known = new HashMap<>();
        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                if (!(instruction instanceof Instruction.Load load) || !places.containsKey(load.address())) continue;
                Value owner = places.get(load.address());
                String name = owner instanceof Value.FunctionObject object ? object.name() : made.get(owner);
                if (name != null) known.put(load.result(), name);
            }
        }

        boolean changed = false;
        for (BasicBlock block : function.getBlocks()) {
            List<Instruction> instructions = block.getInstructions();
            for (int index = 0; index < instructions.size(); index++) {
                if (!(instructions.get(index) instanceof Instruction.CallValue call) || !known.containsKey(call.function())) continue;
                String name = known.get(call.function());
                instructions.set(index, new Instruction.Call(call.result(), name, call.returnType(), call.arguments(), call.at()));
                if (index == instructions.size() - 1 && block.getTerminator() instanceof Terminator.CheckPanic check
                        && check.callee().equals(Instruction.CallValue.NAME)) {
                    block.setTerminator(new Terminator.CheckPanic(name, check.next(), check.unwind()));
                }
                changed = true;
            }
        }
        return changed;
    }
}
