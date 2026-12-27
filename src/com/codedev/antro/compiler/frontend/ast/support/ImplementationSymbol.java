package com.codedev.antro.compiler.frontend.ast.support;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import com.codedev.antro.compiler.frontend.ast.rules.Function;
import com.codedev.antro.compiler.frontend.ast.rules.Implementation;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.modules.CompilationUnit;
import com.codedev.antro.compiler.frontend.typing.TypePiece;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * An `impl`. An abstract one never exists by itself: its functions are
 * compiled again for every implementation that inherits from it, so that a
 * call on `self` always knows the exact type.
 */
public final class ImplementationSymbol extends ComplexTypeSymbol {

    /** A function as it was written. */
    public record Method(Token name, Function function, boolean isPublic) {}

    /** A field, with the place where `init` sets it. */
    public record Field(Token name, TypePiece type, boolean isPublic) {}

    /** Where a member was written. The same name can be private in more than one implementation. */
    public record Slot(ImplementationSymbol owner, String name) {}

    private final Implementation definition;
    private final CompilationUnit unit;

    private final List<TraitSymbol> traits = new ArrayList<>();
    private final List<ImplementationSymbol> parents = new ArrayList<>();
    private final Map<String, Method> methods = new LinkedHashMap<>();
    private final Map<String, Field> fields = new LinkedHashMap<>();
    private Function init = null;
    private Function entry = null;

    // @INFO: Only for an implementation that can be created
    private final Map<Slot, Symbol> compiled = new LinkedHashMap<>();

    public ImplementationSymbol(Implementation definition, CompilationUnit unit) {
        super(definition.getName().getImage(), Symbol.Kind.IMPLEMENTATION, unit.getFileName());
        this.definition = definition;
        this.unit = unit;
    }

    public Implementation getDefinition() {
        return definition;
    }

    public CompilationUnit getUnit() {
        return unit;
    }

    public boolean isAbstract() {
        return definition.isAbstract();
    }

    public List<TraitSymbol> getTraits() {
        return traits;
    }

    public List<ImplementationSymbol> getParents() {
        return parents;
    }

    public Map<String, Method> getMethods() {
        return methods;
    }

    public Map<String, Field> getFields() {
        return fields;
    }

    public Function getInit() {
        return init;
    }

    public void setInit(Function init) {
        this.init = init;
    }

    public Function getEntry() {
        return entry;
    }

    public void setEntry(Function entry) {
        this.entry = entry;
    }

    public Map<Slot, Symbol> getCompiled() {
        return compiled;
    }

    /* =========================
       INHERITANCE
       ========================= */

    /** This implementation and everything that it inherits from, parents first. */
    public List<ImplementationSymbol> getTree() {
        List<ImplementationSymbol> tree = new ArrayList<>();
        for (ImplementationSymbol parent : parents) tree.addAll(parent.getTree());
        tree.add(this);
        return tree;
    }

    public List<TraitSymbol> getAllTraits() {
        List<TraitSymbol> all = new ArrayList<>();
        for (ImplementationSymbol implementation : getTree()) all.addAll(implementation.traits);
        return all;
    }

    public boolean isActor() {
        return getAllTraits().stream().anyMatch(TraitSymbol::isActor);
    }

    /** Whether the `inherits` block passes a name of a parent on to the outside. */
    public boolean exposes(String name) {
        return definition.getInheritedNames().stream()
            .anyMatch(item -> item.getImage().equals("*") || item.getImage().equals(name));
    }

    /**
     * Every place where a public name can come from, as seen from outside.
     *
     * @param has whether an implementation itself has a public member with the name.
     */
    public List<Slot> findPublic(String name, BiPredicate<ImplementationSymbol, String> has) {
        if (has.test(this, name)) return List.of(new Slot(this, name));
        return exposes(name) ? findInParents(name, has) : List.of();
    }

    public List<Slot> findInParents(String name, BiPredicate<ImplementationSymbol, String> has) {
        List<Slot> found = new ArrayList<>();
        for (ImplementationSymbol parent : parents) found.addAll(parent.findPublic(name, has));
        return found;
    }

    /**
     * Every place where a name on `self` can come from.
     *
     * @param view the implementation whose code is being compiled.
     * @param hasAny like `hasPublic`, but for private members too.
     */
    public List<Slot> findInside(
        ImplementationSymbol view, String name,
        BiPredicate<ImplementationSymbol, String> hasAny, BiPredicate<ImplementationSymbol, String> hasPublic
    ) {
        if (hasAny.test(view, name)) return List.of(new Slot(view, name));
        List<Slot> found = view.findInParents(name, hasPublic);

        /* @HINT: An abstract implementation can use what its traits ask for but only a child has */
        if (found.isEmpty() && view.isAbstract()
                && view.getAllTraits().stream().anyMatch(trait -> trait.getMemberNames().contains(name))) {
            for (ImplementationSymbol implementation : getTree()) {
                if (hasPublic.test(implementation, name)) return List.of(new Slot(implementation, name));
            }
        }
        return found;
    }

    public static boolean hasMethod(ImplementationSymbol implementation, String name) {
        return implementation.methods.containsKey(name);
    }

    public static boolean hasPublicMethod(ImplementationSymbol implementation, String name) {
        return hasMethod(implementation, name) && implementation.methods.get(name).isPublic();
    }

    public static boolean hasField(ImplementationSymbol implementation, String name) {
        return implementation.fields.containsKey(name);
    }

    public static boolean hasPublicField(ImplementationSymbol implementation, String name) {
        return hasField(implementation, name) && implementation.fields.get(name).isPublic();
    }

    /**
     * What is missing before a value of this type can be used as the trait.
     *
     * @return null when nothing is missing, and the empty string when the 
     * implementation has nothing to do with the trait.
     */
    public String findMissing(TraitSymbol trait) {
        if (!getAllTraits().contains(trait)) return "";
        for (String name : trait.getMembers().keySet()) {
            if (findPublic(name, ImplementationSymbol::hasPublicField).isEmpty()) return name;
        }
        for (String name : trait.getFunctions().keySet()) {
            if (findPublic(name, ImplementationSymbol::hasPublicMethod).isEmpty()) return name;
        }
        return null;
    }

    /** Every field of a value, parents first, which is also the order in memory. */
    public List<Slot> getLayout() {
        List<Slot> layout = new ArrayList<>();
        for (ImplementationSymbol implementation : getTree()) {
            for (String name : implementation.fields.keySet()) layout.add(new Slot(implementation, name));
        }
        return layout;
    }
}
