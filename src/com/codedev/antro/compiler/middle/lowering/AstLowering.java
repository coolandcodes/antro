package com.codedev.antro.compiler.middle.lowering;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.frontend.ast.StatementSubTreeResolver;
import com.codedev.antro.compiler.frontend.ast.rules.*;
import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol.Role;
import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.EnumVariant;
import com.codedev.antro.compiler.frontend.ast.support.ImplementationSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ImplementationSymbol.Slot;
import com.codedev.antro.compiler.frontend.ast.support.TraitSymbol;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;
import com.codedev.antro.compiler.frontend.modules.CompilationUnit;
import com.codedev.antro.compiler.frontend.typing.SemanticModel;
import com.codedev.antro.compiler.frontend.typing.TypePiece;
import com.codedev.antro.compiler.frontend.typing.TypePiece.Kind;
import com.codedev.antro.compiler.frontend.typing.TypeRules;
import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.Instruction.BinaryOperator;
import com.codedev.antro.compiler.middle.mir.Instruction.CastOperator;
import com.codedev.antro.compiler.middle.mir.Instruction.CompareOperator;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.MirModule;
import com.codedev.antro.compiler.middle.mir.MirType;
import com.codedev.antro.compiler.middle.mir.Terminator;
import com.codedev.antro.compiler.middle.mir.TypeLayout;
import com.codedev.antro.compiler.middle.mir.Value;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Lowers the AST to the mid-level IR: basic blocks with simple instructions.
 *
 * @INFO: How Antro values look from here on:
 *   - numbers and booleans are plain values
 *   - strings, arrays, structs, enums, objects and errors are pointers to 
 *     memory that the C runtime hands out
 *   - a dynamic value (`.any`) is a pair of a type tag and 64 bits
 *
 * @INFO: How errors travel: a function with `->> .Err` returns its value 
 * together with an error pointer, which is null when all went well. A panic is 
 * a pointer in the runtime that is checked after every call that can start 
 * one; when it is set, the function runs its `defer` blocks and returns.
 *
 * @INFO: How memory is counted. Everything behind a pointer has a count of the
 * references to it, and is freed when the last one goes away:
 *   - a variable owns what it holds, and so do fields and the elements of arrays
 *   - what a function returns belongs to the caller; what it gets as an 
 *     argument still belongs to the caller too
 *   - every other new value belongs to a slot of its own, until the end of the 
 *     statement or until something else takes it over (`take`)
 * A slot that owns nothing is null. That makes every early way out simple: the 
 * exit block releases all slots, and the optimizer drops those that are known 
 * to be null there.
 */
public final class AstLowering {

    private static final int ENUM_HEADER_FIELDS = 4; // @INFO: type, index, value, item name

    private MirModule module = new MirModule();
    private SemanticModel main;
    private SemanticModel model;
    private FunctionState current;

    private final Map<CallableTypeSymbol, String> names = new IdentityHashMap<>();
    private final Set<String> usedNames = new HashSet<>();
    private final Map<Object, TypeLayout> layouts = new IdentityHashMap<>();
    private final Map<BasicTypeSymbol, Value> places = new IdentityHashMap<>();
    private final Set<BasicTypeSymbol> views = Collections.newSetFromMap(new IdentityHashMap<>()); // @INFO: a `const` that shares a global
    private final Deque<Runnable> helpers = new ArrayDeque<>(); // @INFO: functions that the compiler adds
    private final Map<String, String> helperNames = new HashMap<>();

    // @INFO: Only for a program that is compiled in parts
    private final Map<CallableTypeSymbol, SemanticModel.FunctionBody> bodies = new IdentityHashMap<>();
    private final Set<CallableTypeSymbol> requested = Collections.newSetFromMap(new IdentityHashMap<>());
    private List<CompilationUnit> units = List.of();
    private boolean isPart = false;
    private boolean isShared = false; // @INFO: the function that is lowered now is part of every file that uses it

    /** What the lowering keeps track of while it is inside a function. */
    private static final class FunctionState {
        private final SemanticModel.FunctionBody body;
        private final MirFunction function;
        private final boolean isMain;
        private BasicBlock block;
        private Value.Slot resultSlot;
        private Value.Slot errorSlot;
        private Value.Slot panicSlot;
        private Value.Slot regionSlot;
        private BasicBlock exitBlock;
        private BasicBlock unwindBlock;

        // @INFO: Set while a `defer` block is lowered: where a panic inside it goes
        private BasicBlock deferUnwindBlock;
        private Set<BasicTypeSymbol> declaredInDefer = null;

        // @INFO: The slots that own a value: all of them, and those of each block and statement that is open
        private final List<Value.Slot> owners = new ArrayList<>();
        private final List<Scope> scopes = new ArrayList<>();
        private final Map<Value, Value.Slot> pooled = new HashMap<>();   // @INFO: new values and their owners
        private final Map<Value, Value> origins = new HashMap<>();       // @INFO: the same reference as another type
        private final Set<Value.Slot> captured = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Map<Value, VariableRead> reads = new HashMap<>();  // @INFO: values that came straight from a variable
        private final Set<Value> globalParts = new HashSet<>();          // @INFO: values that belong to a global constant
        private final Set<Value> argumentParts = new HashSet<>();        // @INFO: values that belong to an argument
        private boolean isQuiet = false;                                 // @INFO: a variable can be used after this move
        private Set<BasicTypeSymbol> borrowed = Set.of();                // @INFO: parameters that never change
        private Set<BasicTypeSymbol> changing = Set.of();                // @INFO: variables that this statement changes

        private int regions = 0;
        private final List<PendingDefer> defers = new ArrayList<>();
        private final Deque<JumpTarget> breakTargets = new ArrayDeque<>();
        private final Deque<JumpTarget> continueTargets = new ArrayDeque<>();
        private final Deque<ValueTarget> useTargets = new ArrayDeque<>();
        private final Deque<ValueTarget> matchTargets = new ArrayDeque<>();

        private FunctionState(SemanticModel.FunctionBody body, MirFunction function, boolean isMain) {
            this.body = body;
            this.function = function;
            this.isMain = isMain;
        }
    }

    /** A `defer` block, and the flag that tells whether the program came past it. */
    private record PendingDefer(Defer statement, Value.Slot flag) {}

    private record VariableRead(Value.Slot slot, BasicTypeSymbol symbol, Token at) {}

    /** The owners that end with a block, or with a statement. */
    private record Scope(boolean isBlock, List<Value.Slot> owners) {}

    /** @param scopes how many scopes stay open after the jump. */
    private record JumpTarget(BasicBlock block, int regions, int scopes) {}

    /** Where the `retn` of a `match` item or a `use` block puts its value. The slot is null without a value. */
    private record ValueTarget(Value.Slot slot, TypePiece type, BasicBlock end, int regions, int scopes) {}

    /** A value with its type. The value is null when the constant is set. */
    private record Operand(Value value, TypePiece type, Object constant) {}

    /** What a call gives back. The error is null when the call cannot eject one. */
    private record CallResult(Value value, Value error) {}

    /** Somewhere that a value can be read from and written to. */
    private interface Place {
        Value address();

        /** Get the address for a write, after telling the runtime about it. */
        default Value addressForWrite() {
            return address();
        }
    }

    /* ============================
       Program
    ============================ */

    /**
     * @param units every source file, a required file before those that 
     * require it. The `begin` block of the last one becomes `antro.begin`.
     */
    public MirModule lower(List<CompilationUnit> units, SemanticModel semanticModel) {
        main = model = semanticModel;
        CompilationUnit entry = units.get(units.size() - 1);
        List<SemanticModel.FunctionBody> bodies = new ArrayList<>();

        for (SemanticModel.FunctionBody body : main.getFunctions()) {
            if (body.mainBlock() != null && body.unit() != entry) continue;
            bodies.add(body);
            names.put(body.symbol(), body.mainBlock() != null ? "antro.begin"
                : uniqueName("antro.fn." + units.indexOf(body.unit()) + "." + titleOf(body.symbol())));
        }

        for (CompilationUnit unit : units) declareConstants(unit);
        lowerConstants("antro.constants", units);
        for (SemanticModel.FunctionBody body : bodies) lowerFunction(body);
        while (!helpers.isEmpty()) helpers.poll().run();
        return module;
    }

    /* ============================
       Parts
    ============================ */

    /**
     * Get ready to lower every source file by itself, with `lowerPart`.
     *
     * @return false when that is not possible, because two functions have the
     * same name; `lower` still works then.
     */
    public boolean prepareParts(List<CompilationUnit> units, SemanticModel semanticModel) {
        this.units = units;
        main = model = semanticModel;
        isPart = true;
        for (SemanticModel.FunctionBody body : main.getFunctions()) {
            if (body.mainBlock() != null && body.unit() != units.get(units.size() - 1)) continue;
            String name = body.mainBlock() != null ? "antro.begin" : "antro.fn." + body.symbol().getUniqueName();
            if (!usedNames.add(name)) return false;
            names.put(body.symbol(), name);
            bodies.put(body.symbol(), body);
        }
        for (CompilationUnit unit : units) declareConstants(unit);
        return true;
    }

    /**
     * Lower one source file. What has no home in a single file, such as a copy
     * of a generic function, becomes a part of every file that uses it.
     */
    public MirModule lowerPart(CompilationUnit unit) {
        startPart();
        lowerConstants("antro.constants." + unit.getFileName(), List.of(unit));
        for (SemanticModel.FunctionBody body : main.getFunctions()) {
            if (names.containsKey(body.symbol()) && !body.symbol().isCopy() && homeOf(body) == unit) lowerFunction(body);
        }
        while (!helpers.isEmpty()) helpers.poll().run();
        return module;
    }

    /** The part that starts the program: it sets the constants of every file up, a required file first. */
    public MirModule lowerStart() {
        startPart();
        startFunction(helperBody("constants", TypePiece.VOID, false, units.get(0)),
            new MirFunction("antro.constants", List.of(), MirType.VOID, null).export(), false);
        for (CompilationUnit unit : units) {
            String name = "antro.constants." + unit.getFileName();
            call(name, MirType.VOID, List.of(), null);
            checkPanic(name);
        }
        finishFunction();
        return module;
    }

    private void startPart() {
        module = new MirModule();
        module.markPart();
        if (usesActors(main)) module.markActorsUsed();
        helperNames.clear();
        requested.clear();
        usedNames.clear();
        model = main;
    }

    /** @HINT: Every part has to know this from the start, so it counts when a program could start an actor. */
    public static boolean usesActors(SemanticModel model) {
        return model.getImplementations().stream().anyMatch(ImplementationSymbol::isActor);
    }

    private CompilationUnit homeOf(SemanticModel.FunctionBody body) {
        CallableTypeSymbol outside = body.symbol();
        while (outside.getEnclosing() != null) outside = outside.getEnclosing();
        return outside.getReceiver() instanceof ImplementationSymbol self ? self.getUnit() : body.unit();
    }

    /** The name of a function that the code uses. A shared one is lowered for this part too. */
    private String nameOf(CallableTypeSymbol symbol) {
        if (isPart && symbol.isCopy() && requested.add(symbol)) {
            helpers.add(() -> {
                isShared = true;
                lowerFunction(bodies.get(symbol));
                isShared = false;
            });
        }
        return names.get(symbol);
    }

    private String titleOf(CallableTypeSymbol symbol) {
        if (!(symbol.getReceiver() instanceof ImplementationSymbol self)) return symbol.getName();
        return self.getName() + (symbol.getOwner() == self ? "" : "." + symbol.getOwner().getName()) + "." + symbol.getName();
    }

    private String uniqueName(String wanted) {
        String name = wanted;
        for (int count = 2; !usedNames.add(name); count++) name = wanted + "." + count;
        return name;
    }

    private void declareConstants(CompilationUnit unit) {
        for (Stmt definition : unit.getProgram().getDefinitions()) {
            if (!(definition instanceof VariableDeclaration declaration)) continue;
            for (Declarator declarator : declaration.getDeclarators()) {
                BasicTypeSymbol symbol = model.getDeclaration(declarator);
                String name = "antro.const." + unit.getFileName() + ":" + symbol.getName();
                places.put(symbol, new Value.Global(symbol, mirType(symbol.getType()), name));
            }
        }
    }

    /** Give the `const` values of the global scope their value, in order, before `begin` runs. */
    private void lowerConstants(String name, List<CompilationUnit> units) {
        SemanticModel.FunctionBody nowhere = helperBody("constants", TypePiece.VOID, false, units.get(0));
        startFunction(nowhere, new MirFunction(name, List.of(), MirType.VOID, null).export(), false);

        for (CompilationUnit unit : units) {
            for (Stmt definition : unit.getProgram().getDefinitions()) {
                if (!(definition instanceof VariableDeclaration declaration)) continue;
                for (Declarator declarator : declaration.getDeclarators()) {
                    BasicTypeSymbol symbol = model.getDeclaration(declarator);
                    module.getGlobals().add((Value.Global) places.get(symbol));
                    Value value = take(emitAs(declarator.value(), symbol.getType()), symbol.getType());
                    store(value, places.get(symbol));
                }
            }
        }
        finishFunction();
    }

    private SemanticModel.FunctionBody helperBody(String name, TypePiece result, boolean ejects, CompilationUnit unit) {
        return new SemanticModel.FunctionBody(
            new CallableTypeSymbol(name, List.of(), result, ejects, null, null, null), null, null, unit, main
        );
    }

    /* ============================
       Functions
    ============================ */

    private MirType returnTypeOf(TypePiece type, boolean ejects) {
        if (!ejects) return mirType(type);
        return type.is(Kind.VOID) ? MirType.POINTER : MirType.pairOf(mirType(type));
    }

    private List<MirType> parameterTypesOf(CallableTypeSymbol symbol) {
        List<MirType> types = new ArrayList<>();
        if (symbol.getRole() != Role.FUNCTION) types.add(MirType.POINTER);
        for (TypePiece type : symbol.getParameterTypes()) types.add(mirType(type));
        return types;
    }

    private void lowerFunction(SemanticModel.FunctionBody body) {
        CallableTypeSymbol symbol = body.symbol();
        boolean isMain = body.mainBlock() != null;
        MirFunction function = new MirFunction(names.get(symbol), parameterTypesOf(symbol),
            isMain ? MirType.I32 : returnTypeOf(symbol.getReturnType(), symbol.canEject()), body);
        if (isMain) function.export();

        model = body.model();
        startFunction(body, function, isMain);
        if (body.function() != null) {
            int first = 0;
            if (symbol.getRole() == Role.CLOSURE) {
                unpackEnvironment(symbol, function.getParameters().get(0));
                first = 1;
            } else if (symbol.getRole() != Role.FUNCTION) {
                BasicTypeSymbol self = model.getDeclaration(body.function());
                function.getNeverNull().add(function.getParameters().get(0));
                store(function.getParameters().get(0), newSlot(self));
                current.borrowed.add(self);
                first = 1;
            }
            Set<BasicTypeSymbol> changed = changedIn(body.function().getBody());
            List<Parameter> parameters = body.function().getParameters();
            for (int index = 0; index < parameters.size(); index++) {
                BasicTypeSymbol parameter = model.getDeclaration(parameters.get(index));
                Value.Temp value = function.getParameters().get(first + index);
                markNeverNull(value, parameter.getType());
                /* @HINT: The caller keeps the argument alive, so only count it when the function changes the variable */
                if (isManaged(parameter.getType()) && changed.contains(parameter)) {
                    Value.Slot slot = own(newSlot(parameter));
                    if (canChange(parameter.getType())) {
                        store(copy(value, parameter.getType(), "antro_own"), slot);
                    } else {
                        emit(new Instruction.Retain(value));
                        store(value, slot);
                    }
                } else {
                    current.borrowed.add(parameter);
                    store(value, newSlot(parameter));
                }
            }
            lowerStatements(body.function().getBody());
            endBody(body.function().getName());
        } else {
            lowerStatements(body.mainBlock().getBody());
            endBody(body.mainBlock().getToken());
        }
        finishFunction();
        model = main;
    }

    /** What a closure keeps never changes, and lives as long as the closure does, so its variables only borrow it. */
    private void unpackEnvironment(CallableTypeSymbol symbol, Value.Temp environment) {
        current.function.getNeverNull().add(environment);
        int index = 2;
        for (Map.Entry<BasicTypeSymbol, BasicTypeSymbol> capture : symbol.getCaptures().entrySet()) {
            BasicTypeSymbol variable = capture.getValue();
            Value value = load(fieldAddress(closureLayout(symbol), environment, index++), mirType(variable.getType()));
            current.borrowed.add(variable);
            store(markNeverNull(value, variable.getType()), newSlot(variable));
        }
    }

    /** The code after the last statement: fine without a return type, and a mistake with one. */
    private void endBody(Token at) {
        if (isTerminated()) return;
        TypePiece result = current.body.symbol().getReturnType();
        if (result.is(Kind.VOID)) {
            emit(new Instruction.Mark("end", at));
        } else {
            terminate(new Terminator.MissingValue(at, "`" + current.body.symbol().getName()
                + "` can end without returning a value of type `" + result + "`", "add a `retn` at the end, or in every branch"));
        }
    }

    private void startFunction(SemanticModel.FunctionBody body, MirFunction function, boolean isMain) {
        module.add(function);
        if (isShared) function.markShared();
        current = new FunctionState(body, function, isMain);
        current.borrowed = Collections.newSetFromMap(new IdentityHashMap<>());
        current.scopes.add(new Scope(true, new ArrayList<>()));
        current.block = newBlock("entry");
        current.exitBlock = newBlock("exit");

        TypePiece result = body.symbol().getReturnType();
        if (!result.is(Kind.VOID)) noteText(current.resultSlot = newSlot(mirType(result), "result"), result);
        current.errorSlot = newSlot(MirType.POINTER, "error");
        current.panicSlot = newSlot(MirType.POINTER, "panic");
    }

    /**
     * Every way out of a function leads to one exit block. It runs the `defer`
     * blocks, last one first, and then returns or passes the panic on.
     */
    private void finishFunction() {
        jumpTo(current.exitBlock);
        enter(current.exitBlock);
        if (current.regionSlot != null) {
            /* @HINT: Leaving a function early also leaves the regions that it is in */
            callRuntime("antro_region_reset", MirType.VOID, load(current.regionSlot));
        }
        for (int index = current.defers.size() - 1; index >= 0; index--) lowerPendingDefer(current.defers.get(index));

        /* @HINT: Whatever is still owned here is no longer needed, whichever way the program came */
        for (int index = current.owners.size() - 1; index >= 0; index--) emit(new Instruction.Release(load(current.owners.get(index))));

        Value panic = load(current.panicSlot);
        Value error = load(current.errorSlot);
        TypePiece result = current.body.symbol().getReturnType();

        if (current.isMain) {
            Value code = callRuntime("antro_report", MirType.I32, panic, error);
            emit(new Instruction.Release(panic));
            emit(new Instruction.Release(error));
            if (current.resultSlot != null) {
                code = select(compare(CompareOperator.EQ, code, int32(0)), load(current.resultSlot), code);
            }
            terminate(new Terminator.Return(code));
        } else {
            BasicBlock passOn = newBlock("panic.pass");
            BasicBlock leave = newBlock("leave");
            branch(isNull(panic), leave, passOn);
            enter(passOn);
            if (isManaged(result)) {
                emit(new Instruction.Release(load(current.resultSlot)));
                store(zero(mirType(result)), current.resultSlot);
            }
            emit(new Instruction.Release(error));
            store(zero(MirType.POINTER), current.errorSlot);
            callRuntime("antro_panic_again", MirType.VOID, panic);
            jumpTo(leave);
            enter(leave);
            error = load(current.errorSlot);

            boolean ejects = current.body.symbol().canEject();
            if (result.is(Kind.VOID)) {
                terminate(new Terminator.Return(ejects ? error : null));
            } else {
                Value value = load(current.resultSlot);
                if (ejects) {
                    MirType pair = MirType.pairOf(value.type());
                    value = insert(insert(zero(pair), value, 0), error, 1);
                }
                terminate(new Terminator.Return(value));
            }
        }

        if (current.unwindBlock != null) {
            enter(current.unwindBlock);
            store(callRuntime("antro_take_panic", MirType.POINTER), current.panicSlot);
            jumpTo(current.exitBlock);
        }
        current = null;
    }

    private void lowerPendingDefer(PendingDefer pending) {
        BasicBlock run = newBlock("defer");
        BasicBlock next = newBlock("defer.next");
        BasicBlock unwind = newBlock("defer.panic");
        branch(load(pending.flag()), run, next);

        enter(run);
        current.deferUnwindBlock = unwind;
        current.declaredInDefer = Collections.newSetFromMap(new IdentityHashMap<>());
        lowerStatements(pending.statement().getBody());
        current.declaredInDefer = null;
        current.deferUnwindBlock = null;
        jumpTo(next);

        /* @HINT: A panic inside a `defer` block takes the place of the one before it */
        enter(unwind);
        assign(callRuntime("antro_take_panic", MirType.POINTER), current.panicSlot, null);
        jumpTo(next);
        enter(next);
    }

    private BasicBlock unwindTarget() {
        if (current.deferUnwindBlock != null) return current.deferUnwindBlock;
        if (current.unwindBlock == null) current.unwindBlock = newBlock("unwind");
        return current.unwindBlock;
    }

    private void checkPanic(String callee) {
        BasicBlock next = newBlock("next");
        terminate(new Terminator.CheckPanic(callee, next, unwindTarget()));
        enter(next);
    }

    /** Start a panic when the condition is true. */
    private void panicWhen(Value condition, String message, Token at) {
        BasicBlock panic = newBlock("panic");
        BasicBlock next = newBlock("next");
        branch(condition, panic, next);
        enter(panic);
        callRuntime("antro_panic_text", MirType.VOID, new Value.PlainText(message + " (" + position(at) + ")"));
        jumpTo(unwindTarget());
        enter(next);
    }

    private String position(Token token) {
        return current.body.unit().getFileName() + ":" + token.getLineNumber();
    }

    /* ============================
       Statements
    ============================ */

    private void lowerStatements(Block block) {
        List<MirFunction.Position> sequence = new ArrayList<>();
        current.function.getSequences().add(sequence);
        current.scopes.add(new Scope(true, new ArrayList<>()));

        for (Stmt statement : block.getStatements()) {
            /* @HINT: Lower code that nothing leads to as well, so that the flow analysis can point it out */
            if (isTerminated()) enter(newBlock("unreachable"));
            boolean runs = !(statement instanceof Function || statement instanceof Struct
                || statement instanceof Enumeration || statement instanceof Trait);
            if (runs) sequence.add(new MirFunction.Position(current.block, statement.getAnchor()));
            Set<BasicTypeSymbol> outer = current.changing;
            current.changing = changedBy(statement);
            current.scopes.add(new Scope(false, new ArrayList<>()));
            lowerStatement(statement);
            closeScope();
            current.changing = outer;
        }
        closeScope();
    }

    private void lowerStatement(Stmt statement) {
        switch (statement) {
            case Block block -> lowerStatements(block);
            case VariableDeclaration declaration -> {
                for (Declarator declarator : declaration.getDeclarators()) {
                    BasicTypeSymbol symbol = model.getDeclaration(declarator);
                    if (symbol.getType() == null) {
                        continue; // @HINT: declared but never given a value, so it is never read
                    }
                    Value.Slot slot = newSlot(symbol);
                    if (current.declaredInDefer != null) current.declaredInDefer.add(symbol);
                    if (isManaged(symbol.getType())) {
                        ownInBlock(slot);
                        Value value = declarator.value() == null ? zero(slot.content())
                            : takeInitial(emitAs(declarator.value(), symbol.getType()), symbol);
                        /* @HINT: In a loop, the variable can still have the value of the turn before */
                        assign(value, slot, null);
                    } else if (declarator.value() != null) {
                        store(emitAs(declarator.value(), symbol.getType()), slot);
                    }
                    if (declarator.value() == null) emit(new Instruction.Declare(slot));
                }
            }
            case Destructuring pattern -> lowerDestructuring(pattern);
            case ExpressionSet set -> set.getExpressions().forEach(this::emitUnused);
            case FieldDefinition field -> {
                Slot slot = model.getSlot(field);
                TypePiece type = slot.owner().getFields().get(slot.name()).type();
                Value value = emitAs(field.getValue(), type);
                BasicTypeSymbol self = model.getDeclaration(current.body.function());
                Value object = load(places.get(self));
                emit(new Instruction.Mark("set " + slot.name(), field.getName()));
                emit(new Instruction.Barrier(object));
                Value address = fieldAddress((ImplementationSymbol) self.getType().getDeclaration(), object, slot);
                if (isManaged(type)) assign(take(value, type), address, null); else store(value, address);
            }
            case If branch -> lowerIf(branch);
            case While loop -> {
                BasicBlock test = newBlock("while.test");
                BasicBlock body = newBlock("while.body");
                BasicBlock end = newBlock("while.end");
                jumpTo(test);
                enter(test);
                conditionInScope(loop.getCondition(), body, end);
                lowerLoopBody(loop.getBody(), body, test, end);
                enter(end);
            }
            case Dowhile loop -> {
                BasicBlock body = newBlock("do.body");
                BasicBlock test = newBlock("do.test");
                BasicBlock end = newBlock("do.end");
                jumpTo(body);
                lowerLoopBody(loop.getBody(), body, test, end);
                enter(test);
                conditionInScope(loop.getCondition(), body, end);
                enter(end);
            }
            case For loop -> {
                if (loop.getInitializer() != null) lowerStatement(loop.getInitializer());
                BasicBlock test = newBlock("for.test");
                BasicBlock body = newBlock("for.body");
                BasicBlock step = newBlock("for.step");
                BasicBlock end = newBlock("for.end");
                jumpTo(test);
                enter(test);
                if (loop.getCondition() == null) jumpTo(body); else conditionInScope(loop.getCondition(), body, end);
                lowerLoopBody(loop.getBody(), body, step, end);
                enter(step);
                if (loop.getIncrement() != null) {
                    current.scopes.add(new Scope(false, new ArrayList<>()));
                    emitUnused(loop.getIncrement());
                    closeScope();
                }
                jumpTo(test);
                enter(end);
            }
            case ForIn loop -> lowerForIn(loop);
            case Switch branches -> lowerSwitch(branches);
            case Return result -> lowerReturn(result);
            case Break stop -> leaveTo(current.breakTargets.peek());
            case Continue next -> leaveTo(current.continueTargets.peek());
            case PanicOn panic -> {
                callRuntime("antro_panic", MirType.VOID, take(emit(panic.getErrorVariable()), TypePiece.ERROR));
                jumpTo(unwindTarget());
            }
            case EjectOn eject -> {
                Value error = emit(eject.getErrorVariable());
                emit(new Instruction.Barrier(error));
                callRuntime("antro_eject", MirType.VOID, error, zero(MirType.POINTER), zero(MirType.POINTER));
                assign(take(error, TypePiece.ERROR), current.errorSlot, null);
                jumpTo(current.exitBlock);
            }
            case Defer defer -> {
                noteCaptured(defer);
                Value.Slot flag = newSlot(MirType.I1, "deferred");
                store(bool(true), flag);
                current.defers.add(new PendingDefer(defer, flag));
            }
            case Invariants guard -> lowerStatements(guard.getBody());
            case Pause pause -> lowerPause(pause);
            case Synchronize sync -> lowerSynchronize(sync);
            case Function function -> {
                /* @HINT: The code is lowered on its own, like that of every function; only an environment is made here */
                CallableTypeSymbol symbol = model.getLocalFunction(function);
                if (symbol == null || symbol.getCaptures().isEmpty()) return;
                Value.Slot slot = newSlot(model.getDeclaration(function));
                if (current.declaredInDefer != null) current.declaredInDefer.add(model.getDeclaration(function));
                ownInBlock(slot);
                TypePiece type = model.getDeclaration(function).getType();
                assign(take(makeClosure(symbol), type), slot, null);
            }
            case Struct struct -> { }
            case Enumeration enumeration -> { }
            case Trait trait -> { }
            default -> throw new UnsupportedOperationException(
                "code generation for " + statement.getClass().getSimpleName() + " is not supported yet"
            );
        }
    }

    private boolean takesAffine(Stmt part) {
        if (part instanceof Destructuring inner) return inner.getParts().stream().anyMatch(this::takesAffine);
        TypePiece type = model.getDeclaration(((VariableDeclaration) part).getDeclarators().get(0)).getType();
        return isAffine(type);
    }

    private void lowerDestructuring(Destructuring pattern) {
        /* @HINT: Numbers and strings are only read, so a pattern that takes nothing else leaves the variable as it is */
        boolean outer = current.isQuiet;
        current.isQuiet = pattern.getParts().stream().noneMatch(this::takesAffine);
        lowerStatement(pattern.getSource());
        current.isQuiet = outer;
        BasicTypeSymbol source = model.getDeclaration(pattern.getSource().getDeclarators().get(0));

        if (pattern.isArray() && source.getType().is(Kind.ARRAY)) {
            int count = pattern.getNames().size();
            Value length = callRuntime("antro_arr_length", MirType.I32, load(places.get(source)));
            boolean isExact = pattern.getRest() == null;
            panicWhen(compare(isExact ? CompareOperator.NE : CompareOperator.SLT, length, int32(count)),
                "the array does not have " + (isExact ? "exactly " : "at least ") + count + " value(s), which is what the pattern takes", pattern.getAnchor());
        }
        for (Stmt part : pattern.getParts()) lowerStatement(part);
    }

    /** Only what has a value when the program comes past a `defer` is sure to have one when it runs. */
    private void noteCaptured(Defer defer) {
        Set<BasicTypeSymbol> inside = Collections.newSetFromMap(new IdentityHashMap<>());
        new StatementSubTreeResolver() {
            @Override
            public Void visitVariableDeclaration(VariableDeclaration stmt) {
                for (Declarator declarator : stmt.getDeclarators()) inside.add(model.getDeclaration(declarator));
                return super.visitVariableDeclaration(stmt);
            }

            @Override
            public Void visitVariable(Variable expr) {
                note(model.getVariable(expr), expr.getAnchor());
                return null;
            }

            @Override
            public Void visitCall(Call expr) {
                if (model.getCalledValue(expr) instanceof Variable function) visitVariable(function);
                return super.visitCall(expr);
            }

            private void note(BasicTypeSymbol symbol, Token at) {
                if (symbol != null && !inside.contains(symbol) && places.get(symbol) instanceof Value.Slot slot) {
                    emit(new Instruction.Capture(slot, at));
                    current.captured.add(slot); // @HINT: it has to live until the end of the function
                }
            }

            @Override
            public Void visitFunction(Function stmt) {
                CallableTypeSymbol symbol = model.getLocalFunction(stmt);
                if (symbol != null) symbol.getCaptures().forEach((outer, copy) -> note(outer, copy.getToken()));
                return null;
            }
        }.visitBlock(defer.getBody());
    }

    private void lowerSynchronize(Synchronize sync) {
        switch (sync.getToken().getType()) {
            case SYNC -> {
                emit(sync.getTarget());
                if (current.regionSlot == null) {
                    current.regionSlot = newSlot(MirType.I32, "regions");
                    /* @HINT: Read at the start of the function, before any region of its own */
                    Value.Temp depth = current.function.newTemp(MirType.I32);
                    BasicBlock entry = current.function.getEntry();
                    entry.getInstructions().add(0, new Instruction.Store(depth, current.regionSlot, null));
                    entry.getInstructions().add(0, new Instruction.Call(depth, "antro_region_depth", MirType.I32, List.of(), null));
                }
                callRuntime("antro_region_enter", MirType.VOID);
                current.regions++;
            }
            case RELEASE -> {
                emit(sync.getTarget());
                callRuntime("antro_region_leave", MirType.VOID);
                current.regions--;
            }
            default -> callRuntime("antro_yield_now", MirType.VOID);
        }
    }

    /** Jump out of a block, and out of the regions that were entered inside it. */
    private void leaveTo(JumpTarget target) {
        leaveScopes(target.scopes());
        leaveRegions(target.regions());
        jumpTo(target.block());
    }

    private void leaveRegions(int outer) {
        for (int depth = current.regions; depth > outer; depth--) callRuntime("antro_region_leave", MirType.VOID);
    }

    private void lowerIf(If branch) {
        BasicBlock end = newBlock("if.end");
        lowerBranch(branch, end);
        for (If elseIf : branch.getElseIfBranches()) lowerBranch(elseIf, end);
        if (branch.getElseBranch() != null) lowerStatements(branch.getElseBranch());
        jumpTo(end);
        enter(end);
    }

    /** Lower one condition and its block, and continue where the condition is false. */
    private void lowerBranch(If branch, BasicBlock end) {
        BasicBlock then = newBlock("if.then");
        BasicBlock otherwise = newBlock("if.else");
        conditionInScope(branch.getCondition(), then, otherwise);
        enter(then);
        lowerStatements(branch.getIfBranch());
        jumpTo(end);
        enter(otherwise);
    }

    /**
     * Branch on a condition. `&&`, `||` and `!` become branches of their own, 
     * so that the analyses see what each side proves.
     */
    private void condition(Expr expression, BasicBlock then, BasicBlock otherwise) {
        Object constant = model.getConstant(expression);
        if (constant instanceof Boolean known) {
            jumpTo(known ? then : otherwise);
            return;
        }
        if (expression instanceof Unary unary && unary.getOperator().getType() == TokenType.LOGICAL_NOT) {
            condition(unary.getRight(), otherwise, then);
            return;
        }
        if (expression instanceof Binary binary && (binary.getOperator().getType() == TokenType.LOGICAL_AND
                || binary.getOperator().getType() == TokenType.LOGICAL_OR)) {
            boolean isAnd = binary.getOperator().getType() == TokenType.LOGICAL_AND;
            BasicBlock more = newBlock("logical.more");
            condition(binary.getLeft(), isAnd ? more : then, isAnd ? otherwise : more);
            enter(more);
            condition(binary.getRight(), then, otherwise);
            return;
        }
        branch(emitAs(expression, TypePiece.BOOLEAN), then, otherwise);
    }

    /** The same for a condition of its own, whose values are not needed any more after the branch. */
    private void conditionInScope(Expr expression, BasicBlock then, BasicBlock otherwise) {
        BasicBlock yes = newBlock("condition.yes");
        BasicBlock no = newBlock("condition.no");
        Set<BasicTypeSymbol> outer = current.changing;
        current.changing = changedIn(expression);
        current.scopes.add(new Scope(false, new ArrayList<>()));
        condition(expression, yes, no);
        Scope scope = current.scopes.remove(current.scopes.size() - 1);
        current.changing = outer;

        enter(yes);
        releaseScope(scope);
        jumpTo(then);
        enter(no);
        releaseScope(scope);
        jumpTo(otherwise);
    }

    private void lowerLoopBody(Block body, BasicBlock start, BasicBlock next, BasicBlock end) {
        current.breakTargets.push(new JumpTarget(end, current.regions, current.scopes.size()));
        current.continueTargets.push(new JumpTarget(next, current.regions, current.scopes.size()));
        enter(start);
        lowerStatements(body);
        jumpTo(next);
        current.breakTargets.pop();
        current.continueTargets.pop();
    }

    private void lowerForIn(ForIn loop) {
        BasicTypeSymbol symbol = model.getDeclaration(loop);
        TypePiece itemType = symbol.getType();
        TypePiece iterable = model.getType(loop.getIterable());
        boolean isArray = iterable.is(Kind.ARRAY);

        MirType counterType = isArray ? MirType.I64 : mirType(itemType);
        Value.Slot counter = newSlot(counterType, "counter");
        Value.Slot item = isManaged(itemType) ? own(newSlot(symbol)) : newSlot(symbol);
        Value array = null;
        Value limit = null;

        if (isArray) {
            array = emit(loop.getIterable());
            checkNull(array, iterable, loop.getIdentifier());
            store(zero(counterType), counter);
        } else if (loop.getRangeEnd() != null) {
            store(emitAs(loop.getIterable(), itemType), counter);
            limit = emitAs(loop.getRangeEnd(), itemType);
        } else {
            store(zero(counterType), counter);
            limit = emitAs(loop.getIterable(), itemType);
        }

        BasicBlock test = newBlock("each.test");
        BasicBlock body = newBlock("each.body");
        BasicBlock step = newBlock("each.step");
        BasicBlock end = newBlock("each.end");
        jumpTo(test);

        /* @HINT: The length is read on every turn, because the body can change the array */
        enter(test);
        Value position = load(counter);
        if (isArray) limit = load(array, MirType.I64);
        branch(compare(isArray || itemType.isSigned() ? CompareOperator.SLT : CompareOperator.ULT, position, limit), body, end);

        enter(body);
        BasicBlock start = newBlock("each.start");
        if (isArray) {
            Value address = callRuntime("antro_arr_at", MirType.POINTER, array, position, new Value.PlainText(position(loop.getToken())));
            Value element = noteText(load(address, mirType(itemType)), itemType);
            if (isManaged(itemType)) {
                emit(new Instruction.Retain(element));
                assign(element, item, null);
            } else {
                store(element, item);
            }
        } else {
            store(position, item);
        }
        jumpTo(start);
        lowerLoopBody(loop.getBody(), start, step, end);

        enter(step);
        store(binary(BinaryOperator.ADD, load(counter), new Value.Constant(counterType, 1L)), counter);
        jumpTo(test);
        enter(end);
    }

    private void lowerSwitch(Switch branches) {
        Operand subject = operand(branches.getExpression());
        BasicBlock end = newBlock("switch.end");
        current.breakTargets.push(new JumpTarget(end, current.regions, current.scopes.size()));

        for (SwitchCase branch : branches.getCaseBranches()) {
            BasicBlock body = newBlock("case.body");
            for (Expr label : branch.labels()) {
                BasicBlock next = newBlock("case.next");
                branch(emitEqual(subject, operand(label), false, label.getAnchor()), body, next);
                enter(next);
            }
            BasicBlock next = current.block;
            enter(body);
            lowerStatements(branch.body());
            jumpTo(end);
            enter(next);
        }

        if (branches.getDefaultBranch() != null) lowerStatements(branches.getDefaultBranch());
        jumpTo(end);
        current.breakTargets.pop();
        enter(end);
    }

    private void lowerReturn(Return statement) {
        switch (statement.getOwner()) {
            case FUNCTION -> {
                if (statement.getValue() != null) {
                    returnValue(statement.getValue(), current.body.symbol().getReturnType());
                }
                emit(new Instruction.Mark("end", statement.getToken()));
                jumpTo(current.exitBlock);
            }
            case USE_BLOCK -> leaveWith(statement.getValue(), current.useTargets.peek());
            case MATCH_ARM -> leaveWith(statement.getValue(), current.matchTargets.peek());
        }
    }

    private void returnValue(Expr expression, TypePiece type) {
        Value value = emitAs(expression, type);
        /* @HINT: A variable that is returned ends here, so it can hand its value over */
        if (isManaged(type)) assign(take(value, type), current.resultSlot, null); else store(value, current.resultSlot);
    }

    private void leaveWith(Expr value, ValueTarget target) {
        if (value != null) {
            if (target.slot() != null) give(emitAs(value, target.type()), target.type(), target.slot()); else emit(value);
        }
        leaveScopes(target.scopes());
        leaveRegions(target.regions());
        jumpTo(target.end());
    }

    /**
     * Hold back the panic that is passing through the function. In `begin` this
     * is a recovery; anywhere else the panic goes on when the block ends, with 
     * the changes that the block made to it.
     */
    private void lowerPause(Pause pause) {
        BasicBlock caught = newBlock("pause");
        BasicBlock end = newBlock("pause.end");
        Value panic = load(current.panicSlot);
        branch(isNull(panic), end, caught);

        enter(caught);
        BasicTypeSymbol symbol = model.getDeclaration(pause);
        Value.Slot slot = own(newSlot(symbol));
        if (current.declaredInDefer != null) current.declaredInDefer.add(symbol);
        store(panic, slot);
        store(zero(MirType.POINTER), current.panicSlot);
        lowerStatements(pause.getBody());
        if (!isTerminated() && !current.isMain) {
            assign(load(slot), current.panicSlot, null);
            store(zero(MirType.POINTER), slot);
        }
        jumpTo(end);
        enter(end);
    }

    /* ============================
       Ownership
    ============================ */

    /** Whether values of a type are counted. */
    private boolean isManaged(TypePiece type) {
        if (type == null) return false;
        if (type.isDynamic()) return !type.is(Kind.ANY_NUMBER);
        return switch (type.getKind()) {
            case STRING, ARRAY, STRUCT, ENUM, ERROR, ERROR_CONTEXT, FUNCTION -> true;
            default -> false;
        };
    }

    /** Let a slot own its value until the current statement or block ends. */
    private Value.Slot own(Value.Slot slot) {
        current.owners.add(slot);
        current.scopes.get(current.scopes.size() - 1).owners().add(slot);
        return slot;
    }

    private void ownInBlock(Value.Slot slot) {
        current.owners.add(slot);
        for (int index = current.scopes.size() - 1; index >= 0; index--) {
            if (!current.scopes.get(index).isBlock()) continue;
            current.scopes.get(index).owners().add(slot);
            return;
        }
    }

    /** Give a new value an owner. It lives until the end of the statement, unless something takes it over. */
    private Value pool(Value value, TypePiece type) {
        if (value == null || !isManaged(type) || !(value instanceof Value.Temp) || current.pooled.containsKey(value)) return value;
        Value.Slot slot = own(newSlot(value.type(), "temp"));
        noteText(value, type);
        noteText(slot, type);
        store(value, slot);
        current.pooled.put(value, slot);
        return value;
    }

    /** Read a value from a place that others can change, and keep it alive until the end of the statement. */
    private Value share(Value value, TypePiece type) {
        if (!isManaged(type) || !(value instanceof Value.Temp)) return value;
        emit(new Instruction.Retain(value));
        return pool(value, type);
    }

    /** Get a reference that is there to be stored: that of a new value or of a variable, or else another one. */
    private Value take(Value value, TypePiece type) {
        if (value == null || !isManaged(type) || !(value instanceof Value.Temp)) return value;
        for (Value next = value; next != null; next = current.origins.get(next)) {
            if (current.globalParts.contains(next)) return copy(value, type, "antro_clone");
            /* @HINT: An argument can be a global constant too, which only shows when the program runs */
            if (current.argumentParts.contains(next)) return copy(value, type, "antro_own");
        }
        return takeAsIs(value);
    }

    private Value takeAsIs(Value value) {
        for (Value next = value; next != null; next = current.origins.get(next)) {
            Value.Slot owner = current.pooled.remove(next);
            if (owner != null) {
                store(zero(owner.content()), owner);
                return value;
            }
            VariableRead read = current.reads.remove(next);
            if (read != null) {
                boolean isAffine = !current.isQuiet && isAffine(read.symbol().getType()) && !read.symbol().getName().startsWith("$");
                emit(new Instruction.Take(value, (Value.Temp) next, read.slot(), read.at(), isAffine));
                return value;
            }
        }
        emit(new Instruction.Retain(value));
        return value;
    }

    /** The first value of a variable. A `const` never changes, so it can share the value of a global. */
    private Value takeInitial(Value value, BasicTypeSymbol symbol) {
        if (symbol.isMutable() || !(value instanceof Value.Temp)) return take(value, symbol.getType());
        for (Value next = value; next != null; next = current.origins.get(next)) {
            if (!current.globalParts.contains(next)) continue;
            views.add(symbol);
            return takeAsIs(value);
        }
        return takeAsIs(value);
    }

    /** Global constants never change, so what is stored somewhere else has to be a copy. */
    private Value copy(Value value, TypePiece type, String function) {
        if (type.isDynamic()) {
            Value.Slot slot = (Value.Slot) spill(value);
            callRuntime(function + "_any", MirType.VOID, slot);
            return load(slot);
        }
        return callRuntime(function, MirType.POINTER, value, int32(tagOf(type)));
    }

    /**
     * Whether a value has one owner. Everything else that is managed is shared:
     * strings and errors, dynamic values, traits, actors, and `&` types.
     */
    private boolean isAffine(TypePiece type) {
        if (type.isDynamic() || type.canBeNull()) return false;
        return switch (type.getKind()) {
            case ARRAY -> true;
            case STRUCT -> !(type.getDeclaration() instanceof TraitSymbol)
                && !(type.getDeclaration() instanceof ImplementationSymbol self && self.isActor());
            /* @HINT: An enum whose items hold nothing is no more than a number */
            case ENUM -> type.getDeclaration().getVariants().values().stream().anyMatch(variant -> !variant.types().isEmpty());
            default -> false;
        };
    }

    /** Whether a value can change, so that it matters who else has it. */
    private boolean canChange(TypePiece type) {
        return type.isDynamic() || type.is(Kind.ARRAY) || type.is(Kind.STRUCT) || type.is(Kind.ENUM);
    }

    private void noteOwner(Value value, BasicTypeSymbol owner) {
        if (owner.isGlobal() || views.contains(owner) || (owner.isCaptured()
                && !(owner.getType().getDeclaration() instanceof ImplementationSymbol captured && captured.isActor()))) {
            current.globalParts.add(value);
        } else if (current.borrowed.contains(owner)
                && !(owner.getType().getDeclaration() instanceof ImplementationSymbol self && self.isActor())) {
            current.argumentParts.add(value);
        }
    }

    private Value notePart(Value value, Expr target, TypePiece type) {
        if (!canChange(type)) return value;
        Expr owner = target;
        while (model.getVariable(owner) == null) {
            if (owner instanceof FieldAccess access) owner = access.getTarget();
            else if (owner instanceof Index index) owner = index.getTarget();
            else return value;
        }
        BasicTypeSymbol root = model.getVariable(owner);
        noteOwner(value, root);
        return value;
    }

    /** Store a reference in a place that owns its value, and let go of the one before. */
    private void assign(Value owned, Value address, Token at) {
        Value before = load(address, owned.type());
        emit(new Instruction.Store(owned, address, at));
        emit(new Instruction.Release(before));
    }

    /** Store a value in a slot that may own it. */
    private void give(Value value, TypePiece type, Value.Slot slot) {
        if (isManaged(type)) assign(take(value, type), slot, null); else store(value, slot);
    }

    /** A slot for the result of an expression with more than one way through it. */
    private Value.Slot newChoice(TypePiece type, String name) {
        Value.Slot slot = newSlot(mirType(type), name);
        noteText(slot, type);
        return isManaged(type) ? own(slot) : slot;
    }

    private Value readChoice(Value.Slot slot, TypePiece type) {
        Value value = markNeverNull(load(slot), type);
        if (isManaged(type)) current.pooled.put(value, slot);
        return value;
    }

    private void releaseScope(Scope scope) {
        for (int index = scope.owners().size() - 1; index >= 0; index--) {
            Value.Slot slot = scope.owners().get(index);
            if (current.captured.contains(slot)) continue;
            emit(new Instruction.Release(load(slot)));
            store(zero(slot.content()), slot);
        }
    }

    private void closeScope() {
        releaseScope(current.scopes.remove(current.scopes.size() - 1));
    }

    /** Release what ends with a jump out of some scopes. They stay open for the code that comes after. */
    private void leaveScopes(int outer) {
        for (int index = current.scopes.size() - 1; index >= outer; index--) releaseScope(current.scopes.get(index));
    }

    /** The variables that get another value somewhere inside a part of the source. */
    private Set<BasicTypeSymbol> changedIn(Object part) {
        Set<BasicTypeSymbol> found = Collections.newSetFromMap(new IdentityHashMap<>());
        StatementSubTreeResolver finder = new StatementSubTreeResolver() {
            @Override
            public Void visitAssignment(Assignment expr) {
                note(expr.getLeft());
                return super.visitAssignment(expr);
            }

            @Override
            public Void visitUnary(Unary expr) {
                TokenType operator = expr.getOperator().getType();
                if (operator == TokenType.INCREMENT || operator == TokenType.DECREMENT) note(expr.getRight());
                return super.visitUnary(expr);
            }

            private void note(Expr target) {
                if (target instanceof Variable variable && model.getVariable(variable) != null) found.add(model.getVariable(variable));
            }

            @Override
            public Void visitFunction(Function stmt) {
                return null;
            }
        };
        if (part instanceof Block block) finder.visitBlock(block);
        else if (part instanceof Stmt statement) statement.accept(finder);
        else ((Expr) part).accept(finder);
        return found;
    }

    /** @HINT: In `x = f(x);` the change comes last, so the old value is safe while the statement still uses it. */
    private Set<BasicTypeSymbol> changedBy(Stmt statement) {
        boolean isPlain = statement instanceof ExpressionSet set && set.getExpressions().size() == 1
            && set.getExpressions().get(0) instanceof Assignment assignment && assignment.getLeft() instanceof Variable;
        return changedIn(isPlain ? ((Assignment) ((ExpressionSet) statement).getExpressions().get(0)).getRight() : statement);
    }

    /* ============================
       Values
    ============================ */

    private Operand operand(Expr expression) {
        Object constant = model.getConstant(expression);
        return new Operand(constant == null ? emit(expression) : null, model.getType(expression), constant);
    }

    private Value valueAs(Operand operand, TypePiece target) {
        if (operand.constant() == null) return convert(operand.value(), operand.type(), target);
        return constantAs(operand.constant(), operand.type(), target);
    }

    /** Lower an expression and give its value the type that the surrounding code needs. */
    private Value emitAs(Expr expression, TypePiece target) {
        Value value = valueAs(operand(expression), target);
        SemanticModel.NullCheck check = model.getNullCheck(expression);
        if (check != null) emit(new Instruction.RequireValue(value, expression.getAnchor(), check.message(), check.help()));
        return value;
    }

    private Value constantAs(Object constant, TypePiece type, TypePiece target) {
        if (target.isNumeric() && TypeRules.fits(constant, target)) return numberAs(constant, target);
        Value value = switch (constant) {
            case Boolean bool -> bool(bool);
            case String text when type.is(Kind.STRING) -> new Value.Text(text);
            default -> numberAs(constant, type);
        };
        return convert(value, type, target);
    }

    private Value numberAs(Object constant, TypePiece type) {
        long number = constant instanceof Long whole ? whole : constant instanceof String text ? text.charAt(0) : 0;
        if (!type.isFloating()) return new Value.Constant(mirType(type), number);
        return new Value.Constant(mirType(type), constant instanceof Double real ? real : (Object) (double) number);
    }

    private Value convert(Value value, TypePiece source, TypePiece target) {
        Value result = convertValue(value, source, target);
        if (result != value && result instanceof Value.Temp && isManaged(source) && isManaged(target)) current.origins.put(result, value);
        return result;
    }

    private Value convertValue(Value value, TypePiece source, TypePiece target) {
        if (source.equals(target) || target.is(Kind.VOID)) return value;

        if (target.isDynamic()) {
            if (!source.isDynamic()) return box(value, source);
            if (source.is(Kind.ANY) && !target.is(Kind.ANY)) {
                int kind = target.getKind().ordinal() - Kind.ANY_NUMBER.ordinal();
                callRuntime("antro_any_require", MirType.VOID, spill(value), int32(kind));
                checkPanic("antro_any_require");
            }
            return value;
        }
        if (source.is(Kind.NIL)) return zero(mirType(target));
        if (source.isDynamic()) return unbox(value, target);

        MirType type = mirType(target);
        if (source.isInteger() && target.isInteger()) {
            if (source.getBits() == target.getBits()) return value;
            if (source.getBits() > target.getBits()) return cast(CastOperator.TRUNC, value, type);
            return cast(source.isSigned() ? CastOperator.SEXT : CastOperator.ZEXT, value, type);
        }
        if (source.isInteger() && target.isFloating()) {
            return cast(source.isSigned() ? CastOperator.SITOFP : CastOperator.UITOFP, value, type);
        }
        if (source.is(Kind.FLOAT) && target.is(Kind.DOUBLE)) return cast(CastOperator.FPEXT, value, type);
        return value; // @HINT: two pointer types that only differ in whether they can be null, or an object as its trait
    }

    private Value box(Value value, TypePiece type) {
        Value bits;
        if (type.is(Kind.NIL)) {
            bits = int64(0);
        } else if (type.isInteger() || type.is(Kind.BOOLEAN)) {
            bits = value.type().bits() == 64 ? value
                : cast(type.isSigned() ? CastOperator.SEXT : CastOperator.ZEXT, value, MirType.I64);
        } else if (type.isFloating()) {
            Value wide = type.is(Kind.FLOAT) ? cast(CastOperator.FPEXT, value, MirType.F64) : value;
            bits = cast(CastOperator.BITS_OF_DOUBLE, wide, MirType.I64);
        } else {
            bits = cast(CastOperator.POINTER_TO_INT, value, MirType.I64);
        }
        return insert(insert(zero(MirType.ANY), int64(tagOf(type)), 0), bits, 1);
    }

    /** Take a value out of a dynamic one. The program panics when it has another type. */
    private Value unbox(Value value, TypePiece target) {
        Value address = spill(value);
        Value result;

        if (target.isFloating()) {
            result = callRuntime("antro_any_to_double", MirType.F64, address);
            checkPanic("antro_any_to_double");
            return target.is(Kind.FLOAT) ? cast(CastOperator.FPTRUNC, result, MirType.F32) : result;
        }
        if (target.isInteger() || target.is(Kind.BOOLEAN)) {
            result = callRuntime("antro_any_to_integer", MirType.I64, address, int32(tagOf(target)));
            checkPanic("antro_any_to_integer");
            return mirType(target).bits() == 64 ? result : cast(CastOperator.TRUNC, result, mirType(target));
        }
        if (target.getDeclaration() instanceof TraitSymbol trait) {
            return unboxTrait(value, address, trait, target);
        }
        result = callRuntime("antro_any_to_pointer", MirType.POINTER, address, int32(tagOf(target)), nameOf(target),
            int32(target.is(Kind.ARRAY) ? tagOf(target.getElementType()) : 0), int32(target.canBeNull() ? 1 : 0));
        checkPanic("antro_any_to_pointer");
        markNeverNull(result, target);
        return result;
    }

    /** A dynamic value can become a trait when its type is one of those that implement the trait. */
    private Value unboxTrait(Value value, Value address, TraitSymbol trait, TypePiece target) {
        Value.Slot result = newSlot(MirType.POINTER, "trait");
        BasicBlock end = newBlock("trait.end");
        for (ImplementationSymbol implementation : implementationsOf(trait)) {
            BasicBlock found = newBlock("trait.found");
            BasicBlock next = newBlock("trait.next");
            Value matches = callRuntime("antro_any_is", MirType.I32, address, int32(Kind.STRUCT.ordinal()),
                new Value.TypeName(implementation), int64(-1), int32(0));
            branch(compare(CompareOperator.NE, matches, int32(0)), found, next);
            enter(found);
            store(callRuntime("antro_any_to_pointer", MirType.POINTER, address, int32(Kind.STRUCT.ordinal()),
                new Value.TypeName(implementation), int32(0), int32(0)), result);
            jumpTo(end);
            enter(next);
        }
        store(callRuntime("antro_any_to_pointer", MirType.POINTER, address, int32(Kind.STRUCT.ordinal()),
            new Value.TypeName(trait), int32(0), int32(target.canBeNull() ? 1 : 0)), result);
        checkPanic("antro_any_to_pointer");
        jumpTo(end);
        enter(end);
        return load(result);
    }

    private Value nameOf(TypePiece type) {
        return type.getDeclaration() == null ? zero(MirType.POINTER) : new Value.TypeName(type.getDeclaration());
    }

    /** @INFO: -1 stands for elements that carry their own tag */
    private int tagOf(TypePiece type) {
        /* @HINT: For the runtime, a function is a struct with its code and its environment */
        return type.isDynamic() ? -1 : type.is(Kind.FUNCTION) ? Kind.STRUCT.ordinal() : type.getKind().ordinal();
    }

    private Value asText(Operand operand) {
        if (operand.type().is(Kind.STRING) && !operand.type().canBeNull()) return valueAs(operand, TypePiece.STRING);
        return pool(callRuntime("antro_to_str", MirType.POINTER, spill(valueAs(operand, TypePiece.ANY))), TypePiece.STRING);
    }

    /* ============================
       Expressions
    ============================ */

    /** An expression that is a whole statement. */
    private void emitUnused(Expr expression) {
        if (expression instanceof Assignment assignment) emitAssignment(assignment, false); else emit(expression);
    }

    private Value emit(Expr expression) {
        Object constant = model.getConstant(expression);
        if (constant != null) return constantAs(constant, model.getType(expression), model.getType(expression));

        CallableTypeSymbol function = model.getFunctionValue(expression);
        if (function != null) return functionValue(function, expression instanceof AnonymousFunction);

        return switch (expression) {
            case Literal literal -> int64(0); // @HINT: only `null` is left; its type comes from `convert`
            case Variable variable -> readVariable(model.getVariable(variable), variable.getAnchor());
            case FormattedString text -> {
                Value result = null;
                for (Expr part : text.getParts()) {
                    Value next = asText(operand(part));
                    result = result == null ? next
                        : pool(callRuntime("antro_str_concat", MirType.POINTER, result, next), TypePiece.STRING);
                }
                yield result == null ? new Value.Text("") : result;
            }
            case FieldAccess access -> emitFieldAccess(access);
            case Index index -> {
                EnumVariant variant = model.getVariant(index);
                if (variant != null) yield emitVariant(variant, List.of(new FieldInit(null, index.getPosition())));
                TypePiece type = model.getType(index);
                yield notePart(share(markNeverNull(load(place(index).address(), mirType(type)), type), type), index, type);
            }
            case Unary unary -> emitUnary(unary);
            case Binary binary -> emitBinary(binary);
            case Assignment assignment -> emitAssignment(assignment, true);
            case Ternary ternary -> {
                TypePiece type = model.getType(ternary);
                Value.Slot slot = newChoice(type, "choice");
                BasicBlock then = newBlock("then");
                BasicBlock otherwise = newBlock("else");
                BasicBlock end = newBlock("end");
                condition(ternary.getCondition(), then, otherwise);
                enter(then);
                give(emitAs(ternary.getThenValue(), type), type, slot);
                jumpTo(end);
                enter(otherwise);
                give(emitAs(ternary.getElseValue(), type), type, slot);
                jumpTo(end);
                enter(end);
                yield readChoice(slot, type);
            }
            case Call call -> emitCall(call).value();
            case Trial trial -> emitTrial(trial);
            case ArrayLiteral array -> emitArray(array);
            case StructLiteral literal -> {
                EnumVariant variant = model.getVariant(literal);
                if (variant != null) yield emitVariant(variant, literal.getFields());
                EnumVariant wrapper = model.getWrapper(literal);
                yield wrapper == null ? emitStruct(literal, model.getType(literal).getDeclaration())
                    : emitVariantOf(wrapper, List.of(emitStruct(literal, wrapper.types().get(0).getDeclaration())));
            }
            case Match match -> emitMatch(match);
            default -> throw new UnsupportedOperationException(
                "code generation for " + expression.getClass().getSimpleName() + " is not supported yet"
            );
        };
    }

    private Value functionValue(CallableTypeSymbol symbol, boolean isNew) {
        if (symbol.getRole() != Role.CLOSURE) return new Value.FunctionObject(standInFor(symbol));
        /* @HINT: Its name inside itself stands for the value that it was called through */
        return isNew ? makeClosure(symbol) : neverNull(current.function.getParameters().get(0));
    }

    /** Put the code of a function and what it uses of the function around it into one value. */
    private Value makeClosure(CallableTypeSymbol symbol) {
        if (symbol.getCaptures().isEmpty()) return new Value.FunctionObject(nameOf(symbol));

        List<Value> values = new ArrayList<>();
        for (Map.Entry<BasicTypeSymbol, BasicTypeSymbol> capture : symbol.getCaptures().entrySet()) {
            boolean isSelf = current.body.function() != null && capture.getKey() == model.getDeclaration(current.body.function());
            if (isSelf && current.body.symbol().getRole() == Role.INIT) emit(new Instruction.Mark("use self", capture.getValue().getToken()));
            values.add(readVariable(capture.getKey(), capture.getValue().getToken()));
        }
        TypeLayout layout = closureLayout(symbol);
        Value closure = allocate(layout, new Value.TypeInfo(layout));
        store(new Value.FunctionAddress(nameOf(symbol)), fieldAddress(layout, closure, 1));
        int index = 0;
        for (BasicTypeSymbol variable : symbol.getCaptures().keySet()) {
            store(take(values.get(index), variable.getType()), fieldAddress(layout, closure, index + 2));
            index++;
        }
        return closure;
    }

    /** A function that is called like one with an environment, and passes everything on to a plain function. */
    private String standInFor(CallableTypeSymbol symbol) {
        return helper("antro.value." + nameOf(symbol), name -> {
            SemanticModel.FunctionBody body = helperBody(name, symbol.getReturnType(), symbol.canEject(), main.getFunctions().get(0).unit());
            List<MirType> parameters = new ArrayList<>(List.of(MirType.POINTER));
            parameters.addAll(parameterTypesOf(symbol));
            MirFunction function = new MirFunction(name, parameters, returnTypeOf(symbol.getReturnType(), symbol.canEject()), null);
            startFunction(body, function, false);
            CallResult result = callDirect(symbol, null, List.copyOf(function.getParameters().subList(1, parameters.size())), null);
            if (result.value() != null) store(result.value(), current.resultSlot);
            if (result.error() != null) store(result.error(), current.errorSlot);
            finishFunction();
        });
    }

    private Value readVariable(BasicTypeSymbol symbol, Token at) {
        Value place = places.get(symbol);
        MirType type = mirType(symbol.getType());
        boolean isChecked = !symbol.isInitialized() && !symbol.isGlobal()
            && (current.declaredInDefer == null || current.declaredInDefer.contains(symbol));
        Value.Temp result = current.function.newTemp(type);
        emit(new Instruction.Load(result, place, at, isChecked));
        markNeverNull(result, symbol.getType());
        if (canChange(symbol.getType())) noteOwner(result, symbol);
        if (current.changing.contains(symbol)) return share(result, symbol.getType());
        if (isManaged(symbol.getType()) && place instanceof Value.Slot slot && !current.borrowed.contains(symbol)) {
            current.reads.put(result, new VariableRead(slot, symbol, at));
        }
        return result;
    }

    private Value emitFieldAccess(FieldAccess access) {
        EnumVariant variant = model.getVariant(access);
        if (variant != null) return emitVariant(variant, List.of());

        BasicTypeSymbol constant = model.getVariable(access);
        if (constant != null) return readVariable(constant, access.getAnchor());

        TypePiece target = model.getType(access.getTarget());
        if (target.is(Kind.ERROR) || target.is(Kind.ERROR_CONTEXT)) {
            Value error = emit(access.getTarget());
            checkNull(error, target, access.getField());
            return switch (access.getField().getImage()) {
                case "message" -> pool(neverNull(callRuntime("antro_err_message", MirType.POINTER, error)), TypePiece.STRING);
                case "cause" -> pool(neverNull(callRuntime("antro_err_cause", MirType.POINTER, error)), TypePiece.STRING);
                case "isEjected" -> cast(CastOperator.TRUNC, callRuntime("antro_err_is_ejected", MirType.I32, error), MirType.I1);
                default -> error; // @HINT: `context` is the error itself, seen as an error context
            };
        }
        TypePiece type = model.getType(access);
        return notePart(share(markNeverNull(load(place(access).address(), mirType(type)), type), type), access, type);
    }

    private void checkNull(Value pointer, TypePiece type, Token at) {
        if (!type.canBeNull()) return;
        panicWhen(isNull(pointer), "cannot read `" + at.getImage() + "` of null", at);
    }

    /**
     * Work out where a value is stored. Everything that the place depends on
     * runs once, here; `address()` can then be used more than once.
     */
    private Place place(Expr target) {
        if (target instanceof Variable variable) {
            Value slot = places.get(model.getVariable(variable));
            return () -> slot;
        }

        if (target instanceof FieldAccess access) {
            TypePiece owner = model.getType(access.getTarget());
            Value object = emit(access.getTarget());
            checkNull(object, owner, access.getField());

            if (owner.getDeclaration() instanceof TraitSymbol trait) {
                return onObject(object, () -> callRuntime(traitField(trait, access.getField().getImage()), MirType.POINTER, object));
            }
            Slot slot = model.getSlot(access);
            if (slot != null) {
                ImplementationSymbol self = (ImplementationSymbol) owner.getDeclaration();
                noteUse(access.getTarget(), slot, access.getField());
                return onObject(object, () -> fieldAddress(self, object, slot));
            }
            int position = model.getMemberPosition(access);
            return onObject(object, () -> memberAddress(access.getTarget(), owner, object, position));
        }

        Index index = (Index) target;
        TypePiece owner = model.getType(index.getTarget());
        Value object = emit(index.getTarget());

        if (owner.is(Kind.ENUM)) {
            int position = model.getMemberPosition(index);
            return onObject(object, () -> memberAddress(index.getTarget(), owner, object, position));
        }

        checkNull(object, owner, index.getBracket());
        Value position = emitAs(index.getPosition(), model.getType(index.getPosition()).is(Kind.UINT64) ? TypePiece.UINT64 : TypePiece.LONG);
        Value.PlainText where = new Value.PlainText(position(index.getBracket()));
        return new Place() {
            @Override
            public Value address() {
                Value address = callRuntime("antro_arr_at", MirType.POINTER, object, position, where);
                checkPanic("antro_arr_at");
                return address;
            }

            @Override
            public Value addressForWrite() {
                Value address = callRuntime("antro_arr_write", MirType.POINTER, object, position, where);
                checkPanic("antro_arr_write");
                return address;
            }
        };
    }

    private Place onObject(Value object, java.util.function.Supplier<Value> address) {
        return new Place() {
            @Override
            public Value address() {
                return address.get();
            }

            @Override
            public Value addressForWrite() {
                emit(new Instruction.Barrier(object));
                return address.get();
            }
        };
    }

    /** Note for the flow analysis that `init` uses a field, or all of `self` when the slot is null. */
    private void noteUse(Expr target, Slot slot, Token at) {
        if (current.body.symbol().getRole() != Role.INIT || !isSelf(target)) return;
        if (slot == null) {
            emit(new Instruction.Mark("use self", at));
        } else {
            emit(new Instruction.Mark(slot.owner() == current.body.symbol().getOwner() ? "use " + slot.name() : "use parent", at));
        }
    }

    private boolean isSelf(Expr expression) {
        return expression instanceof Variable variable && current.body.function() != null
            && current.body.symbol().getRole() != Role.FUNCTION && current.body.symbol().getRole() != Role.CLOSURE
            && model.getVariable(variable) != null && model.getVariable(variable) == model.getDeclaration(current.body.function());
    }

    private Value memberAddress(Expr target, TypePiece owner, Value object, int position) {
        if (owner.is(Kind.STRUCT)) return fieldAddress(structLayout(owner.getDeclaration()), object, position + 1);
        EnumVariant variant = model.getVariable(target).getVariant();
        return fieldAddress(variantLayout(variant), object, ENUM_HEADER_FIELDS + position);
    }

    private Value fieldAddress(ImplementationSymbol self, Value object, Slot slot) {
        return fieldAddress(objectLayout(self), object, (self.isActor() ? 2 : 1) + self.getLayout().indexOf(slot));
    }

    private Value emitUnary(Unary unary) {
        TypePiece type = model.getType(unary.getRight());

        switch (unary.getOperator().getType()) {
            case LOGICAL_NOT -> {
                return binary(BinaryOperator.XOR, emitAs(unary.getRight(), TypePiece.BOOLEAN), bool(true));
            }
            case INCREMENT, DECREMENT -> {
                Place place = place(unary.getRight());
                Value address = place.addressForWrite();
                Value before = loadPlace(address, type, unary.getOperator(), unary.getRight());
                TokenType operator = unary.getOperator().getType() == TokenType.INCREMENT ? TokenType.PLUS : TokenType.MINUS;
                Value after = emitArithmetic(
                    operator, new Operand(before, type, null), new Operand(null, TypePiece.INT, 1L), type, unary.getOperator()
                );
                if (!isManaged(type)) {
                    emit(new Instruction.Store(after, address, unary.getOperator()));
                    return unary.isPostfix() ? before : after;
                }
                share(before, type);
                emit(new Instruction.Retain(after));
                assign(after, address, unary.getOperator());
                return unary.isPostfix() ? before : after;
            }
            case MINUS -> {
                Value value = emit(unary.getRight());
                if (type.isFloating()) return binary(BinaryOperator.FSUB, new Value.Constant(value.type(), -0.0), value);
                if (type.isInteger()) return binary(BinaryOperator.SUB, zero(value.type()), value);
                return emitArithmetic(TokenType.MINUS, new Operand(null, TypePiece.INT, 0L),
                    new Operand(value, type, null), type, unary.getOperator());
            }
            default -> {
                return emit(unary.getRight());
            }
        }
    }

    /** Read a place that is about to change. */
    private Value loadPlace(Value address, TypePiece type, Token at, Expr target) {
        BasicTypeSymbol symbol = target instanceof Variable variable ? model.getVariable(variable) : null;
        return symbol == null ? load(address, mirType(type)) : readVariable(symbol, target.getAnchor());
    }

    private Value emitBinary(Binary binary) {
        Token operator = binary.getOperator();

        switch (operator.getType()) {
            case LOGICAL_AND, LOGICAL_OR -> {
                Value.Slot slot = newSlot(MirType.I1, "logical");
                BasicBlock yes = newBlock("logical.yes");
                BasicBlock no = newBlock("logical.no");
                BasicBlock end = newBlock("logical.end");
                condition(binary, yes, no);
                enter(yes);
                store(bool(true), slot);
                jumpTo(end);
                enter(no);
                store(bool(false), slot);
                jumpTo(end);
                enter(end);
                return load(slot);
            }
            case EQUAL, NOT_EQUAL, STRICT_EQUAL, STRICT_NOT_EQUAL -> {
                boolean isStrict = operator.getType() == TokenType.STRICT_EQUAL || operator.getType() == TokenType.STRICT_NOT_EQUAL;
                boolean isNegative = operator.getType() == TokenType.NOT_EQUAL || operator.getType() == TokenType.STRICT_NOT_EQUAL;
                Operand left = operand(binary.getLeft());
                Value equal = emitEqual(left, operand(binary.getRight()), isStrict, operator);
                return isNegative ? binary(BinaryOperator.XOR, equal, bool(true)) : equal;
            }
            case LESS, LESS_EQUAL, GREATER, GREATER_EQUAL -> {
                Operand left = operand(binary.getLeft());
                return emitCompare(operator.getType(), left, operand(binary.getRight()));
            }
            default -> {
                Operand left = operand(binary.getLeft());
                return emitArithmetic(operator.getType(), left, operand(binary.getRight()), model.getType(binary), operator);
            }
        }
    }

    private Value emitEqual(Operand left, Operand right, boolean isStrict, Token at) {
        TypePiece leftType = left.type(), rightType = right.type();

        if (!leftType.isDynamic() && !rightType.isDynamic()) {
            if (leftType.is(Kind.NIL) != rightType.is(Kind.NIL)) {
                Operand other = leftType.is(Kind.NIL) ? right : left;
                if (other.constant() != null || mirType(other.type()) != MirType.POINTER) return bool(false);
                return isNull(other.value());
            }
            boolean mixesTypes = !leftType.isSameApartFromNull(rightType)
                && !(leftType.getDeclaration() instanceof TraitSymbol) && !(rightType.getDeclaration() instanceof TraitSymbol) && left.constant() == null && right.constant() == null
                && !leftType.is(Kind.NIL) && !rightType.is(Kind.NIL);
            if (isStrict && mixesTypes) return bool(false);

            if (leftType.is(Kind.BOOLEAN) && rightType.is(Kind.BOOLEAN)) {
                return compare(CompareOperator.EQ, valueAs(left, leftType), valueAs(right, rightType));
            }
            if (leftType.is(Kind.ENUM) && rightType.isInteger()) return emitEqual(enumValue(left, at), right, false, at);
            if (rightType.is(Kind.ENUM) && leftType.isInteger()) return emitEqual(left, enumValue(right, at), false, at);

            TypePiece common = TypeRules.commonNumber(leftType, left.constant(), rightType, right.constant());
            if (common == null && left.constant() instanceof String && rightType.isNumeric()) common = rightType;
            if (common == null && right.constant() instanceof String && leftType.isNumeric()) common = leftType;
            if (common != null) {
                return compare(common.isFloating() ? CompareOperator.FEQ : CompareOperator.EQ, valueAs(left, common), valueAs(right, common));
            }
        }

        Value equal = callRuntime("antro_any_equal", MirType.I32,
            spill(valueAs(left, TypePiece.ANY)), spill(valueAs(right, TypePiece.ANY)), int32(isStrict ? 1 : 0));
        return cast(CastOperator.TRUNC, equal, MirType.I1);
    }

    private Operand enumValue(Operand item, Token at) {
        checkNull(item.value(), item.type(), at);
        return new Operand(load(fieldAddress(enumHeader(), item.value(), 2), MirType.I64), TypePiece.LONG, null);
    }

    private Value emitCompare(TokenType operator, Operand left, Operand right) {
        int order = switch (operator) {
            case LESS -> 0;
            case LESS_EQUAL -> 1;
            case GREATER -> 2;
            default -> 3;
        };

        TypePiece common = TypeRules.commonNumber(left.type(), left.constant(), right.type(), right.constant());
        if (common != null) {
            CompareOperator[] operators = common.isFloating()
                ? new CompareOperator[] { CompareOperator.FLT, CompareOperator.FLE, CompareOperator.FGT, CompareOperator.FGE }
                : common.isSigned()
                ? new CompareOperator[] { CompareOperator.SLT, CompareOperator.SLE, CompareOperator.SGT, CompareOperator.SGE }
                : new CompareOperator[] { CompareOperator.ULT, CompareOperator.ULE, CompareOperator.UGT, CompareOperator.UGE };
            Value a = valueAs(left, common);
            return compare(operators[order], a, valueAs(right, common));
        }

        Value a = spill(valueAs(left, TypePiece.ANY));
        Value result = callRuntime("antro_any_compare", MirType.I32, a, spill(valueAs(right, TypePiece.ANY)), int32(order));
        checkPanic("antro_any_compare");
        return cast(CastOperator.TRUNC, result, MirType.I1);
    }

    /**
     * @param type the type that the type checker gave to the result.
     */
    private Value emitArithmetic(TokenType operator, Operand left, Operand right, TypePiece type, Token at) {
        if (type.is(Kind.STRING)) {
            Value start = asText(left);
            return pool(neverNull(callRuntime("antro_str_concat", MirType.POINTER, start, asText(right))), TypePiece.STRING);
        }

        if (type.isDynamic()) {
            Value.Slot result = newSlot(MirType.ANY, "result");
            Value a = spill(valueAs(left, TypePiece.ANY));
            callRuntime("antro_any_binary", MirType.VOID, result, a, spill(valueAs(right, TypePiece.ANY)), int32(operatorCode(operator)));
            checkPanic("antro_any_binary");
            return pool(load(result), type);
        }

        Value a = valueAs(left, type), b = valueAs(right, type);
        if (type.isFloating()) {
            return binary(switch (operator) {
                case PLUS -> BinaryOperator.FADD;
                case MINUS -> BinaryOperator.FSUB;
                case STAR -> BinaryOperator.FMUL;
                case SLASH -> BinaryOperator.FDIV;
                default -> BinaryOperator.FREM;
            }, a, b);
        }

        /* @HINT: Whole numbers wrap around when they get too large */
        return switch (operator) {
            case PLUS -> binary(BinaryOperator.ADD, a, b);
            case MINUS -> binary(BinaryOperator.SUB, a, b);
            case STAR -> binary(BinaryOperator.MUL, a, b);
            case SLASH, MODULO -> emitDivision(operator == TokenType.SLASH, a, b, type, right.constant() != null, at);
            case BIT_AND -> binary(BinaryOperator.AND, a, b);
            case BIT_OR -> binary(BinaryOperator.OR, a, b);
            default -> {
                /* @HINT: Shifting by the full width or more is undefined, so only the low bits count */
                Value amount = binary(BinaryOperator.AND, b, new Value.Constant(b.type(), type.getBits() - 1L));
                yield binary(operator == TokenType.SHIFT_LEFT ? BinaryOperator.SHL
                    : type.isSigned() ? BinaryOperator.ASHR : BinaryOperator.LSHR, a, amount);
            }
        };
    }

    private int operatorCode(TokenType operator) {
        return switch (operator) {
            case PLUS -> '+';
            case MINUS -> '-';
            case STAR -> '*';
            case SLASH -> '/';
            case MODULO -> '%';
            case BIT_AND -> '&';
            case BIT_OR -> '|';
            case SHIFT_LEFT -> 'l';
            default -> 'r';
        };
    }

    private Value emitDivision(boolean isQuotient, Value a, Value b, TypePiece type, boolean isConstant, Token at) {
        if (!isConstant) panicWhen(compare(CompareOperator.EQ, b, zero(b.type())), "division by zero", at);
        if (!type.isSigned()) return binary(isQuotient ? BinaryOperator.UDIV : BinaryOperator.UREM, a, b);

        /* @HINT: The lowest number divided by -1 does not fit and stops the processor, so do -1 by hand */
        Value isMinusOne = compare(CompareOperator.EQ, b, new Value.Constant(b.type(), -1L));
        Value safe = select(isMinusOne, new Value.Constant(b.type(), 1L), b);
        if (!isQuotient) return binary(BinaryOperator.SREM, a, safe);
        return select(isMinusOne, binary(BinaryOperator.SUB, zero(a.type()), a), binary(BinaryOperator.SDIV, a, safe));
    }

    private Value emitAssignment(Assignment assignment, boolean isUsed) {
        TypePiece type = model.getType(assignment.getLeft());
        Token at = assignment.getOperator();
        TokenType operator = switch (at.getType()) {
            case PLUS_ASSIGN -> TokenType.PLUS;
            case MINUS_ASSIGN -> TokenType.MINUS;
            case STAR_ASSIGN -> TokenType.STAR;
            case SLASH_ASSIGN -> TokenType.SLASH;
            case MOD_ASSIGN -> TokenType.MODULO;
            default -> null;
        };

        if (operator == null) {
            /* @HINT: The value comes first, because working it out can move the elements of an array */
            Value value = emitAs(assignment.getRight(), type);
            return change(place(assignment.getLeft()).addressForWrite(), value, type, at, isUsed);
        }

        Place place = place(assignment.getLeft());
        Operand before = new Operand(loadPlace(place.address(), type, at, assignment.getLeft()), type, null);
        Value value = emitArithmetic(operator, before, operand(assignment.getRight()), type, at);
        return change(place.addressForWrite(), value, type, at, isUsed);
    }

    private Value change(Value address, Value value, TypePiece type, Token at, boolean isUsed) {
        if (!isManaged(type)) {
            emit(new Instruction.Store(value, address, at));
            return value;
        }
        assign(take(value, type), address, at);
        return isUsed ? share(value, type) : value;
    }

    /* ============================
       Calls
    ============================ */

    private CallResult emitCall(Call call) {
        CallableTypeSymbol symbol = model.getCall(call);
        CallableTypeSymbol.RuntimeBinding binding = symbol.getBinding();

        if (binding != null && binding.symbolName().equals("array")) return new CallResult(emitArrayCall(call), null);
        if (binding != null) return pool(emitRuntimeCall(call, symbol), symbol.getReturnType());

        Value self = null;
        boolean isSelf = false;
        if (symbol.getRole() == Role.METHOD || symbol.getRole() == Role.TRAIT_METHOD) {
            self = emit(call.getCallee());
            isSelf = isSelf(call.getCallee());
            checkNull(self, model.getType(call.getCallee()), call.getIdentifier());
            noteUse(call.getCallee(), null, call.getIdentifier());
        }
        if (symbol.getRole() == Role.VALUE) {
            Expr function = model.getCalledValue(call);
            self = emitAs(function, model.getType(function));
        }
        if (symbol.getRole() == Role.CLOSURE) self = neverNull(current.function.getParameters().get(0)); // @HINT: it calls itself
        List<Value> arguments = new ArrayList<>();
        for (int index = 0; index < symbol.getArity(); index++) {
            Expr argument = call.getArguments().get(index);
            noteUse(argument, null, argument.getAnchor());
            arguments.add(emitAs(argument, symbol.getParameterTypes().get(index)));
        }
        if (symbol.getRole() == Role.INIT || symbol.getRole() == Role.ENTRY) {
            self = load(places.get(model.getDeclaration(current.body.function())));
            isSelf = true;
        }

        CallResult result = switch (symbol.getRole()) {
            case FUNCTION, INIT, ENTRY, CLOSURE -> callDirect(symbol, self, arguments, call.getIdentifier());
            case VALUE -> callValue(symbol, self, arguments, call.getIdentifier());
            case METHOD -> callMethod(symbol, self, arguments, isSelf, call.getIdentifier());
            case TRAIT_METHOD -> callNamed(traitDispatch(symbol), symbol, self, arguments, call.getIdentifier());
            case CREATE -> create(symbol, arguments, call.getIdentifier());
            case SPAWN -> spawn(symbol, arguments, call.getIdentifier());
        };
        if (symbol.getRole() == Role.INIT || symbol.getRole() == Role.ENTRY) {
            emit(new Instruction.Mark("super " + symbol.getOwner().getName(), call.getIdentifier()));
        }
        markNeverNull(result.value(), symbol.getReturnType());
        return pool(result, symbol.getReturnType());
    }

    private CallResult pool(CallResult result, TypePiece type) {
        pool(result.error(), TypePiece.ERROR);
        pool(result.value(), type);
        return result;
    }

    /** @INFO: The functions from here to `spawn` return values that have no owner yet. */
    private CallResult callDirect(CallableTypeSymbol symbol, Value self, List<Value> arguments, Token at) {
        return callNamed(nameOf(symbol), symbol, self, arguments, at);
    }

    private CallResult callNamed(String name, CallableTypeSymbol symbol, Value self, List<Value> arguments, Token at) {
        List<Value> all = new ArrayList<>(arguments);
        if (self != null) all.add(0, self);
        Value result = call(name, returnTypeOf(symbol.getReturnType(), symbol.canEject()), all, at);
        checkPanic(name);
        return resultOf(symbol, result);
    }

    /** Call whatever function a value stands for. The value itself is the environment, and has the address of the code. */
    private CallResult callValue(CallableTypeSymbol symbol, Value function, List<Value> arguments, Token at) {
        if (symbol.getTarget() != null) return callNamed(nameOf(symbol.getTarget()), symbol, function, arguments, at);

        MirType type = returnTypeOf(symbol.getReturnType(), symbol.canEject());
        List<Value> all = new ArrayList<>(List.of(function));
        all.addAll(arguments);
        Value code = load(fieldAddress(TypeLayout.PLAIN_FUNCTION, function, 1), MirType.POINTER);
        Value.Temp result = type.equals(MirType.VOID) ? null : newTemp(type);
        emit(new Instruction.CallValue(result, code, type, List.copyOf(all), at));
        checkPanic(Instruction.CallValue.NAME);
        return resultOf(symbol, result);
    }

    private CallResult resultOf(CallableTypeSymbol symbol, Value result) {
        if (!symbol.canEject()) return new CallResult(result, null);
        if (symbol.getReturnType().is(Kind.VOID)) return new CallResult(null, result);
        return new CallResult(extract(result, 0), extract(result, 1));
    }

    /**
     * Call a function of an implementation. On an actor other than the one 
     * that is running, the call is a message.
     */
    private CallResult callMethod(CallableTypeSymbol symbol, Value self, List<Value> arguments, boolean isSelf, Token at) {
        ImplementationSymbol implementation = (ImplementationSymbol) symbol.getReceiver();
        if (isSelf || !implementation.isActor()) return callDirect(symbol, self, arguments, at);

        boolean hasValue = !symbol.getReturnType().is(Kind.VOID);
        MirType type = mirType(symbol.getReturnType());
        Value.Slot value = hasValue ? newSlot(type, "reply") : null;
        Value.Slot error = symbol.canEject() ? newSlot(MirType.POINTER, "reply.error") : null;
        BasicBlock remote = newBlock("actor.send");
        BasicBlock local = newBlock("actor.call");
        BasicBlock end = newBlock("actor.end");
        branch(compare(CompareOperator.NE, callRuntime("antro_is_remote", MirType.I32, self), int32(0)), remote, local);

        enter(remote);
        Value payload = newMessage(symbol, handlerOf(symbol), arguments);
        if (!hasValue && !symbol.canEject()) {
            callRuntime("antro_send", MirType.VOID, self, payload);
        } else {
            Value failure = callRuntime("antro_ask", MirType.POINTER, self, payload, int32(symbol.canEject() ? 1 : 0));
            if (error != null) store(failure, error);
            if (hasValue) store(load(fieldAddress(messageLayout(symbol), payload, 0), type), value);
            callRuntime("antro_message_free", MirType.VOID, payload);
        }
        checkPanic("antro_ask");
        jumpTo(end);

        enter(local);
        CallResult direct = callDirect(symbol, self, arguments, at);
        if (hasValue) store(direct.value(), value);
        if (error != null) store(direct.error(), error);
        jumpTo(end);

        enter(end);
        return new CallResult(hasValue ? load(value) : null, error == null ? null : load(error));
    }

    /** Pack a function and copies of its arguments. The first field is for the reply. */
    private Value newMessage(CallableTypeSymbol symbol, String handler, List<Value> arguments) {
        module.markActorsUsed();
        TypeLayout layout = messageLayout(symbol);
        Value payload = callRuntime("antro_message_new", MirType.POINTER, new Value.FunctionAddress(handler), sizeOf(layout));
        for (int index = 0; index < arguments.size(); index++) {
            store(copyForActor(arguments.get(index), symbol.getParameterTypes().get(index)), fieldAddress(layout, payload, index + 1));
        }
        return payload;
    }

    private TypeLayout messageLayout(CallableTypeSymbol symbol) {
        return layouts.computeIfAbsent(symbol, key -> {
            List<MirType> fields = new ArrayList<>();
            fields.add(symbol.getReturnType().is(Kind.VOID) ? MirType.I64 : mirType(symbol.getReturnType()));
            for (TypePiece type : symbol.getParameterTypes()) fields.add(mirType(type));
            return new TypeLayout(key, null, List.copyOf(fields), Collections.nCopies(fields.size(), TypeLayout.NO_TAG), false);
        });
    }

    /** Actors share no memory that can change, so everything that can is copied on its way. */
    private Value copyForActor(Value value, TypePiece type) {
        if (type.isDynamic()) {
            Value.Slot slot = (Value.Slot) spill(value);
            callRuntime("antro_copy_any", MirType.VOID, slot);
            return load(slot);
        }
        return switch (type.getKind()) {
            case STRING, ARRAY, STRUCT, ENUM, ERROR, ERROR_CONTEXT, FUNCTION ->
                callRuntime("antro_copy", MirType.POINTER, value, int32(type.is(Kind.ERROR_CONTEXT) ? Kind.ERROR.ordinal() : tagOf(type)));
            default -> value;
        };
    }

    /** The function that runs in the actor when the message arrives: it unpacks the message and makes the call. */
    private String handlerOf(CallableTypeSymbol symbol) {
        return helper("antro.handle." + nameOf(symbol), name -> {
            SemanticModel.FunctionBody body = helperBody(name, TypePiece.VOID, true, main.getFunctions().get(0).unit());
            MirFunction function = new MirFunction(name, List.of(MirType.POINTER, MirType.POINTER), MirType.POINTER, null).export();
            startFunction(body, function, false);
            Value payload = function.getParameters().get(1);
            CallResult result = callDirect(symbol, function.getParameters().get(0), readMessage(symbol, payload), null);
            pool(result, symbol.getReturnType());
            if (result.value() != null) {
                store(copyForActor(result.value(), symbol.getReturnType()), fieldAddress(messageLayout(symbol), payload, 0));
            }
            if (result.error() != null) {
                store(callRuntime("antro_copy", MirType.POINTER, result.error(), int32(Kind.ERROR.ordinal())), current.errorSlot);
            }
            finishFunction();
        });
    }

    private List<Value> readMessage(CallableTypeSymbol symbol, Value payload) {
        List<Value> arguments = new ArrayList<>();
        for (int index = 0; index < symbol.getArity(); index++) {
            /* @HINT: The message made these copies for the call, so they end with it */
            TypePiece type = symbol.getParameterTypes().get(index);
            arguments.add(pool(load(fieldAddress(messageLayout(symbol), payload, index + 1), mirType(type)), type));
        }
        return arguments;
    }

    /** `Name::new(...)`: make the object, then run `init` and `entry`. */
    private CallResult create(CallableTypeSymbol symbol, List<Value> arguments, Token at) {
        ImplementationSymbol self = (ImplementationSymbol) symbol.getReceiver();
        Value object = allocate(objectLayout(self), new Value.TypeInfo(objectLayout(self)));
        Value error = setUp(self, object, arguments, at);
        return new CallResult(take(object, self.getType()), error);
    }

    /** @return the error that `init` ejected, or null when it cannot. */
    private Value setUp(ImplementationSymbol self, Value object, List<Value> arguments, Token at) {
        CallableTypeSymbol init = (CallableTypeSymbol) self.getCompiled().get(new Slot(self, "init()"));
        CallableTypeSymbol entry = (CallableTypeSymbol) self.getCompiled().get(new Slot(self, "entry()"));
        Value error = init == null ? null : callDirect(init, object, arguments, at).error();
        if (entry == null) return error;

        if (error == null) {
            callDirect(entry, object, List.of(), at);
            return null;
        }
        BasicBlock run = newBlock("entry.run");
        BasicBlock end = newBlock("entry.end");
        branch(isNull(error), run, end);
        enter(run);
        callDirect(entry, object, List.of(), at);
        jumpTo(end);
        enter(end);
        return error;
    }

    /** Tell the runtime which function wants to know about actors that gave up. */
    private void registerSupervisor(ImplementationSymbol self, Value object) {
        if (self.getAllTraits().stream().noneMatch(TraitSymbol::isSupervisor)) return;
        for (ImplementationSymbol part : self.getTree()) {
            if (!ImplementationSymbol.hasPublicMethod(part, "childFailed")) continue;
            CallableTypeSymbol symbol = (CallableTypeSymbol) self.getCompiled().get(new Slot(part, "childFailed"));
            /* @NOTE: The runtime fills this message in by itself; see `ChildFailed` in `antro_actors.c` */
            callRuntime("antro_actor_supervise", MirType.VOID, object, new Value.FunctionAddress(handlerOf(symbol)));
            return;
        }
    }

    private void registerRestartLimit(ImplementationSymbol self, Value object) {
        if (self.getAllTraits().stream().noneMatch(TraitSymbol::isRestartLimit)) return;
        List<Value> limits = new ArrayList<>();
        for (String name : List.of("maxRestarts", "withinSeconds")) {
            for (ImplementationSymbol part : self.getTree()) {
                if (!ImplementationSymbol.hasPublicField(part, name)) continue;
                limits.add(load(fieldAddress(self, object, new Slot(part, name)), MirType.I32));
                break;
            }
        }
        callRuntime("antro_actor_limit", MirType.VOID, object, limits.get(0), limits.get(1));
        checkPanic("antro_actor_limit");
    }

    /** `Name::spawn(...)`: start an actor and wait until its `init` and `entry` are done. */
    private CallResult spawn(CallableTypeSymbol symbol, List<Value> arguments, Token at) {
        ImplementationSymbol self = (ImplementationSymbol) symbol.getReceiver();
        String handler = helper("antro.start." + titleOf(self), name -> {
            SemanticModel.FunctionBody body = helperBody(name, TypePiece.VOID, true, self.getUnit());
            MirFunction function = new MirFunction(name, List.of(MirType.POINTER, MirType.POINTER), MirType.POINTER, null).export();
            startFunction(body, function, false);
            Value object = function.getParameters().get(0);
            registerSupervisor(self, object);
            Value error = setUp(self, object, readMessage(symbol, function.getParameters().get(1)), null);
            registerRestartLimit(self, object);
            pool(error, TypePiece.ERROR);
            if (error != null) store(callRuntime("antro_copy", MirType.POINTER, error, int32(Kind.ERROR.ordinal())), current.errorSlot);
            finishFunction();
        });

        Value payload = newMessage(symbol, handler, arguments);
        TypeLayout layout = objectLayout(self);
        Value object = callRuntime("antro_actor_new", MirType.POINTER, new Value.TypeInfo(layout));
        Value error = callRuntime("antro_ask", MirType.POINTER, object, payload, int32(symbol.canEject() ? 1 : 0));
        callRuntime("antro_message_free", MirType.VOID, payload);
        checkPanic("antro_ask");
        return new CallResult(object, symbol.canEject() ? error : null);
    }

    /* ============================
       Traits
    ============================ */

    private List<ImplementationSymbol> implementationsOf(TraitSymbol trait) {
        return main.getImplementations().stream().filter(one -> one.findMissing(trait) == null).toList();
    }

    private String titleOf(ComplexTypeSymbol type) {
        return isPart ? type.getUniqueName() : type.getName();
    }

    /** Add a function to the program once, after the current one is done. */
    private String helper(String wanted, java.util.function.Consumer<String> build) {
        String known = helperNames.get(wanted);
        if (known != null) return known;
        String name = uniqueName(wanted);
        helperNames.put(wanted, name);
        helpers.add(() -> {
            model = main;
            isShared = true;
            build.accept(name);
            isShared = false;
        });
        return name;
    }

    /**
     * The function that finds out which implementation a value has and calls
     * its version. The compiler sees every implementation, so these are plain
     * calls that can be inlined, and not calls through a table.
     */
    private String traitDispatch(CallableTypeSymbol wanted) {
        TraitSymbol trait = (TraitSymbol) wanted.getReceiver();
        return helper("antro.trait." + titleOf(trait) + "." + wanted.getName(), name -> {
            SemanticModel.FunctionBody body = helperBody(name, wanted.getReturnType(), wanted.canEject(), main.getFunctions().get(0).unit());
            MirFunction function = new MirFunction(
                name, parameterTypesOf(wanted), returnTypeOf(wanted.getReturnType(), wanted.canEject()), null
            );
            startFunction(body, function, false);
            Value self = function.getParameters().get(0);
            List<Value> arguments = List.copyOf(function.getParameters().subList(1, function.getParameters().size()));

            forEachImplementation(trait, self, implementation -> {
                Slot slot = implementation.findPublic(wanted.getName(), ImplementationSymbol::hasPublicMethod).get(0);
                CallResult result = callMethod((CallableTypeSymbol) implementation.getCompiled().get(slot), self, arguments, false, null);
                if (result.value() != null) store(result.value(), current.resultSlot);
                if (result.error() != null) store(result.error(), current.errorSlot);
                jumpTo(current.exitBlock);
            });
            finishFunction();
        });
    }

    /** The function that finds the address of a field that a trait asks for. */
    private String traitField(TraitSymbol trait, String field) {
        return helper("antro.trait." + titleOf(trait) + ":" + field, name -> {
            MirFunction function = new MirFunction(name, List.of(MirType.POINTER), MirType.POINTER, null);
            startFunction(helperBody(name, TypePiece.STRING, false, main.getFunctions().get(0).unit()), function, false);
            Value self = function.getParameters().get(0);
            forEachImplementation(trait, self, implementation -> {
                Slot slot = implementation.findPublic(field, ImplementationSymbol::hasPublicField).get(0);
                store(fieldAddress(implementation, self, slot), current.resultSlot);
                jumpTo(current.exitBlock);
            });
            finishFunction();
        });
    }

    private void forEachImplementation(TraitSymbol trait, Value self, java.util.function.Consumer<ImplementationSymbol> build) {
        List<ImplementationSymbol> all = implementationsOf(trait);
        Value actual = all.size() < 2 ? null : load(self, MirType.POINTER);
        for (int index = 0; index < all.size(); index++) {
            if (index == all.size() - 1) {
                build.accept(all.get(index));
                return;
            }
            BasicBlock found = newBlock("trait.found");
            BasicBlock next = newBlock("trait.next");
            branch(compare(CompareOperator.EQ, actual, new Value.TypeInfo(objectLayout(all.get(index)))), found, next);
            enter(found);
            build.accept(all.get(index));
            enter(next);
        }
        terminate(new Terminator.Never()); // @HINT: without an implementation there is no value to call this with
    }

    /* ============================
       Runtime calls
    ============================ */

    /**
     * @HINT: The C functions take dynamic values by address and use 32 bits for
     * everything smaller, because C compilers disagree on how to pass those.
     */
    private CallResult emitRuntimeCall(Call call, CallableTypeSymbol symbol) {
        CallableTypeSymbol.RuntimeBinding binding = symbol.getBinding();
        List<Value> arguments = new ArrayList<>();

        if (symbol.getName().startsWith("str::") || symbol.getName().startsWith("Err::")) {
            Value target = emit(call.getCallee());
            checkNull(target, model.getType(call.getCallee()), call.getIdentifier());
            arguments.add(target);
        }
        for (int index = 0; index < symbol.getArity(); index++) {
            TypePiece type = symbol.getParameterTypes().get(index);
            Value value = emitAs(call.getArguments().get(index), type);
            arguments.add(type.isDynamic() ? spill(value) : isSmall(type) ? cast(CastOperator.ZEXT, value, MirType.I32) : value);
        }

        Value.Slot errorSlot = null;
        if (binding.fails()) {
            errorSlot = newSlot(MirType.POINTER, "failure");
            store(zero(MirType.POINTER), errorSlot);
            arguments.add(errorSlot);
        }

        if (binding.symbolName().equals("antro_empty_array")) return new CallResult(newArray(symbol.getReturnType(), arguments.get(0), false), null);
        if (binding.symbolName().equals("antro_zeros")) return new CallResult(newArray(symbol.getReturnType(), arguments.get(0), true), null);

        TypePiece result = symbol.getReturnType();
        MirType resultType = isSmall(result) ? MirType.I32 : mirType(result);
        Value value = call(binding.symbolName(), resultType, arguments, call.getIdentifier());
        if (isSmall(result)) value = cast(CastOperator.TRUNC, value, mirType(result));
        markNeverNull(value, result);

        if (!binding.fails()) {
            if (binding.panics()) checkPanic(binding.symbolName());
            return new CallResult(value, null);
        }

        Value error = load(errorSlot);
        if (symbol.canEject()) return new CallResult(value, error);

        /* @HINT: The `FATAL_` version of the function turns its error into a panic */
        BasicBlock failed = newBlock("failed");
        BasicBlock next = newBlock("next");
        branch(isNull(error), next, failed);
        enter(failed);
        callRuntime("antro_panic", MirType.VOID, error);
        jumpTo(unwindTarget());
        enter(next);
        return new CallResult(value, null);
    }

    private boolean isSmall(TypePiece type) {
        return type.is(Kind.BOOLEAN) || (type.isInteger() && type.getBits() < 32);
    }

    private Value emitArrayCall(Call call) {
        TypePiece arrayType = model.getType(call.getCallee());
        TypePiece element = arrayType.getElementType();
        MirType elementType = mirType(element);
        List<Expr> arguments = call.getArguments();
        Token name = call.getIdentifier();

        Value array = emit(call.getCallee());
        checkNull(array, arrayType, name);

        switch (name.getImage()) {
            case "push" -> {
                callRuntime("antro_arr_push", MirType.VOID, array, spill(take(emitAs(arguments.get(0), element), element)));
                checkPanic("antro_arr_push");
                return null;
            }
            case "pop" -> {
                Value.Slot last = newSlot(elementType, "last");
                callRuntime("antro_arr_pop", MirType.VOID, array, last);
                checkPanic("antro_arr_pop");
                return pool(markNeverNull(load(last), element), element);
            }
            case "length" -> {
                return callRuntime("antro_arr_length", MirType.I32, array);
            }
            case "get", "set" -> {
                Value position = emitAs(arguments.get(0), TypePiece.LONG);
                Value value = arguments.size() > 1 ? emitAs(arguments.get(1), element) : null;
                String function = value == null ? "antro_arr_at" : "antro_arr_write";
                Value address = callRuntime(function, MirType.POINTER, array, position, new Value.PlainText(position(name)));
                checkPanic(function);
                if (value == null) return share(markNeverNull(load(address, elementType), element), element);
                change(address, value, element, null, false);
                return null;
            }
            case "slice" -> {
                Value start = emitAs(arguments.get(0), TypePiece.INT);
                Value slice = callRuntime("antro_arr_slice", MirType.POINTER, array, start, emitAs(arguments.get(1), TypePiece.INT));
                checkPanic("antro_arr_slice");
                return pool(neverNull(slice), arrayType);
            }
            case "contains" -> {
                /* @HINT: Convert to the type of the elements first, and only then to a dynamic value */
                Value wanted = convert(emitAs(arguments.get(0), element), element, TypePiece.ANY);
                return cast(CastOperator.TRUNC, callRuntime("antro_arr_contains", MirType.I32, array, spill(wanted)), MirType.I1);
            }
            case "reverse" -> {
                callRuntime("antro_arr_reverse", MirType.VOID, array);
                return null;
            }
            case "sort" -> {
                callRuntime("antro_arr_sort", MirType.VOID, array);
                if (element.isDynamic()) checkPanic("antro_arr_sort");
                return null;
            }
            default -> {
                return pool(neverNull(callRuntime(
                    "antro_arr_join", MirType.POINTER, array, emitAs(arguments.get(0), TypePiece.STRING))), TypePiece.STRING);
            }
        }
    }

    private Value emitTrial(Trial trial) {
        CallResult result = emitCall(trial.getCallExpression());
        TypePiece type = model.getType(trial);
        Value.Slot slot = null;
        if (!type.is(Kind.VOID)) {
            slot = newChoice(type, "attempt");
            give(result.value(), type, slot);
        }

        BasicBlock failed = newBlock("ejected");
        BasicBlock end = newBlock("attempt.end");
        branch(isNull(result.error()), end, failed);

        enter(failed);
        Value error = emit(trial.getEjectVariable());
        Value note = trial.getPrefix() == null ? zero(MirType.POINTER) : emitAs(trial.getPrefix(), TypePiece.STRING);
        emit(new Instruction.Barrier(error));
        callRuntime("antro_eject", MirType.VOID, error, result.error(), note);

        if (trial.getUseBlock() == null) {
            assign(take(error, TypePiece.ERROR), current.errorSlot, null);
            jumpTo(current.exitBlock);
        } else {
            current.useTargets.push(new ValueTarget(slot, type, end, current.regions, current.scopes.size()));
            lowerStatements(trial.getUseBlock());
            current.useTargets.pop();
            if (!isTerminated() && slot != null && model.isValueUsed(trial)) {
                terminate(new Terminator.MissingValue(trial.getUseBlock().getToken(),
                    "this `use` block can end without giving a value of type `" + type + "`", "end it with `retn`, `panic_on` or `eject_on`"));
            }
            jumpTo(end);
        }

        enter(end);
        return slot == null ? null : readChoice(slot, type);
    }

    /* ============================
       Compound values
    ============================ */

    private Value allocate(TypeLayout layout, Value header) {
        Value object = neverNull(callRuntime("antro_alloc_block", MirType.POINTER, sizeOf(layout)));
        store(header, fieldAddress(layout, object, 0));
        return pool(object, layout.declaration().getType());
    }

    /**
     * An array with a number of zeros, or an empty one that cannot grow beyond a
     * limit. Zero or less stands for no limit.
     */
    private Value newArray(TypePiece type, Value count, boolean isFull) {
        TypePiece element = type.getElementType();
        Value isAny = compare(CompareOperator.SGT, count, int32(0));
        Value number = select(isAny, cast(CastOperator.SEXT, count, MirType.I64), int64(isFull ? 0 : -1));
        return neverNull(callRuntime("antro_arr_new", MirType.POINTER, int32(sizeOf(element)), int32(tagOf(element)), number,
            isFull ? number : int64(0)));
    }

    private int sizeOf(TypePiece element) {
        return element.isDynamic() ? 16 : element.is(Kind.BOOLEAN) ? 1
            : element.isInteger() ? element.getBits() / 8 : element.is(Kind.FLOAT) ? 4 : 8;
    }

    private Value emitArray(ArrayLiteral literal) {
        TypePiece type = model.getType(literal);
        TypePiece element = type.getElementType();
        int size = sizeOf(element);

        /* @HINT: Work out the elements first; one of them can panic */
        List<Value> values = new ArrayList<>();
        for (Expr value : literal.getElements()) values.add(emitAs(value, element));

        Value array = neverNull(callRuntime("antro_arr_new", MirType.POINTER, int32(size), int32(tagOf(element)),
            int64(type.getMaximumSize()), int64(values.size())));
        pool(array, type);
        if (values.isEmpty()) return array;

        Value data = load(fieldAddress(arrayHeader(), array, 5), MirType.POINTER);
        for (int index = 0; index < values.size(); index++) {
            Value.Temp address = current.function.newTemp(MirType.POINTER);
            emit(new Instruction.ElementAddress(address, mirType(element), data, int64(index)));
            store(take(values.get(index), element), address);
        }
        return array;
    }

    private Value emitStruct(StructLiteral literal, ComplexTypeSymbol declaration) {
        List<String> fieldNames = new ArrayList<>(declaration.getMembers().keySet());
        List<TypePiece> types = new ArrayList<>(declaration.getMembers().values());

        Value[] values = emitFields(literal.getFields(), fieldNames, types);
        TypeLayout layout = structLayout(declaration);
        Value object = allocate(layout, new Value.TypeInfo(layout));
        for (int index = 0; index < values.length; index++) store(take(values[index], types.get(index)), fieldAddress(layout, object, index + 1));
        return object;
    }

    private Value emitVariant(EnumVariant variant, List<FieldInit> fields) {
        return emitVariantOf(variant, List.of(emitFields(fields, variant.fieldNames(), variant.types())));
    }

    private Value emitVariantOf(EnumVariant variant, List<Value> values) {
        TypeLayout layout = variantLayout(variant);
        Value item = allocate(layout, new Value.TypeInfo(layout));
        long number = variant.value() != null ? variant.value() : variant.index();
        store(int64(variant.index()), fieldAddress(layout, item, 1));
        store(int64(number), fieldAddress(layout, item, 2));
        store(new Value.Text(variant.name()), fieldAddress(layout, item, 3));
        for (int index = 0; index < values.size(); index++) {
            store(take(values.get(index), variant.types().get(index)), fieldAddress(layout, item, ENUM_HEADER_FIELDS + index));
        }
        return item;
    }

    private Value[] emitFields(List<FieldInit> fields, List<String> fieldNames, List<TypePiece> types) {
        Value[] values = new Value[types.size()];
        for (int index = 0; index < fields.size(); index++) {
            FieldInit field = fields.get(index);
            int position = field.name() == null ? index : fieldNames.indexOf(field.name().getImage());
            values[position] = emitAs(field.value(), types.get(position));
        }
        for (int index = 0; index < values.length; index++) {
            if (values[index] != null) continue;
            boolean isText = types.get(index).is(Kind.STRING) && !types.get(index).canBeNull();
            values[index] = isText ? new Value.Text("") : zero(mirType(types.get(index)));
        }
        return values;
    }

    private Value emitMatch(Match match) {
        TypePiece type = model.getType(match);
        TypePiece subjectType = model.getWrittenType(match.getSubjectType());
        Value subject = emitAs(match.getSubject(), subjectType);
        Operand operand = new Operand(subject, subjectType, null);

        Value.Slot slot = type.is(Kind.VOID) ? null : newChoice(type, "match");
        BasicBlock end = newBlock("match.end");
        ValueTarget target = new ValueTarget(slot, type, end, current.regions, current.scopes.size());

        for (MatchArm arm : match.getArms()) {
            BasicBlock body = newBlock("match.item");
            BasicBlock next = newBlock("match.next");
            branch(emitPattern(arm, operand), body, next);

            enter(body);
            BasicTypeSymbol known = model.getDeclaration(arm);
            if (known != null) {
                Value.Slot place = isManaged(known.getType()) ? own(newSlot(known)) : newSlot(known);
                /* @HINT: It is the same variable under the same name, so using it after the `match` is fine */
                boolean outer = current.isQuiet;
                current.isQuiet = true;
                give(convert(subject, subjectType, known.getType()), known.getType(), place);
                current.isQuiet = outer;
                if (current.declaredInDefer != null) current.declaredInDefer.add(known);
            }

            if (arm.pattern() != null) lowerDestructuring(arm.pattern());
            if (arm.body() != null) {
                current.matchTargets.push(target);
                lowerStatements(arm.body());
                current.matchTargets.pop();
                if (!isTerminated() && model.isValueUsed(match)) {
                    terminate(new Terminator.MissingValue(arm.token(),
                        "this `match` item can end without giving a value", "add a `retn` with the value"));
                }
            } else if (slot != null) {
                give(emitAs(arm.value(), type), type, slot);
            } else {
                emit(arm.value());
            }
            jumpTo(end);
            enter(next);
        }

        /* @HINT: The type checker made sure that a `match` with a value covers everything */
        if (slot != null) terminate(new Terminator.Never()); else jumpTo(end);
        enter(end);
        return slot == null ? null : readChoice(slot, type);
    }

    private Value emitPattern(MatchArm arm, Operand subject) {
        if (arm.literal() != null) return emitEqual(subject, operand(arm.literal()), false, arm.token());
        if (arm.type() == null) return bool(true);

        TypePiece type = model.getWrittenType(arm.type());
        EnumVariant variant = model.getArmVariant(arm);
        boolean needsCheck = subject.type().canBeNull() || (subject.type().isDynamic() && !type.isDynamic());

        if (needsCheck && !(variant == null && subject.type().equals(type))) {
            Value matches = callRuntime("antro_any_is", MirType.I32,
                spill(valueAs(subject, TypePiece.ANY)), int32(tagOf(type)), nameOf(type),
                int64(variant == null ? -1 : variant.index()), int32(type.is(Kind.ARRAY) ? tagOf(type.getElementType()) : 0));
            return cast(CastOperator.TRUNC, matches, MirType.I1);
        }
        if (variant == null) return bool(true);

        Value index = load(fieldAddress(enumHeader(), subject.value(), 1), MirType.I64);
        return compare(CompareOperator.EQ, index, int64(variant.index()));
    }

    /* ============================
       Types
    ============================ */

    private MirType mirType(TypePiece type) {
        if (type.isDynamic()) return MirType.ANY;
        return switch (type.getKind()) {
            case VOID -> MirType.VOID;
            case BOOLEAN -> MirType.I1;
            case CHAR, UINT8 -> MirType.I8;
            case UINT16 -> MirType.I16;
            case INT, UINT32 -> MirType.I32;
            case LONG, UINT64, NIL -> MirType.I64;
            case FLOAT -> MirType.F32;
            case DOUBLE -> MirType.F64;
            case UNKNOWN -> throw new IllegalStateException("a type was left unknown by the type checker");
            default -> MirType.POINTER;
        };
    }

    /** The tag that tells the runtime how to copy a field, or that there is nothing to copy. */
    private int copyTagOf(TypePiece type) {
        if (type.isDynamic()) return -1;
        return switch (type.getKind()) {
            case STRING, ARRAY, STRUCT, ENUM, ERROR, FUNCTION -> tagOf(type);
            default -> TypeLayout.NO_TAG;
        };
    }

    private TypeLayout layout(Object identity, ComplexTypeSymbol declaration, List<MirType> header, List<TypePiece> types, boolean isActor) {
        List<MirType> fields = new ArrayList<>(header);
        List<Integer> tags = new ArrayList<>(Collections.nCopies(header.size(), TypeLayout.NO_TAG));
        for (TypePiece type : types) {
            fields.add(mirType(type));
            tags.add(copyTagOf(type));
        }
        return new TypeLayout(identity, declaration, List.copyOf(fields), List.copyOf(tags), isActor);
    }

    private TypeLayout structLayout(ComplexTypeSymbol declaration) {
        TypeLayout known = layouts.get(declaration);
        if (known == null) {
            known = layout(declaration, declaration, List.of(MirType.POINTER), List.copyOf(declaration.getMembers().values()), false);
            layouts.put(declaration, known);
        }
        return known;
    }

    private TypeLayout variantLayout(EnumVariant variant) {
        TypeLayout known = layouts.get(variant);
        if (known == null) {
            known = layout(variant, variant.owner(),
                List.of(MirType.POINTER, MirType.I64, MirType.I64, MirType.POINTER), variant.types(), false);
            layouts.put(variant, known);
        }
        return known;
    }

    private TypeLayout closureLayout(CallableTypeSymbol symbol) {
        return layouts.computeIfAbsent(symbol.getCaptures(), key -> {
            List<TypePiece> types = symbol.getCaptures().keySet().stream().map(BasicTypeSymbol::getType).toList();
            return layout(key, TypeLayout.FUNCTION, List.of(MirType.POINTER, MirType.POINTER), types, false);
        });
    }

    private TypeLayout objectLayout(ImplementationSymbol self) {
        TypeLayout known = layouts.get(self);
        if (known == null) {
            List<TypePiece> types = new ArrayList<>();
            for (Slot slot : self.getLayout()) types.add(slot.owner().getFields().get(slot.name()).type());
            known = layout(self, self, self.isActor() ? List.of(MirType.POINTER, MirType.POINTER) : List.of(MirType.POINTER),
                types, self.isActor());
            layouts.put(self, known);
        }
        return known;
    }

    private static final TypeLayout ENUM_HEADER = new TypeLayout("enum", null,
        List.of(MirType.POINTER, MirType.I64, MirType.I64, MirType.POINTER), Collections.nCopies(4, TypeLayout.NO_TAG), false);
    private static final TypeLayout ARRAY_HEADER = new TypeLayout("array", null,
        List.of(MirType.I64, MirType.I64, MirType.I64, MirType.I32, MirType.I32, MirType.POINTER),
        Collections.nCopies(6, TypeLayout.NO_TAG), false);

    private TypeLayout enumHeader() {
        return ENUM_HEADER;
    }

    private TypeLayout arrayHeader() {
        return ARRAY_HEADER;
    }

    /* ============================
       Instructions
    ============================ */

    private void emit(Instruction instruction) {
        if (!isTerminated()) current.block.getInstructions().add(instruction);
    }

    private Value.Temp newTemp(MirType type) {
        return current.function.newTemp(type);
    }

    private Value load(Value address, MirType type) {
        Value.Temp result = newTemp(type);
        emit(new Instruction.Load(result, address, null, false));
        return result;
    }

    private Value load(Value place) {
        return load(place, place instanceof Value.Slot slot ? slot.content() : ((Value.Global) place).content());
    }

    private void store(Value value, Value address) {
        emit(new Instruction.Store(value, address, null));
    }

    private Value binary(BinaryOperator operator, Value left, Value right) {
        Value.Temp result = newTemp(left.type());
        emit(new Instruction.Binary(result, operator, left, right));
        return result;
    }

    private Value compare(CompareOperator operator, Value left, Value right) {
        Value.Temp result = newTemp(MirType.I1);
        emit(new Instruction.Compare(result, operator, left, right));
        return result;
    }

    private Value isNull(Value pointer) {
        return compare(CompareOperator.EQ, pointer, zero(MirType.POINTER));
    }

    private Value cast(CastOperator operator, Value value, MirType type) {
        Value.Temp result = newTemp(type);
        emit(new Instruction.Cast(result, operator, value));
        return result;
    }

    private Value select(Value condition, Value left, Value right) {
        Value.Temp result = newTemp(left.type());
        emit(new Instruction.Select(result, condition, left, right));
        return result;
    }

    private Value insert(Value whole, Value part, int position) {
        Value.Temp result = newTemp(whole.type());
        emit(new Instruction.Insert(result, whole, part, position));
        return result;
    }

    private Value extract(Value pair, int position) {
        Value.Temp result = newTemp(position == 0 ? pair.type().inner() : MirType.POINTER);
        emit(new Instruction.Extract(result, pair, position));
        return result;
    }

    private Value fieldAddress(TypeLayout layout, Value base, int position) {
        Value.Temp result = newTemp(MirType.POINTER);
        emit(new Instruction.FieldAddress(result, layout, base, position));
        return result;
    }

    private Value sizeOf(TypeLayout layout) {
        Value.Temp result = newTemp(MirType.I64);
        emit(new Instruction.SizeOf(result, layout));
        return result;
    }

    private Value call(String name, MirType type, List<Value> arguments, Token at) {
        Value.Temp result = type.equals(MirType.VOID) ? null : newTemp(type);
        emit(new Instruction.Call(result, name, type, List.copyOf(arguments), at));
        return result;
    }

    private Value callRuntime(String name, MirType type, Value... arguments) {
        return call(name, type, List.of(arguments), null);
    }

    private Value neverNull(Value value) {
        current.function.getNeverNull().add(value);
        return value;
    }

    private Value markNeverNull(Value value, TypePiece type) {
        noteText(value, type);
        if (value != null && value.type() == MirType.POINTER && !type.canBeNull()) current.function.getNeverNull().add(value);
        return value;
    }

    private Value noteText(Value value, TypePiece type) {
        if (value != null && type.is(Kind.STRING)) current.function.getTexts().add(value);
        return value;
    }

    private Value zero(MirType type) {
        return new Value.Constant(type, null);
    }

    private Value bool(boolean value) {
        return new Value.Constant(MirType.I1, value ? 1L : 0L);
    }

    private Value int32(long value) {
        return new Value.Constant(MirType.I32, value);
    }

    private Value int64(long value) {
        return new Value.Constant(MirType.I64, value);
    }

    /* ============================
       Blocks and slots
    ============================ */

    private BasicBlock newBlock(String name) {
        return current.function.newBlock(name);
    }

    private void enter(BasicBlock block) {
        current.block = block;
    }

    private boolean isTerminated() {
        return current.block.getTerminator() != null;
    }

    private void terminate(Terminator terminator) {
        if (!isTerminated()) current.block.setTerminator(terminator);
    }

    private void jumpTo(BasicBlock target) {
        terminate(new Terminator.Jump(target));
    }

    private void branch(Value condition, BasicBlock then, BasicBlock otherwise) {
        if (condition instanceof Value.Constant known) {
            jumpTo(known.isZero() ? otherwise : then);
        } else {
            terminate(new Terminator.Branch(condition, then, otherwise));
        }
    }

    private Value.Slot newSlot(MirType type, String name) {
        return current.function.newSlot(type, name, null);
    }

    private Value.Slot newSlot(BasicTypeSymbol symbol) {
        Value.Slot slot = current.function.newSlot(mirType(symbol.getType()), symbol.getName(), symbol);
        places.put(symbol, slot);
        noteText(slot, symbol.getType());
        return slot;
    }

    /** Put a value in memory, for a C function that takes its address. */
    private Value spill(Value value) {
        Value.Slot slot = newSlot(value.type(), "spill");
        store(value, slot);
        return slot;
    }
}
