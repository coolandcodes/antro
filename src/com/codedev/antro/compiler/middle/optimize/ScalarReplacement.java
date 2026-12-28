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
import com.codedev.antro.compiler.middle.mir.TypeLayout;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Turns the fields of an object into variables when the object never leaves
 * the function, so that it needs no memory at all.
 */
final class ScalarReplacement {

    private ScalarReplacement() {}

    static boolean run(MirFunction function) {
        Map<Value, TypeLayout> objects = findLocalObjects(function);
        if (objects.isEmpty()) return false;

        Map<Value, List<Value.Slot>> fields = new HashMap<>();
        objects.forEach((object, layout) -> {
            List<Value.Slot> slots = new ArrayList<>();
            for (int index = 0; index < layout.fields().size(); index++) {
                slots.add(function.newSlot(layout.fields().get(index), "field", null));
            }
            fields.put(object, slots);
        });

        Map<Value, Value> addresses = new HashMap<>();
        for (BasicBlock block : function.getBlocks()) {
            List<Instruction> kept = new ArrayList<>();
            for (Instruction instruction : block.getInstructions()) {
                switch (instruction) {
                    case Instruction.Call call when fields.containsKey(call.result()) -> {
                        /* @HINT: In a loop, every turn makes a new object with empty fields */
                        for (Value.Slot slot : fields.get(call.result())) {
                            kept.add(new Instruction.Store(new Value.Constant(slot.content(), null), slot, null));
                        }
                    }
                    case Instruction.FieldAddress address when fields.containsKey(address.base()) ->
                        addresses.put(address.result(), fields.get(address.base()).get(address.position()));
                    case Instruction.Load load when fields.containsKey(load.address()) ->
                        /* @HINT: The address of an object is also that of its first field, the type */
                        kept.add(load.with(load.result(), List.of(fields.get(load.address()).get(0))));
                    case Instruction.Barrier barrier when fields.containsKey(barrier.base()) -> { }
                    case Instruction.Release release when fields.containsKey(release.value()) -> {
                        /* @HINT: That was its only reference, so now its fields let go of their values */
                        TypeLayout layout = objects.get(release.value());
                        for (int index = 0; index < layout.fields().size(); index++) {
                            if (!layout.isCounted(index)) continue;
                            Value.Temp held = function.newTemp(layout.fields().get(index));
                            kept.add(new Instruction.Load(held, fields.get(release.value()).get(index), null, false));
                            kept.add(new Instruction.Release(held));
                        }
                    }
                    default -> kept.add(instruction);
                }
            }
            block.setInstructions(kept);
        }
        Rewriter.replace(function, addresses);
        return true;
    }

    /** New objects of which only the fields are used, each through its own address. */
    private static Map<Value, TypeLayout> findLocalObjects(MirFunction function) {
        Map<Value, TypeLayout> objects = new HashMap<>();
        Map<Value, Value> bases = new HashMap<>();
        Set<Value> leaving = new HashSet<>();

        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                if (instruction instanceof Instruction.Call call && call.callee().equals("antro_alloc_block")) objects.put(call.result(), null);
                if (instruction instanceof Instruction.FieldAddress address) bases.put(address.result(), address.base());
            }
        }
        for (BasicBlock block : function.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                switch (instruction) {
                    case Instruction.FieldAddress address -> {
                        if (!objects.containsKey(address.base())) continue;
                        TypeLayout known = objects.put(address.base(), address.layout());
                        /* @HINT: An enum item is also seen through a shorter layout; leave those alone */
                        if (known != null && !known.equals(address.layout())) leaving.add(address.base());
                    }
                    case Instruction.Load load -> { }
                    case Instruction.Barrier barrier -> { }
                    case Instruction.Release release -> { }
                    case Instruction.Store store -> leave(store.value(), bases, leaving);
                    default -> instruction.operands().forEach(operand -> leave(operand, bases, leaving));
                }
            }
            block.getTerminator().operands().forEach(operand -> leave(operand, bases, leaving));
        }
        objects.entrySet().removeIf(entry -> entry.getValue() == null || leaving.contains(entry.getKey()));
        return objects;
    }

    private static void leave(Value value, Map<Value, Value> bases, Set<Value> leaving) {
        leaving.add(value);
        if (bases.containsKey(value)) leaving.add(bases.get(value));
    }
}
