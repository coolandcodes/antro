package com.codedev.antro.compiler.frontend.typing;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The rules on numbers that the type checker and the code generator have to 
 * agree on.
 */
public final class TypeRules {

    private TypeRules() {}

    /** Whether a value that is known while compiling can be stored in a type unchanged. */
    public static boolean fits(Object constant, TypePiece target) {
        return switch (constant) {
            case Long number -> target.canHold(number);
            case Double number -> target.isFloating();
            case String text -> (target.is(TypePiece.Kind.CHAR) || target.is(TypePiece.Kind.UINT8))
                && text.length() == 1 && text.charAt(0) < 128;
            default -> false;
        };
    }

    /**
     * The type in which two numbers can be used together, or null. A constant
     * (null when the value is not known) adapts to the type of the other side.
     */
    public static TypePiece commonNumber(TypePiece left, Object leftConstant, TypePiece right, Object rightConstant) {
        if (!left.isNumeric() || !right.isNumeric()) return null;
        if (left.equals(right)) return left;
        if (rightConstant != null && fits(rightConstant, left)) return left;
        if (leftConstant != null && fits(leftConstant, right)) return right;
        if (left.canWidenFrom(right)) return left;
        return right.canWidenFrom(left) ? right : null;
    }
}
