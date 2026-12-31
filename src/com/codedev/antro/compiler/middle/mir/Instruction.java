package com.codedev.antro.compiler.middle.mir;

import java.util.ArrayList;
import java.util.List;

import com.codedev.antro.compiler.frontend.lexer.Token;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * One step inside a basic block. Instructions never change; an optimization
 * replaces them.
 */
public sealed interface Instruction {

    enum BinaryOperator {
        ADD, SUB, MUL, SDIV, UDIV, SREM, UREM, AND, OR, XOR, SHL, ASHR, LSHR, FADD, FSUB, FMUL, FDIV, FREM
    }

    enum CompareOperator {
        EQ, NE, SLT, SLE, SGT, SGE, ULT, ULE, UGT, UGE, FEQ, FLT, FLE, FGT, FGE
    }

    enum CastOperator {
        TRUNC, SEXT, ZEXT, SITOFP, UITOFP, FPEXT, FPTRUNC, BITS_OF_DOUBLE, POINTER_TO_INT
    }

    /** The value that the instruction makes, or null. */
    default Value.Temp result() {
        return null;
    }

    List<Value> operands();

    /** The same instruction with other operands and, when it has one, another result. */
    Instruction with(Value.Temp result, List<Value> operands);

    /** Whether the only thing that the instruction does is to make its result. */
    default boolean isPure() {
        return true;
    }

    record Load(Value.Temp result, Value address, Token at, boolean checked) implements Instruction {
        public List<Value> operands() { return List.of(address); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Load(result, o.get(0), at, checked); }
    }

    record Store(Value value, Value address, Token at) implements Instruction {
        public List<Value> operands() { return List.of(value, address); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Store(o.get(0), o.get(1), at); }
        public boolean isPure() { return false; }
    }

    record Binary(Value.Temp result, BinaryOperator operator, Value left, Value right) implements Instruction {
        public List<Value> operands() { return List.of(left, right); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Binary(result, operator, o.get(0), o.get(1)); }
    }

    record Compare(Value.Temp result, CompareOperator operator, Value left, Value right) implements Instruction {
        public List<Value> operands() { return List.of(left, right); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Compare(result, operator, o.get(0), o.get(1)); }
    }

    record Cast(Value.Temp result, CastOperator operator, Value value) implements Instruction {
        public List<Value> operands() { return List.of(value); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Cast(result, operator, o.get(0)); }
    }

    record Select(Value.Temp result, Value condition, Value left, Value right) implements Instruction {
        public List<Value> operands() { return List.of(condition, left, right); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Select(result, o.get(0), o.get(1), o.get(2)); }
    }

    record FieldAddress(Value.Temp result, TypeLayout layout, Value base, int position) implements Instruction {
        public List<Value> operands() { return List.of(base); }
        public Instruction with(Value.Temp result, List<Value> o) { return new FieldAddress(result, layout, o.get(0), position); }
    }

    record ElementAddress(Value.Temp result, MirType element, Value base, Value position) implements Instruction {
        public List<Value> operands() { return List.of(base, position); }
        public Instruction with(Value.Temp result, List<Value> o) { return new ElementAddress(result, element, o.get(0), o.get(1)); }
    }

    record SizeOf(Value.Temp result, TypeLayout layout) implements Instruction {
        public List<Value> operands() { return List.of(); }
        public Instruction with(Value.Temp result, List<Value> o) { return new SizeOf(result, layout); }
    }

    /** Put a value into one of the two parts of an `ANY` or a `PAIR`. */
    record Insert(Value.Temp result, Value whole, Value part, int position) implements Instruction {
        public List<Value> operands() { return List.of(whole, part); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Insert(result, o.get(0), o.get(1), position); }
    }

    record Extract(Value.Temp result, Value whole, int position) implements Instruction {
        public List<Value> operands() { return List.of(whole); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Extract(result, o.get(0), position); }
    }

    /**
     * Call a function by its name. A function that is not part of the module 
     * belongs to the C runtime.
     */
    record Call(Value.Temp result, String callee, MirType returnType, List<Value> arguments, Token at) implements Instruction {
        public List<Value> operands() { return arguments; }
        public Instruction with(Value.Temp result, List<Value> o) { return new Call(result, callee, returnType, List.copyOf(o), at); }
        public boolean isPure() { return false; }
    }

    /**
     * Call the function that a value stands for.
     *
     * @param function the address of its code.
     * @param arguments with the value itself first, which is the environment of the function.
     */
    record CallValue(Value.Temp result, Value function, MirType returnType, List<Value> arguments, Token at) implements Instruction {
        /** What `Terminator.CheckPanic` has as the name of the function, because nobody knows it. */
        public static final String NAME = "antro.value";

        public List<Value> operands() {
            List<Value> all = new ArrayList<>(List.of(function));
            all.addAll(arguments);
            return all;
        }
        public Instruction with(Value.Temp result, List<Value> o) {
            return new CallValue(result, o.get(0), returnType, List.copyOf(o.subList(1, o.size())), at);
        }
        public boolean isPure() { return false; }
    }

    /** Tell the runtime that an object is about to change, so that an actor can go back to its old state. */
    record Barrier(Value base) implements Instruction {
        public List<Value> operands() { return List.of(base); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Barrier(o.get(0)); }
        public boolean isPure() { return false; }
    }

    /** One more reference to a value; nothing for null and for what is part of the program. */
    record Retain(Value value) implements Instruction {
        public List<Value> operands() { return List.of(value); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Retain(o.get(0)); }
        public boolean isPure() { return false; }
    }

    /** One reference less. The value is freed when it was the last one. */
    record Release(Value value) implements Instruction {
        public List<Value> operands() { return List.of(value); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Release(o.get(0)); }
        public boolean isPure() { return false; }
    }

    /**
     * The value of a variable goes to a new owner. `MoveChecker` replaces this:
     * when nothing reads the variable after it, the variable just gives its 
     * reference away; otherwise there are two references from now on.
     *
     * @param value the value, which can already have another type.
     * @param read the value as it was read from the variable.
     * @param isAffine whether there should be only one owner, so that using the
     * variable after this is a mistake.
     */
    record Take(Value value, Value.Temp read, Value.Slot slot, Token at, boolean isAffine) implements Instruction {
        public List<Value> operands() { return List.of(value); }
        public Instruction with(Value.Temp result, List<Value> o) { return new Take(o.get(0), read, slot, at, isAffine); }
        public boolean isPure() { return false; }
    }

    /**
     * Make a value in the part of the stack that the function keeps for such 
     * values, instead of in an arena.
     *
     * @param offset where it goes in that part.
     * @param arguments those of the call that would have made it in an arena.
     * @param room for an array, how many elements it has to have room for.
     */
    record StackPlace(Value.Temp result, int offset, List<Value> arguments, long room) implements Instruction {
        public List<Value> operands() { return arguments; }
        public Instruction with(Value.Temp result, List<Value> o) { return new StackPlace(result, offset, List.copyOf(o), room); }
        public boolean isPure() { return false; }
    }

    /** A place where a fibre that used up its budget lets others run. */
    record YieldPoint() implements Instruction {
        public List<Value> operands() { return List.of(); }
        public Instruction with(Value.Temp result, List<Value> o) { return this; }
        public boolean isPure() { return false; }
    }

    /* =========================
       NOTES FOR THE ANALYSES
       =========================
       @INFO: These make no machine code. They are removed before optimization. */

    /** A statement of the source starts here. */
    record Statement(Token at) implements Instruction {
        public List<Value> operands() { return List.of(); }
        public Instruction with(Value.Temp result, List<Value> o) { return this; }
        public boolean isPure() { return false; }
    }

    /** A variable comes into being here, without a value. */
    record Declare(Value.Slot slot) implements Instruction {
        public List<Value> operands() { return List.of(); }
        public Instruction with(Value.Temp result, List<Value> o) { return this; }
        public boolean isPure() { return false; }
    }

    /** A variable has to have a value here, because a `defer` block will read it. */
    record Capture(Value.Slot slot, Token at) implements Instruction {
        public List<Value> operands() { return List.of(); }
        public Instruction with(Value.Temp result, List<Value> o) { return this; }
        public boolean isPure() { return false; }
    }

    /** A value that the types allow to be null has to be proven not null here. */
    record RequireValue(Value value, Token at, String message, String help) implements Instruction {
        public List<Value> operands() { return List.of(value); }
        public Instruction with(Value.Temp result, List<Value> o) { return new RequireValue(o.get(0), at, message, help); }
        public boolean isPure() { return false; }
    }

    /** Something happened that has to happen (once) on every path, such as setting a field in `init`. */
    record Mark(String event, Token at) implements Instruction {
        public List<Value> operands() { return List.of(); }
        public Instruction with(Value.Temp result, List<Value> o) { return this; }
        public boolean isPure() { return false; }
    }

    /** Whether an instruction only informs the analyses. */
    default boolean isNote() {
        return this instanceof Statement || this instanceof Declare || this instanceof Capture
            || this instanceof RequireValue || this instanceof Mark;
    }

    static List<Value> map(List<Value> values, java.util.function.UnaryOperator<Value> change) {
        List<Value> changed = new ArrayList<>(values.size());
        for (Value value : values) changed.add(change.apply(value));
        return changed;
    }
}
