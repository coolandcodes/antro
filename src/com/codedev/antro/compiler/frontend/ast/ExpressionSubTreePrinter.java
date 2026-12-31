package com.codedev.antro.compiler.frontend.ast;

import java.util.List;
import java.util.StringJoiner;

import com.codedev.antro.compiler.frontend.ast.rules.*;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Prints an expression with explicit grouping, operator first
 * (e.g., `1 + 2 * 3` becomes `(+ 1 (* 2 3))`).
 */
public class ExpressionSubTreePrinter implements Expr.Visitor<String> {

    public String print(Expr expr) {
        return expr == null ? "" : expr.accept(this);
    }

    private String group(String head, Expr... parts) {
        StringJoiner joiner = new StringJoiner(" ", "(", ")");
        joiner.add(head);
        for (Expr part : parts) {
            if (part != null) joiner.add(print(part));
        }
        return joiner.toString();
    }

    private String group(String head, List<Expr> parts) {
        return group(head, parts.toArray(new Expr[0]));
    }

    @Override
    public String visitBinary(Binary expr) {
        return group(expr.getOperator().getImage(), expr.getLeft(), expr.getRight());
    }

    @Override
    public String visitUnary(Unary expr) {
        String image = expr.getOperator().getImage();
        return group(expr.isPostfix() ? "postfix" + image : image, expr.getRight());
    }

    @Override
    public String visitLiteral(Literal expr) {
        return expr.getFormat().equals(".str") ? "\"" + expr.getValue() + "\"" : String.valueOf(expr.getValue());
    }

    @Override
    public String visitFormattedString(FormattedString expr) {
        return group("f", expr.getParts());
    }

    @Override
    public String visitVariable(Variable expr) {
        return expr.getIdentifier().getImage();
    }

    @Override
    public String visitFieldAccess(FieldAccess expr) {
        return print(expr.getTarget()) + ":" + expr.getField().getImage();
    }

    @Override
    public String visitIndex(Index expr) {
        return print(expr.getTarget()) + "[" + print(expr.getPosition()) + "]";
    }

    @Override
    public String visitAssignment(Assignment expr) {
        return group(expr.getOperator().getImage(), expr.getLeft(), expr.getRight());
    }

    @Override
    public String visitTernary(Ternary expr) {
        return group("?", expr.getCondition(), expr.getThenValue(), expr.getElseValue());
    }

    @Override
    public String visitCall(Call expr) {
        String prefix = expr.getCallee() == null ? "" : print(expr.getCallee()) + "::";
        return group("call " + prefix + expr.getIdentifier().getImage() + print(expr.getTypeArguments()), expr.getArguments());
    }

    private String print(java.util.List<TypeRef> types) {
        if (types.isEmpty()) return "";
        StringJoiner joiner = new StringJoiner(", ", "<", ">");
        for (TypeRef type : types) {
            StringBuilder text = new StringBuilder(type.reference() ? "&" : "").append(type.name().getImage()).append(print(type.arguments()));
            for (long maximum : type.dimensions()) text.append(maximum < 0 ? "[]" : "[=" + maximum + "]");
            joiner.add(text);
        }
        return joiner.toString();
    }

    @Override
    public String visitTrial(Trial expr) {
        return group("trial", expr.getPrefix(), expr.getCallExpression(), expr.getEjectVariable());
    }

    @Override
    public String visitArrayLiteral(ArrayLiteral expr) {
        return group("@", expr.getElements());
    }

    @Override
    public String visitStructLiteral(StructLiteral expr) {
        StringJoiner joiner = new StringJoiner(" ", print(expr.getTypeName()) + "[", "]");
        for (FieldInit field : expr.getFields()) {
            joiner.add((field.name() == null ? "" : field.name().getImage() + "=") + print(field.value()));
        }
        return joiner.toString();
    }

    @Override
    public String visitAnonymousFunction(AnonymousFunction expr) {
        return "(def)";
    }

    @Override
    public String visitMatch(Match expr) {
        return group("match", expr.getSubject());
    }
}
