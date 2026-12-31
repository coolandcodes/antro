package com.codedev.antro.compiler.frontend.ast.support;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    private CallableTypeSymbol enclosing = null;
    private TypePiece valueType = null;
    private CallableTypeSymbol target = null;
    private boolean effectful = false;
    private String copyName = null;
    private String home = "";

    /** The variables of the function around this one that it uses, and what they are called in here. */
    private final Map<BasicTypeSymbol, BasicTypeSymbol> captures = new LinkedHashMap<>();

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
        SPAWN,
        /** A function that has an environment: one without a name, or a local one that uses variables around it. */
        CLOSURE,
        /** Whatever function a value stands for. */
        VALUE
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

    /** Call whatever function a value of this type stands for. */
    public static CallableTypeSymbol onValue(String name, TypePiece type, CallableTypeSymbol target) {
        TypePiece.Signature signature = type.getSignature();
        CallableTypeSymbol symbol = new CallableTypeSymbol(
            name, signature.parameters(), signature.result(), signature.ejects(), null, null, null);
        symbol.role = Role.VALUE;
        symbol.valueType = type;
        symbol.target = target;
        return symbol;
    }

    /** The type of the value that a call goes through. */
    public TypePiece getValueType() {
        return valueType;
    }

    /** The function that a value is sure to be, or null. */
    public CallableTypeSymbol getTarget() {
        return target;
    }

    /** The function around a local one; null for all others. */
    public CallableTypeSymbol getEnclosing() {
        return enclosing;
    }

    public void setEnclosing(CallableTypeSymbol enclosing) {
        this.enclosing = enclosing;
    }

    public Map<BasicTypeSymbol, BasicTypeSymbol> getCaptures() {
        return captures;
    }

    /** Whether the function is allowed to do I/O: it has the marker, or the place that it is written for says so. */
    public boolean isEffectful() {
        return effectful;
    }

    public void allowEffects() {
        this.effectful = true;
    }

    /** The type of the function as a value. */
    public TypePiece asValueType() {
        return TypePiece.function(parameterTypes, returnType, ejects, effectful);
    }

    /**
     * Note that this is a copy of a generic function.
     *
     * @param copyName its name, with the unique names of its types.
     * @param home where the generic function is, when that is inside another function.
     */
    public void markCopy(String copyName, String home) {
        this.copyName = copyName;
        this.home = home;
    }

    /** Whether this is a copy of a generic function, or is inside one. Every file that uses it gets its own. */
    public boolean isCopy() {
        return copyName != null || (enclosing != null && enclosing.isCopy());
    }

    /** A name that no other function in the program has. It only changes when the source does. */
    public String getUniqueName() {
        String title = copyName == null ? name : copyName;
        if (receiver instanceof ImplementationSymbol self) {
            return self.getUniqueName() + (owner == self ? "" : "." + owner.getUniqueName()) + "." + title;
        }
        boolean isLocal = definition != null && !definition.isGlobal();
        String at = isLocal ? ":" + definition.getName().getLineNumber() + ":" + definition.getName().getColumnNumber() : "";
        return (enclosing != null ? enclosing.getUniqueName() + "/" : fileName + ":" + home) + title + at;
    }

    /** From now on the function needs its environment. */
    public void makeClosure() {
        this.role = Role.CLOSURE;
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
