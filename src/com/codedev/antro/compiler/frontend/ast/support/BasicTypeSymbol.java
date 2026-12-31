package com.codedev.antro.compiler.frontend.ast.support;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.typing.TypePiece;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * This represents a variable, a constant or a parameter.
 */
public final class BasicTypeSymbol extends Symbol {

    private final Token token;
    private final boolean mutable;
    private final boolean initialized;
    private final CallableTypeSymbol owner;

    private Object constantValue = null;
    private EnumVariant variant = null;
    private boolean used = false;
    private boolean contentsProtected = false;
    private boolean sharesGlobal = false;
    private boolean captured = false;
    private CallableTypeSymbol function = null;

    /**
     * @param owner the function that the variable belongs to; null for a global.
     */
    public BasicTypeSymbol(Token token, TypePiece type, boolean mutable, boolean initialized, CallableTypeSymbol owner) {
        super(token.getImage(), Symbol.Kind.VARIABLE, type);
        this.token = token;
        this.mutable = mutable;
        this.initialized = initialized;
        this.owner = owner;
    }

    public Token getToken() {
        return token;
    }

    public boolean isMutable() {
        return mutable;
    }

    /** Whether the variable has a value from the moment it is declared. */
    public boolean isInitialized() {
        return initialized;
    }

    public boolean isGlobal() {
        return owner == null;
    }

    public CallableTypeSymbol getOwner() {
        return owner;
    }

    /** Whether the variable is a `const`, whose fields and elements stay as they are too. */
    public boolean hasProtectedContents() {
        return contentsProtected;
    }

    public void protectContents() {
        this.contentsProtected = true;
    }

    /** Whether the variable is a global constant, or a `const` that shares the value of one. */
    public boolean holdsGlobal() {
        return isGlobal() || sharesGlobal || captured;
    }

    public void shareGlobal() {
        this.sharesGlobal = true;
    }

    /** Whether this is what a closure keeps of a variable of the function around it. It can never change. */
    public boolean isCaptured() {
        return captured;
    }

    public void markCaptured() {
        this.captured = true;
        this.contentsProtected = true;
    }

    /** The function that the variable is sure to hold, or null. */
    public CallableTypeSymbol getFunction() {
        return function;
    }

    public void setFunction(CallableTypeSymbol function) {
        this.function = function;
    }

    /** The value of a constant that is known while compiling, or null. */
    public Object getConstantValue() {
        return constantValue;
    }

    public void setConstantValue(Object value) {
        this.constantValue = value;
    }

    /** The enum item that the variable is known to hold, or null. */
    public EnumVariant getVariant() {
        return variant;
    }

    public void setVariant(EnumVariant variant) {
        this.variant = variant;
    }

    /**
     * Settle the type of `var x;`, which is the type of the first value 
     * assigned to it.
     */
    public void settleType(TypePiece type) {
        this.type = type;
    }

    public boolean isUsed() {
        return used;
    }

    public void markUsed() {
        this.used = true;
    }
}
