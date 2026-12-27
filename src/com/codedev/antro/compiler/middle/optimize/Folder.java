package com.codedev.antro.compiler.middle.optimize;

import com.codedev.antro.compiler.middle.mir.Instruction.BinaryOperator;
import com.codedev.antro.compiler.middle.mir.Instruction.CastOperator;
import com.codedev.antro.compiler.middle.mir.Instruction.CompareOperator;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.MirType;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Constant folding: works out single instructions while compiling.
 *
 * @NOTE: The result has to be what the processor would give, down to how 
 * numbers wrap around, because `dev` programs run without this.
 */
final class Folder {

    private Folder() {}

    /** @return the value that the instruction always gives, or null when that is not known. */
    static Value fold(Instruction instruction, java.util.function.Function<Value, Instruction> definitionOf) {
        return switch (instruction) {
            case Instruction.Binary i -> fold(i);
            case Instruction.Compare i -> fold(i);
            case Instruction.Cast i -> fold(i, definitionOf);
            case Instruction.Select i -> i.condition() instanceof Value.Constant known
                ? (known.isZero() ? i.right() : i.left()) : i.left().equals(i.right()) ? i.left() : null;
            case Instruction.Extract i -> {
                /* @HINT: What was put into a pair can be taken out without making the pair */
                Value whole = i.whole();
                while (definitionOf.apply(whole) instanceof Instruction.Insert insert) {
                    if (insert.position() == i.position()) yield insert.part();
                    whole = insert.whole();
                }
                yield null;
            }
            default -> null;
        };
    }

    private static long whole(Value.Constant constant) {
        return constant.content() == null ? 0 : (Long) constant.content();
    }

    private static double real(Value.Constant constant) {
        return constant.content() == null ? 0 : (Double) constant.content();
    }

    /** Cut a number off to the width of its type, and read it as signed. */
    private static long wrap(long number, MirType type) {
        int unused = 64 - type.bits();
        return type == MirType.I1 ? number & 1 : number << unused >> unused;
    }

    private static long unsigned(long number, MirType type) {
        return type.bits() == 64 ? number : number & ((1L << type.bits()) - 1);
    }

    private static Value fold(Instruction.Binary i) {
        MirType type = i.left().type();
        BinaryOperator operator = i.operator();

        if (i.left() instanceof Value.Constant a && i.right() instanceof Value.Constant b) {
            if (type.isFloating()) {
                if (type == MirType.F32) return null; // @HINT: leave the rounding of `.float` to LLVM
                double x = real(a), y = real(b);
                return new Value.Constant(type, switch (operator) {
                    case FADD -> x + y;
                    case FSUB -> x - y;
                    case FMUL -> x * y;
                    case FDIV -> x / y;
                    default -> x % y;
                });
            }
            long x = whole(a), y = whole(b);
            boolean divides = operator == BinaryOperator.SDIV || operator == BinaryOperator.SREM
                || operator == BinaryOperator.UDIV || operator == BinaryOperator.UREM;
            if (divides && wrap(y, type) == 0) return null;
            long result = switch (operator) {
                case ADD -> x + y;
                case SUB -> x - y;
                case MUL -> x * y;
                case SDIV -> wrap(x, type) / wrap(y, type);
                case SREM -> wrap(x, type) % wrap(y, type);
                case UDIV -> Long.divideUnsigned(unsigned(x, type), unsigned(y, type));
                case UREM -> Long.remainderUnsigned(unsigned(x, type), unsigned(y, type));
                case AND -> x & y;
                case OR -> x | y;
                case XOR -> x ^ y;
                case SHL -> x << y;
                case ASHR -> wrap(x, type) >> y;
                case LSHR -> unsigned(x, type) >>> y;
                default -> throw new IllegalStateException("Unexpected operator: " + operator);
            };
            return new Value.Constant(type, wrap(result, type));
        }

        /* @HINT: Not for floating numbers, where `x + 0` can differ from `x` */
        if (type.isFloating() || !(i.right() instanceof Value.Constant b)) return null;
        long y = wrap(whole(b), type);
        return switch (operator) {
            case ADD, SUB, OR, XOR, SHL, ASHR, LSHR -> y == 0 ? i.left() : null;
            case MUL, SDIV, UDIV -> y == 1 && type != MirType.I1 ? i.left() : null;
            case AND -> y == 0 ? new Value.Constant(type, 0L) : null;
            default -> null;
        };
    }

    private static Value fold(Instruction.Compare i) {
        if (i.left() instanceof Value.TypeInfo a && i.right() instanceof Value.TypeInfo b) {
            /* @HINT: The implementation behind a trait is known, so the choice between them is too */
            return new Value.Constant(MirType.I1, a.equals(b) == (i.operator() == CompareOperator.EQ) ? 1L : 0L);
        }
        if (!(i.left() instanceof Value.Constant a) || !(i.right() instanceof Value.Constant b)) return null;
        MirType type = a.type();
        CompareOperator operator = i.operator();
        boolean result;

        if (type.isFloating()) {
            double x = real(a), y = real(b);
            result = switch (operator) {
                case FEQ -> x == y;
                case FLT -> x < y;
                case FLE -> x <= y;
                case FGT -> x > y;
                default -> x >= y;
            };
        } else if (type == MirType.POINTER) {
            result = operator == CompareOperator.EQ;
        } else if (type.isInteger()) {
            long x = wrap(whole(a), type), y = wrap(whole(b), type);
            int order = Long.compareUnsigned(unsigned(x, type), unsigned(y, type));
            result = switch (operator) {
                case EQ -> x == y;
                case NE -> x != y;
                case SLT -> x < y;
                case SLE -> x <= y;
                case SGT -> x > y;
                case SGE -> x >= y;
                case ULT -> order < 0;
                case ULE -> order <= 0;
                case UGT -> order > 0;
                default -> order >= 0;
            };
        } else {
            return null;
        }
        return new Value.Constant(MirType.I1, result ? 1L : 0L);
    }

    private static Value fold(Instruction.Cast i, java.util.function.Function<Value, Instruction> definitionOf) {
        MirType type = i.result().type();
        if (!(i.value() instanceof Value.Constant source)) {
            /* @HINT: A value that was made wider and is cut off again */
            return i.operator() == CastOperator.TRUNC && definitionOf.apply(i.value()) instanceof Instruction.Cast inner
                && (inner.operator() == CastOperator.SEXT || inner.operator() == CastOperator.ZEXT)
                && inner.value().type() == type ? inner.value() : null;
        }
        MirType from = source.type();
        return switch (i.operator()) {
            case TRUNC, SEXT -> new Value.Constant(type, from == MirType.I1 && i.operator() == CastOperator.SEXT
                ? -(whole(source) & 1) : wrap(whole(source), type.bits() < from.bits() ? type : from));
            case ZEXT -> new Value.Constant(type, wrap(unsigned(whole(source), from), type));
            case SITOFP -> type == MirType.F64 ? new Value.Constant(type, (double) wrap(whole(source), from)) : null;
            case UITOFP -> type == MirType.F64 && from.bits() < 64 ? new Value.Constant(type, (double) unsigned(whole(source), from)) : null;
            case BITS_OF_DOUBLE -> new Value.Constant(type, Double.doubleToRawLongBits(real(source)));
            default -> null;
        };
    }
}
