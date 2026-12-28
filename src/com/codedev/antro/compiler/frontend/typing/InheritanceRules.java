package com.codedev.antro.compiler.frontend.typing;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ImplementationSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ImplementationSymbol.Slot;
import com.codedev.antro.compiler.frontend.ast.support.TraitSymbol;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Checks how an `impl` fits together with its traits and abstract parents.
 *
 * @INFO: The rules:
 *   - traits that are listed together share no names, not even with the same signature
 *   - the `inherits` block names what the parents pass on, and each name has one source
 *   - a child cannot define a public name of a parent again
 *   - an `impl` that is not abstract has everything that its traits ask for, as `publ`
 *   - when a parent has an `init`, the child has one too
 */
final class InheritanceRules {

    private final DiagnosticBag diagnostics;

    InheritanceRules(DiagnosticBag diagnostics) {
        this.diagnostics = diagnostics;
    }

    private void error(ImplementationSymbol about, Token at, String message, String help) {
        diagnostics.error(about.getFileName(), at, message, help);
    }

    void check(ImplementationSymbol child) {
        checkTraits(child);
        checkSupervision(child);
        checkParents(child);
        checkOwnMembers(child);
        checkExposed(child);
        checkComplete(child);
    }

    private static boolean isPublicMember(ImplementationSymbol implementation, String name) {
        return ImplementationSymbol.hasPublicField(implementation, name)
            || ImplementationSymbol.hasPublicMethod(implementation, name);
    }

    private static boolean isMember(ImplementationSymbol implementation, String name) {
        return ImplementationSymbol.hasField(implementation, name) || ImplementationSymbol.hasMethod(implementation, name);
    }

    private Set<String> publicNames(ImplementationSymbol implementation) {
        Set<String> names = new LinkedHashSet<>();
        for (ImplementationSymbol part : implementation.getTree()) {
            names.addAll(part.getFields().keySet());
            names.addAll(part.getMethods().keySet());
        }
        names.removeIf(name -> implementation.findPublic(name, InheritanceRules::isPublicMember).isEmpty());
        return names;
    }

    private void checkTraits(ImplementationSymbol child) {
        for (int index = 0; index < child.getTraits().size(); index++) {
            TraitSymbol trait = child.getTraits().get(index);
            for (TraitSymbol other : child.getTraits().subList(0, index)) {
                if (other == trait) continue; // @HINT: reported when the names were looked up
                for (String name : trait.getMemberNames()) {
                    if (other.getMemberNames().contains(name)) {
                        error(child, child.getDefinition().getName(), "`" + name + "` is in both `" + other.getName() + "` and `"
                            + trait.getName() + "`, so `" + child.getName() + "` cannot implement both", "rename it in one of the traits");
                    }
                }
            }
        }
    }

    /** The traits that tell the runtime how to supervise do nothing for an ordinary object. */
    private void checkSupervision(ImplementationSymbol child) {
        if (child.isAbstract() || child.isActor()) return;
        for (TraitSymbol trait : new LinkedHashSet<>(child.getAllTraits())) {
            if (!trait.isSupervisor() && !trait.isRestartLimit()) continue;
            error(child, child.getDefinition().getName(), "the trait `" + trait.getName() + "` only works for an actor, and `"
                + child.getName() + "` is none", "add the trait `Actor` after `on`");
        }
    }

    private void checkParents(ImplementationSymbol child) {
        Set<ImplementationSymbol> seen = new HashSet<>();
        for (ImplementationSymbol part : child.getTree()) {
            if (!seen.add(part)) {
                error(child, child.getDefinition().getName(), "`" + child.getName() + "` inherits from `" + part.getName()
                    + "` more than once", "list it, or one of the implementations that inherit from it, only once");
                return;
            }
        }
        if (child.getInit() == null) {
            for (ImplementationSymbol parent : child.getParents()) {
                if (parent.getInit() == null) continue;
                error(child, child.getDefinition().getName(), "`" + child.getName() + "` does not set up its parent `" + parent.getName() + "`",
                    "add an `init` whose first statement is `call: super::init(...);`");
                break;
            }
        }
    }

    private void checkOwnMembers(ImplementationSymbol child) {
        for (String name : child.getMethods().keySet()) {
            Token at = child.getMethods().get(name).name();
            if (ImplementationSymbol.hasField(child, name)) {
                error(child, at, "`" + name + "` is both a field and a function of `" + child.getName() + "`", null);
            }
            checkMember(child, name, at, child.getMethods().get(name).isPublic(), "function");
        }
        for (String name : child.getFields().keySet()) {
            checkMember(child, name, child.getFields().get(name).name(), child.getFields().get(name).isPublic(), "field");
        }
    }

    private void checkMember(ImplementationSymbol child, String name, Token at, boolean isPublic, String what) {
        for (TraitSymbol trait : child.getAllTraits()) {
            if (!isPublic && trait.getMemberNames().contains(name)) {
                error(child, at, "`" + name + "` is part of the trait `" + trait.getName() + "`, so it is always `publ`",
                    "write `publ` in place of `priv`");
            }
            boolean isField = what.equals("field");
            if (isField ? trait.getFunctions().containsKey(name) : trait.getMembers().containsKey(name)) {
                error(child, at, "the trait `" + trait.getName() + "` has `" + name + "` as a " + (isField ? "function" : "field"), null);
            }
        }
        for (Slot inherited : child.findInParents(name, InheritanceRules::isPublicMember)) {
            error(child, at, "`" + name + "` is already defined by the parent `" + inherited.owner().getName() + "`",
                "a child cannot define it again; give this one another name");
        }
    }

    /** Check the names in the `inherits` block. */
    private void checkExposed(ImplementationSymbol child) {
        List<Token> names = child.getDefinition().getInheritedNames();
        if (names.isEmpty()) return;
        if (child.getParents().isEmpty()) {
            error(child, names.get(0), "`" + child.getName() + "` has no abstract parent to inherit from",
                "list an `impl abstract` after `on`");
            return;
        }

        if (names.get(0).getType() == TokenType.STAR) {
            Set<String> seen = new HashSet<>();
            for (ImplementationSymbol parent : child.getParents()) {
                for (String name : publicNames(parent)) {
                    if (!seen.add(name)) reportClash(child, names.get(0), name);
                }
            }
            if (!child.isAbstract() && child.getUnit().exportsByName("." + child.getName())) {
                diagnostics.warning(child.getFileName(), names.get(0), "`" + child.getName()
                    + "` is exported and passes on everything that its parents have, now and later", "list the names that others need");
            }
            return;
        }

        Set<String> listed = new HashSet<>();
        for (Token item : names) {
            String name = item.getImage();
            if (!listed.add(name)) {
                error(child, item, "`" + name + "` is listed twice", null);
                continue;
            }
            List<Slot> sources = child.findInParents(name, InheritanceRules::isPublicMember);
            if (sources.size() > 1) reportClash(child, item, name);
            if (!sources.isEmpty()) continue;

            boolean isPrivate = child.getParents().stream().flatMap(parent -> parent.getTree().stream())
                .anyMatch(part -> isMember(part, name));
            String parents = String.join(", ", child.getParents().stream().map(parent -> "`" + parent.getName() + "`").toList());
            error(child, item, isPrivate ? "`" + name + "` is private to a parent of `" + child.getName() + "`"
                : parents + " has no member `" + name + "`", null);
        }
    }

    private void reportClash(ImplementationSymbol child, Token at, String name) {
        List<String> owners = child.getParents().stream()
            .filter(parent -> !parent.findPublic(name, InheritanceRules::isPublicMember).isEmpty())
            .map(parent -> "`" + parent.getName() + "`").toList();
        error(child, at, "`" + name + "` comes from more than one parent: " + String.join(" and ", owners),
            "leave it out of `inherits`, or rename it in one of the parents");
    }

    /** Check that everything the traits ask for is there, with the right types. */
    private void checkComplete(ImplementationSymbol child) {
        List<ImplementationSymbol> tree = child.getTree();
        List<String> missing = new ArrayList<>();

        for (TraitSymbol trait : new LinkedHashSet<>(child.getAllTraits())) {
            for (String name : trait.getMembers().keySet()) {
                if (tree.stream().noneMatch(part -> ImplementationSymbol.hasField(part, name))) missing.add(name);
            }
            for (CallableTypeSymbol wanted : trait.getFunctions().values()) {
                boolean found = false;
                for (ImplementationSymbol part : tree) {
                    if (!(child.getCompiled().get(new Slot(part, wanted.getName())) instanceof CallableTypeSymbol actual)) continue;
                    found = true;
                    if (part != child || (actual.getParameterTypes().equals(wanted.getParameterTypes())
                            && actual.getReturnType().equals(wanted.getReturnType()) && actual.canEject() == wanted.canEject())) continue;
                    error(child, part.getMethods().get(wanted.getName()).name(), "`" + wanted.getName()
                        + "` does not have the signature that the trait `" + trait.getName() + "` asks for", "it is `" + describe(wanted) + "`");
                }
                if (!found) missing.add(wanted.getName());
            }
        }
        if (!child.isAbstract() && !missing.isEmpty()) {
            error(child, child.getDefinition().getName(), "`" + child.getName() + "` is missing `" + String.join("`, `", missing) + "`",
                "its traits ask for every one of these; set a field in `init` with `publ |> name = value;`");
        }
    }

    private String describe(CallableTypeSymbol symbol) {
        String parameters = symbol.getArity() == 0 ? "void"
            : String.join(", ", symbol.getParameterTypes().stream().map(TypePiece::toString).toList());
        return symbol.getName() + "(" + parameters + ") " + symbol.getReturnType() + (symbol.canEject() ? " ->> .Err" : "");
    }
}
