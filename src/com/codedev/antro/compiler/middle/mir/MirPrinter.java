package com.codedev.antro.compiler.middle.mir;

import java.util.StringJoiner;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Writes the mid-level IR as text, for `--emit-mir`.
 */
public final class MirPrinter {

    private MirPrinter() {}

    public static String print(MirModule module) {
        StringBuilder text = new StringBuilder();
        for (MirFunction function : module.getFunctions().values()) text.append(print(function)).append('\n');
        return text.toString();
    }

    public static String print(MirFunction function) {
        StringBuilder text = new StringBuilder("fn ").append(function.getName()).append('(');
        StringJoiner parameters = new StringJoiner(", ");
        for (Value.Temp parameter : function.getParameters()) parameters.add(parameter + " " + parameter.type());
        text.append(parameters).append(") ").append(function.getReturnType()).append(" {\n");

        for (BasicBlock block : function.getBlocks()) {
            text.append(block).append(":\n");
            for (Instruction instruction : block.getInstructions()) {
                if (!instruction.isNote()) text.append("    ").append(print(instruction)).append('\n');
            }
            text.append("    ").append(print(block.getTerminator())).append('\n');
        }
        return text.append("}\n").toString();
    }

    private static String print(Instruction instruction) {
        String detail = switch (instruction) {
            case Instruction.Binary i -> i.operator().name().toLowerCase();
            case Instruction.Compare i -> "is " + i.operator().name().toLowerCase();
            case Instruction.Cast i -> i.operator().name().toLowerCase() + " to " + i.result().type();
            case Instruction.Call i -> "call " + i.callee();
            case Instruction.CallValue i -> "call value";
            case Instruction.FieldAddress i -> "field " + i.position() + " of " + i.layout().name() + " at";
            case Instruction.Insert i -> "insert " + i.position();
            case Instruction.Extract i -> "extract " + i.position();
            case Instruction.SizeOf i -> "size of " + i.layout().name();
            default -> instruction.getClass().getSimpleName().toLowerCase();
        };
        StringJoiner operands = new StringJoiner(", ");
        for (Value operand : instruction.operands()) operands.add(operand.toString());
        String start = instruction.result() == null ? "" : instruction.result() + " = ";
        return start + detail + " " + operands;
    }

    private static String print(Terminator terminator) {
        return switch (terminator) {
            case Terminator.Jump t -> "jump " + t.target();
            case Terminator.Branch t -> "branch " + t.condition() + " ? " + t.then() + " : " + t.otherwise();
            case Terminator.CheckPanic t -> "check panic ? " + t.unwind() + " : " + t.next();
            case Terminator.Return t -> t.value() == null ? "return" : "return " + t.value();
            case Terminator.Never t -> "never";
            case Terminator.MissingValue t -> "missing value";
            case null -> "unfinished";
        };
    }
}
