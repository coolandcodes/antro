package com.codedev.antro.compiler.middle.mir;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.codedev.antro.compiler.frontend.typing.SemanticModel;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * One function as a graph of basic blocks. The first block is the entry.
 */
public final class MirFunction {

    private final String name;
    private final List<Value.Temp> parameters = new ArrayList<>();
    private final MirType returnType;
    private final SemanticModel.FunctionBody source;
    private List<BasicBlock> blocks = new ArrayList<>();
    private final List<Value.Slot> slots = new ArrayList<>();
    private final Set<Value> texts = new HashSet<>();
    private final Set<Value> neverNull = new HashSet<>();
    private final List<List<Position>> sequences = new ArrayList<>();
    private int stackArea = 0;
    private boolean isExported = false;
    private boolean isShared = false;
    private int nextId = 0;

    /**
     * @param source where it comes from; null for a function that the compiler
     * added by itself.
     */
    public MirFunction(String name, List<MirType> parameterTypes, MirType returnType, SemanticModel.FunctionBody source) {
        this.name = name;
        this.returnType = returnType;
        this.source = source;
        for (MirType type : parameterTypes) parameters.add(newTemp(type));
    }

    /** Where a statement starts. */
    public record Position(BasicBlock block, com.codedev.antro.compiler.frontend.lexer.Token at) {}

    /** The statements of every block of the source, in order, to find those that can never run. */
    public List<List<Position>> getSequences() {
        return sequences;
    }

    /** Values that the types already prove to be not null. */
    /** Values that are sure to be strings (or null), and variables that hold one. */
    public Set<Value> getTexts() {
        return texts;
    }

    public Set<Value> getNeverNull() {
        return neverNull;
    }

    public String getName() {
        return name;
    }

    public List<Value.Temp> getParameters() {
        return parameters;
    }

    public MirType getReturnType() {
        return returnType;
    }

    public SemanticModel.FunctionBody getSource() {
        return source;
    }

    public List<BasicBlock> getBlocks() {
        return blocks;
    }

    public void setBlocks(List<BasicBlock> blocks) {
        this.blocks = blocks;
    }

    public BasicBlock getEntry() {
        return blocks.get(0);
    }

    public List<Value.Slot> getSlots() {
        return slots;
    }

    /** How many bytes the function needs for arrays and structs on its stack. */
    public int getStackArea() {
        return stackArea;
    }

    public void setStackArea(int size) {
        this.stackArea = size;
    }

    /** Whether every part of the program that uses the function has its own copy; the linker keeps one of them. */
    public boolean isShared() {
        return isShared;
    }

    public void markShared() {
        isShared = true;
    }

    /** Whether the C runtime can call the function, so that it must stay. */
    public boolean isExported() {
        return isExported;
    }

    public MirFunction export() {
        isExported = true;
        return this;
    }

    public Value.Temp newTemp(MirType type) {
        return new Value.Temp(nextId++, type);
    }

    public BasicBlock newBlock(String blockName) {
        BasicBlock block = new BasicBlock(nextId++, blockName);
        blocks.add(block);
        return block;
    }

    public Value.Slot newSlot(MirType type, String slotName, com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol symbol) {
        Value.Slot slot = new Value.Slot(nextId++, type, slotName, symbol);
        slots.add(slot);
        return slot;
    }

    public int countInstructions() {
        int count = 0;
        for (BasicBlock block : blocks) count += block.getInstructions().size() + 1;
        return count;
    }
}
