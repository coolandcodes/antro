package com.codedev.antro.compiler.frontend.typing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.frontend.ast.rules.Function;
import com.codedev.antro.compiler.frontend.ast.rules.MainBlock;
import com.codedev.antro.compiler.frontend.ast.rules.MatchArm;
import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.EnumVariant;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Attribution;
import com.codedev.antro.compiler.frontend.modules.CompilationUnit;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Everything that the analysis stages find out about the AST.
 *
 * @INFO: Facts about a node are stored here under its ID; the node itself 
 * never changes. Parts of a node that have no ID of their own (a parameter, a 
 * declared name, a match arm) are looked up by identity.
 */
public final class SemanticModel {

    /** A function with a body: a definition, or the `begin` block. */
    public record FunctionBody(CallableTypeSymbol symbol, Function function, MainBlock mainBlock, CompilationUnit unit) {}

    private final Map<String, TypePiece> types = new HashMap<>();
    private final Map<String, Object> constants = new HashMap<>();
    private final Map<String, BasicTypeSymbol> variables = new HashMap<>();
    private final Map<String, CallableTypeSymbol> calls = new HashMap<>();
    private final Map<String, EnumVariant> variants = new HashMap<>();
    private final Map<String, Integer> memberPositions = new HashMap<>();
    private final Set<String> unusedValues = new HashSet<>();

    private final Map<Object, BasicTypeSymbol> declarations = new IdentityHashMap<>();
    private final Map<MatchArm, EnumVariant> armVariants = new IdentityHashMap<>();
    private final Map<Object, TypePiece> writtenTypes = new IdentityHashMap<>();

    private final List<FunctionBody> functions = new ArrayList<>();

    public void setType(Attribution node, TypePiece type) {
        types.put(node.getNodeId(), type);
    }

    public TypePiece getType(Attribution node) {
        return types.getOrDefault(node.getNodeId(), TypePiece.UNKNOWN);
    }

    /** The value of an expression that is known while compiling: a Long, Double, Boolean or String. */
    public void setConstant(Attribution node, Object value) {
        if (value != null) constants.put(node.getNodeId(), value);
    }

    public Object getConstant(Attribution node) {
        return constants.get(node.getNodeId());
    }

    public void setVariable(Attribution node, BasicTypeSymbol symbol) {
        variables.put(node.getNodeId(), symbol);
    }

    public BasicTypeSymbol getVariable(Attribution node) {
        return variables.get(node.getNodeId());
    }

    /** The function that a call reaches; null for a call on an array. */
    public void setCall(Attribution node, CallableTypeSymbol symbol) {
        calls.put(node.getNodeId(), symbol);
    }

    public CallableTypeSymbol getCall(Attribution node) {
        return calls.get(node.getNodeId());
    }

    /** The enum item that an expression makes a value of. */
    public void setVariant(Attribution node, EnumVariant variant) {
        variants.put(node.getNodeId(), variant);
    }

    public EnumVariant getVariant(Attribution node) {
        return variants.get(node.getNodeId());
    }

    /** Where the field of a struct, or of the payload of an enum item, is stored. */
    public void setMemberPosition(Attribution node, int position) {
        memberPositions.put(node.getNodeId(), position);
    }

    public Integer getMemberPosition(Attribution node) {
        return memberPositions.get(node.getNodeId());
    }

    /** Record that nothing uses the value of a `match` or a call. */
    public void markValueUnused(Attribution node) {
        unusedValues.add(node.getNodeId());
    }

    public boolean isValueUsed(Attribution node) {
        return !unusedValues.contains(node.getNodeId());
    }

    public void setDeclaration(Object part, BasicTypeSymbol symbol) {
        declarations.put(part, symbol);
    }

    public BasicTypeSymbol getDeclaration(Object part) {
        return declarations.get(part);
    }

    public void setArmVariant(MatchArm arm, EnumVariant variant) {
        armVariants.put(arm, variant);
    }

    public EnumVariant getArmVariant(MatchArm arm) {
        return armVariants.get(arm);
    }

    /** The type that a type annotation stands for. */
    public void setWrittenType(Object annotation, TypePiece type) {
        writtenTypes.put(annotation, type);
    }

    public TypePiece getWrittenType(Object annotation) {
        return writtenTypes.getOrDefault(annotation, TypePiece.UNKNOWN);
    }

    public void addFunction(FunctionBody function) {
        functions.add(function);
    }

    public List<FunctionBody> getFunctions() {
        return functions;
    }
}
