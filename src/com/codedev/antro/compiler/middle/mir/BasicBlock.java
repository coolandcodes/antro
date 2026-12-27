package com.codedev.antro.compiler.middle.mir;

import java.util.ArrayList;
import java.util.List;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * A run of instructions with one way in, at the top, and one way out.
 */
public final class BasicBlock {

    private final int id;
    private final String name;
    private List<Instruction> instructions = new ArrayList<>();
    private Terminator terminator = null;

    public BasicBlock(int id, String name) {
        this.id = id;
        this.name = name;
    }

    public int getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public List<Instruction> getInstructions() {
        return instructions;
    }

    public void setInstructions(List<Instruction> instructions) {
        this.instructions = instructions;
    }

    /** Null while the block is still being built. */
    public Terminator getTerminator() {
        return terminator;
    }

    public void setTerminator(Terminator terminator) {
        this.terminator = terminator;
    }

    @Override
    public String toString() {
        return name + "." + id;
    }
}
