package com.codedev.antro.compiler.middle.mir;

import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Something that an instruction can use.
 */
public sealed interface Value {

    MirType type();

    /** The result of one instruction. It is given a value in exactly one place. */
    record Temp(int id, MirType type) implements Value {
        @Override
        public String toString() {
            return "%" + id;
        }
    }

    /** A number or truth value. The content is a Long or a Double; null stands for the zero of any type. */
    record Constant(MirType type, Object content) implements Value {
        public boolean isZero() {
            return content == null || (content instanceof Long number && number == 0);
        }

        @Override
        public String toString() {
            return content == null ? "zero" : content.toString();
        }
    }

    /** A string that is part of the program. */
    record Text(String content) implements Value {
        @Override
        public MirType type() {
            return MirType.POINTER;
        }

        @Override
        public String toString() {
            return "\"" + content.replace("\n", "\\n") + "\"";
        }
    }

    /** A C string that is part of the program, for messages. */
    record PlainText(String content) implements Value {
        @Override
        public MirType type() {
            return MirType.POINTER;
        }

        @Override
        public String toString() {
            return "c\"" + content + "\"";
        }
    }

    /** The name of a type as a string. Its address is what identifies the type when the program runs. */
    record TypeName(ComplexTypeSymbol declaration) implements Value {
        @Override
        public MirType type() {
            return MirType.POINTER;
        }

        @Override
        public String toString() {
            return "name of " + declaration.getName();
        }
    }

    /** What the runtime knows about a type: its name, its size and where its pointers are. */
    record TypeInfo(TypeLayout layout) implements Value {
        @Override
        public MirType type() {
            return MirType.POINTER;
        }

        @Override
        public String toString() {
            return "type " + layout.name();
        }
    }

    /** The place of a global constant. No other one in the program has the same name. */
    record Global(BasicTypeSymbol symbol, MirType content, String name) implements Value {
        @Override
        public MirType type() {
            return MirType.POINTER;
        }

        @Override
        public String toString() {
            return "@" + symbol.getName();
        }
    }

    /** A function as a value, when it needs no environment. It is part of the program, like a string. */
    record FunctionObject(String name) implements Value {
        @Override
        public MirType type() {
            return MirType.POINTER;
        }

        @Override
        public String toString() {
            return "function " + name;
        }
    }

    /** The address of a function. */
    record FunctionAddress(String name) implements Value {
        @Override
        public MirType type() {
            return MirType.POINTER;
        }

        @Override
        public String toString() {
            return "&" + name;
        }
    }

    /**
     * A place on the stack of a function, which starts out as zero. The symbol
     * is null when the place is not a variable of the program.
     */
    final class Slot implements Value {
        private final int id;
        private final MirType content;
        private final String name;
        private final BasicTypeSymbol symbol;

        public Slot(int id, MirType content, String name, BasicTypeSymbol symbol) {
            this.id = id;
            this.content = content;
            this.name = name;
            this.symbol = symbol;
        }

        public int id() {
            return id;
        }

        public MirType content() {
            return content;
        }

        public String name() {
            return name;
        }

        public BasicTypeSymbol symbol() {
            return symbol;
        }

        @Override
        public MirType type() {
            return MirType.POINTER;
        }

        @Override
        public String toString() {
            return "$" + name + "." + id;
        }
    }
}
