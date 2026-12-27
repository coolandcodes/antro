package com.codedev.antro.compiler.frontend.ast.support;

import java.util.List;

import com.codedev.antro.compiler.frontend.ast.rules.Function;
import com.codedev.antro.compiler.frontend.typing.TypePiece;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * This represents a function: one defined in Antro source, the `begin` 
 * block, or one provided by the C runtime.
 */
public final class CallableTypeSymbol extends Symbol {

    private final List<TypePiece> parameterTypes;
    private final TypePiece returnType;
    private final boolean ejects;
    private final Function definition;
    private final String fileName;
    private final RuntimeBinding binding;

    private Role role = Role.FUNCTION;
    private ComplexTypeSymbol receiver = null;
    private ImplementationSymbol owner = null;

    /** What a call to the function means. Everything but a plain function takes `self` first. */
    public enum Role {
        FUNCTION,
        /** A function of an implementation. */
        METHOD,
        /** A function that a trait asks for; which one runs depends on the value. */
        TRAIT_METHOD,
        INIT,
        ENTRY,
        /** `Name::new(...)` */
        CREATE,
        /** `Name::spawn(...)` */
        SPAWN
    }

    /**
     * How a function of the C runtime is reached and what it does.
     *
     * @param moduleName the module to `require` for it; null for the core.
     * @param fails whether the C function reports an error through an extra parameter.
     */
    public record RuntimeBinding(String moduleName, String symbolName, boolean effectful, boolean panics, boolean fails) {}

    public CallableTypeSymbol(
        String name, List<TypePiece> parameterTypes, TypePiece returnType, boolean ejects,
        Function definition, String fileName, RuntimeBinding binding
    ) {
        super(name, Symbol.Kind.FUNCTION, TypePiece.UNKNOWN);
        this.parameterTypes = List.copyOf(parameterTypes);
        this.returnType = returnType;
        this.ejects = ejects;
        this.definition = definition;
        this.fileName = fileName;
        this.binding = binding;
    }

    /**
     * @param receiver the type of `self`: a trait, or the implementation that
     * this copy of the function was compiled for.
     * @param owner the implementation that the function was written in.
     */
    public CallableTypeSymbol asMember(Role role, ComplexTypeSymbol receiver, ImplementationSymbol owner) {
        this.role = role;
        this.receiver = receiver;
        this.owner = owner;
        return this;
    }

    public Role getRole() {
        return role;
    }

    /** Null for a plain function. */
    public ComplexTypeSymbol getReceiver() {
        return receiver;
    }

    public ImplementationSymbol getOwner() {
        return owner;
    }

    public List<TypePiece> getParameterTypes() {
        return parameterTypes;
    }

    public TypePiece getReturnType() {
        return returnType;
    }

    /** Whether the signature has `->> .Err`. */
    public boolean canEject() {
        return ejects;
    }

    public int getArity() {
        return parameterTypes.size();
    }

    /** The AST node; null for `begin` and for runtime functions. */
    public Function getDefinition() {
        return definition;
    }

    public String getFileName() {
        return fileName;
    }

    /** Null for a function that is written in Antro. */
    public RuntimeBinding getBinding() {
        return binding;
    }
}
