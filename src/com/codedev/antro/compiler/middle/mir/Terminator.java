package com.codedev.antro.compiler.middle.mir;

import java.util.List;
import java.util.function.UnaryOperator;

import com.codedev.antro.compiler.frontend.lexer.Token;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * How a basic block ends, and where the program goes from there.
 */
public sealed interface Terminator {

    List<BasicBlock> successors();

    default List<Value> operands() {
        return List.of();
    }

    Terminator with(List<Value> operands, UnaryOperator<BasicBlock> target);

    record Jump(BasicBlock target) implements Terminator {
        public List<BasicBlock> successors() { return List.of(target); }
        public Terminator with(List<Value> o, UnaryOperator<BasicBlock> t) { return new Jump(t.apply(target)); }
    }

    record Branch(Value condition, BasicBlock then, BasicBlock otherwise) implements Terminator {
        public List<BasicBlock> successors() { return List.of(then, otherwise); }
        public List<Value> operands() { return List.of(condition); }
        public Terminator with(List<Value> o, UnaryOperator<BasicBlock> t) {
            return new Branch(o.get(0), t.apply(then), t.apply(otherwise));
        }
    }

    /** Go to `unwind` when the call just before this started a panic. */
    record CheckPanic(String callee, BasicBlock next, BasicBlock unwind) implements Terminator {
        public List<BasicBlock> successors() { return List.of(next, unwind); }
        public Terminator with(List<Value> o, UnaryOperator<BasicBlock> t) {
            return new CheckPanic(callee, t.apply(next), t.apply(unwind));
        }
    }

    /** Leave the function. The value is null when it returns nothing. */
    record Return(Value value) implements Terminator {
        public List<BasicBlock> successors() { return List.of(); }
        public List<Value> operands() { return value == null ? List.of() : List.of(value); }
        public Terminator with(List<Value> o, UnaryOperator<BasicBlock> t) { return new Return(o.isEmpty() ? null : o.get(0)); }
    }

    /** The program can never get here. */
    record Never() implements Terminator {
        public List<BasicBlock> successors() { return List.of(); }
        public Terminator with(List<Value> o, UnaryOperator<BasicBlock> t) { return this; }
    }

    /** The end of a block that had to give a value. It is a mistake in the source if this can be reached. */
    record MissingValue(Token at, String message, String help) implements Terminator {
        public List<BasicBlock> successors() { return List.of(); }
        public Terminator with(List<Value> o, UnaryOperator<BasicBlock> t) { return this; }
    }
}
