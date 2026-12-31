package com.codedev.antro.compiler.frontend.typing;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ImplementationSymbol;
import com.codedev.antro.compiler.frontend.ast.support.TraitSymbol;
import com.codedev.antro.compiler.frontend.lexer.Token;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Finds the calls that change what is inside a `const`: a function that changes
 * one of its parameters, or a function of an object that changes the object.
 *
 * @INFO: Which parameters a function changes is only known once every function
 * has been checked, because it can pass them on. So the calls are collected
 * first, and looked at in the end.
 */
final class ChangeTracker {

    private static final int SELF = -1;

    /** A parameter, by its position, or `SELF`. */
    private record Place(CallableTypeSymbol function, int position) {}

    /** @param value the variable that the argument is (a part of). */
    private record Argument(CallableTypeSymbol callee, int position, BasicTypeSymbol value, Token at, String fileName) {}

    private final Map<BasicTypeSymbol, Place> parameters = new IdentityHashMap<>();
    private final Set<Place> changed = new HashSet<>();
    private final List<Argument> arguments = new ArrayList<>();
    private final Set<CallableTypeSymbol> functionValues = new LinkedHashSet<>();

    void addParameter(BasicTypeSymbol symbol, CallableTypeSymbol function, int position) {
        parameters.put(symbol, new Place(function, position));
    }

    /** A function that is used as a value, so that calls through a value can reach it. */
    void addFunctionValue(CallableTypeSymbol function) {
        functionValues.add(function);
    }

    void addSelf(BasicTypeSymbol symbol, CallableTypeSymbol function) {
        parameters.put(symbol, new Place(function, SELF));
    }

    /** Another name for (a part of) a parameter, as in `var first = items[0];`. */
    void addAlias(BasicTypeSymbol symbol, BasicTypeSymbol of) {
        if (parameters.containsKey(of)) parameters.put(symbol, parameters.get(of));
    }

    /** The code changes something inside a variable. */
    void addChange(BasicTypeSymbol symbol) {
        if (parameters.containsKey(symbol)) changed.add(parameters.get(symbol));
    }

    void addArgument(CallableTypeSymbol callee, int position, BasicTypeSymbol value, Token at, String fileName) {
        if (value.hasProtectedContents() || parameters.containsKey(value)) {
            arguments.add(new Argument(callee, position, value, at, fileName));
        }
    }

    void addObject(CallableTypeSymbol callee, BasicTypeSymbol value, Token at, String fileName) {
        addArgument(callee, SELF, value, at, fileName);
    }

    void report(DiagnosticBag diagnostics, List<ImplementationSymbol> implementations) {
        boolean isNew = true;
        while (isNew) {
            isNew = false;
            for (Argument argument : arguments) {
                Place caller = parameters.get(argument.value());
                if (caller != null && !changed.contains(caller) && isChanged(argument, implementations)) {
                    changed.add(caller);
                    isNew = true;
                }
            }
        }

        for (Argument argument : arguments) {
            BasicTypeSymbol value = argument.value();
            if (!value.hasProtectedContents() || !isChanged(argument, implementations)) continue;
            String message = "`" + value.getName() + "` is " + (value.isGlobal() ? "a global `const`" : value.holdsGlobal() ? "the value of a global `const`" : "a `const`") + ", but `"
                + argument.callee().getName() + "` changes what is inside it";
            if (value.isCaptured()) {
                diagnostics.error(argument.fileName(), argument.at(), "`" + value.getName() + "` belongs to the function around this one, so it cannot change in here, but `"
                    + argument.callee().getName() + "` changes what is inside it", "copy it first, with `var copy = " + value.getName() + ";`");
            } else if (value.holdsGlobal()) {
                diagnostics.error(argument.fileName(), argument.at(), message, "copy it first, with `var copy = " + value.getName() + ";`");
            } else {
                diagnostics.warning(argument.fileName(), argument.at(), message,
                    "declare it with `var`; the next release of antroc makes this an error");
            }
        }
    }

    private boolean isChanged(Argument argument, List<ImplementationSymbol> implementations) {
        CallableTypeSymbol callee = argument.callee();
        if (callee.getRole() == CallableTypeSymbol.Role.VALUE) {
            /* @HINT: It can be any function with a type that fits */
            return functionValues.stream().anyMatch(function -> callee.getValueType().canStandFor(function.asValueType())
                && changed.contains(new Place(function, argument.position())));
        }
        if (callee.getRole() != CallableTypeSymbol.Role.TRAIT_METHOD) return changed.contains(new Place(callee, argument.position()));

        /* @HINT: It is not known which implementation the value has, so look at all of them */
        for (ImplementationSymbol implementation : implementations) {
            if (implementation.isActor() || implementation.findMissing((TraitSymbol) callee.getReceiver()) != null) continue;
            for (ImplementationSymbol.Slot slot : implementation.findPublic(callee.getName(), ImplementationSymbol::hasPublicMethod)) {
                if (implementation.getCompiled().get(slot) instanceof CallableTypeSymbol function
                        && changed.contains(new Place(function, argument.position()))) return true;
            }
        }
        return false;
    }
}
