package com.codedev.antro.compiler.backend.codegen;

import java.nio.charset.StandardCharsets;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import com.codedev.antro.compiler.frontend.ast.rules.*;
import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.EnumVariant;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;
import com.codedev.antro.compiler.frontend.modules.CompilationUnit;
import com.codedev.antro.compiler.frontend.typing.SemanticModel;
import com.codedev.antro.compiler.frontend.typing.TypePiece;
import com.codedev.antro.compiler.frontend.typing.TypePiece.Kind;
import com.codedev.antro.compiler.frontend.typing.TypeRules;

import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacpp.IntPointer;
import org.bytedeco.javacpp.Pointer;
import org.bytedeco.javacpp.PointerPointer;
import org.bytedeco.llvm.LLVM.LLVMBasicBlockRef;
import org.bytedeco.llvm.LLVM.LLVMBuilderRef;
import org.bytedeco.llvm.LLVM.LLVMContextRef;
import org.bytedeco.llvm.LLVM.LLVMModuleRef;
import org.bytedeco.llvm.LLVM.LLVMTypeRef;
import org.bytedeco.llvm.LLVM.LLVMValueRef;

import static org.bytedeco.llvm.global.LLVM.*;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Lowers the AST to LLVM IR with the LLVM C API, verifies the module and 
 * finally dumps a ".ll" file ready for clang.
 *
 * @INFO: How Antro values look in LLVM IR:
 *   - numbers and booleans are plain LLVM values
 *   - strings, arrays, structs, enums and errors are pointers to memory that 
 *     the C runtime hands out
 *   - a dynamic value (`.any`) is a pair of a type tag and 64 bits
 *
 * @INFO: How errors travel: a function with `->> .Err` returns its value 
 * together with an error pointer, which is null when all went well. A panic is 
 * a pointer in the runtime (`antro_panicking`) that is checked after every call 
 * that can start one; when it is set, the function runs its `defer` blocks and 
 * returns.
 */
public final class LlvmIRComposer implements AutoCloseable {

    private static final int ENUM_HEADER_FIELDS = 4; // @INFO: type name, index, value, item name

    private final LLVMContextRef context;
    private final LLVMModuleRef module;
    private final LLVMBuilderRef builder;
    private final LLVMBuilderRef slotBuilder; // @INFO: only adds stack slots, at the start of a function

    private final LLVMTypeRef voidType;
    private final LLVMTypeRef i1Type;
    private final LLVMTypeRef i8Type;
    private final LLVMTypeRef i32Type;
    private final LLVMTypeRef i64Type;
    private final LLVMTypeRef doubleType;
    private final LLVMTypeRef pointerType;
    private final LLVMTypeRef anyType;

    private SemanticModel model;
    private FunctionState current;

    private final Map<CallableTypeSymbol, LLVMValueRef> functions = new IdentityHashMap<>();
    private final Map<BasicTypeSymbol, LLVMValueRef> slots = new IdentityHashMap<>();
    private final Map<ComplexTypeSymbol, LLVMTypeRef> structTypes = new IdentityHashMap<>();
    private final Map<EnumVariant, LLVMTypeRef> variantTypes = new IdentityHashMap<>();
    private final Map<ComplexTypeSymbol, LLVMValueRef> typeNames = new IdentityHashMap<>();
    private final Map<String, LLVMValueRef> strings = new HashMap<>();
    private final Map<String, LLVMValueRef> plainTexts = new HashMap<>();
    private final Map<String, LLVMTypeRef> runtimeTypes = new HashMap<>();

    /** What the code generator keeps track of while it is inside a function. */
    private static final class FunctionState {
        private final SemanticModel.FunctionBody body;
        private final LLVMValueRef function;
        private final boolean isMain;
        private LLVMValueRef resultSlot;
        private LLVMValueRef errorSlot;
        private LLVMValueRef panicSlot;
        private LLVMBasicBlockRef slotBlock;
        private LLVMBasicBlockRef exitBlock;
        private LLVMBasicBlockRef unwindBlock;

        // @INFO: Set while a `defer` block is generated: where a panic inside it goes
        private LLVMBasicBlockRef deferUnwindBlock;

        private final List<PendingDefer> defers = new ArrayList<>();
        private final Deque<LLVMBasicBlockRef> breakTargets = new ArrayDeque<>();
        private final Deque<LLVMBasicBlockRef> continueTargets = new ArrayDeque<>();
        private final Deque<ValueTarget> useTargets = new ArrayDeque<>();
        private final Deque<ValueTarget> matchTargets = new ArrayDeque<>();

        private FunctionState(SemanticModel.FunctionBody body, LLVMValueRef function, boolean isMain) {
            this.body = body;
            this.function = function;
            this.isMain = isMain;
        }
    }

    /** A `defer` block, and the flag that tells whether the program came past it. */
    private record PendingDefer(Defer statement, LLVMValueRef flag) {}

    /** Where the `retn` of a `match` item or a `use` block puts its value. The slot is null without a value. */
    private record ValueTarget(LLVMValueRef slot, TypePiece type, LLVMBasicBlockRef end) {}

    /** A value with its type. The LLVM value is null when the constant is set. */
    private record Operand(LLVMValueRef value, TypePiece type, Object constant) {}

    /** What a call gives back. The error is null when the call cannot eject one. */
    private record CallResult(LLVMValueRef value, LLVMValueRef error) {}

    /** Somewhere that a value can be read from and written to. */
    private interface Place {
        LLVMValueRef address();
    }

    public LlvmIRComposer(String moduleName) {
        this.context = LLVMContextCreate();
        this.module = LLVMModuleCreateWithNameInContext(moduleName, context);
        this.builder = LLVMCreateBuilderInContext(context);
        this.slotBuilder = LLVMCreateBuilderInContext(context);

        this.voidType = LLVMVoidTypeInContext(context);
        this.i1Type = LLVMInt1TypeInContext(context);
        this.i8Type = LLVMInt8TypeInContext(context);
        this.i32Type = LLVMInt32TypeInContext(context);
        this.i64Type = LLVMInt64TypeInContext(context);
        this.doubleType = LLVMDoubleTypeInContext(context);
        this.pointerType = LLVMPointerTypeInContext(context, 0);
        this.anyType = structOf(i64Type, i64Type);
    }

    /* ============================
       Program
    ============================ */

    /**
     * @param units every source file, a required file before those that 
     * require it. The `begin` block of the last one becomes `main`.
     *
     * @return whether there is a `begin` block, without which nothing can run.
     */
    public boolean generateFrom(List<CompilationUnit> units, SemanticModel semanticModel) {
        this.model = semanticModel;
        CompilationUnit entry = units.get(units.size() - 1);
        List<SemanticModel.FunctionBody> bodies = new ArrayList<>();

        /* @HINT: Declare every function first, so that they can call each other in any order */
        for (SemanticModel.FunctionBody body : model.getFunctions()) {
            if (body.mainBlock() != null && body.unit() != entry) continue;
            bodies.add(body);

            LLVMValueRef function = LLVMAddFunction(
                module, "antro.fn." + units.indexOf(body.unit()) + "." + body.symbol().getName(), functionType(body)
            );
            LLVMSetLinkage(function, LLVMInternalLinkage);
            functions.put(body.symbol(), function);
        }

        LLVMValueRef setUp = generateConstants(units);
        LLVMValueRef begin = null;

        for (SemanticModel.FunctionBody body : bodies) {
            generateFunction(body);
            if (body.mainBlock() != null) begin = functions.get(body.symbol());
        }
        if (begin != null) generateMain(setUp, begin);
        return begin != null;
    }

    /** Give the `const` values of the global scope their value, in order, before `begin` runs. */
    private LLVMValueRef generateConstants(List<CompilationUnit> units) {
        LLVMValueRef function = LLVMAddFunction(module, "antro.constants", functionTypeOf(voidType));
        LLVMSetLinkage(function, LLVMInternalLinkage);

        for (CompilationUnit unit : units) {
            for (Stmt definition : unit.getProgram().getDefinitions()) {
                if (!(definition instanceof VariableDeclaration declaration)) continue;
                for (Declarator declarator : declaration.getDeclarators()) {
                    BasicTypeSymbol symbol = model.getDeclaration(declarator);
                    LLVMTypeRef type = llvmType(symbol.getType());
                    LLVMValueRef global = LLVMAddGlobal(module, type, "antro.const." + symbol.getName());
                    LLVMSetLinkage(global, LLVMInternalLinkage);
                    LLVMSetInitializer(global, LLVMConstNull(type));
                    slots.put(symbol, global);
                }
            }
        }

        SemanticModel.FunctionBody nowhere = new SemanticModel.FunctionBody(
            new CallableTypeSymbol("constants", List.of(), TypePiece.VOID, false, null, null, null), null, null, units.get(0)
        );
        startFunction(nowhere, function, false);
        for (CompilationUnit unit : units) {
            for (Stmt definition : unit.getProgram().getDefinitions()) {
                if (!(definition instanceof VariableDeclaration declaration)) continue;
                for (Declarator declarator : declaration.getDeclarators()) {
                    BasicTypeSymbol symbol = model.getDeclaration(declarator);
                    store(emitAs(declarator.value(), symbol.getType()), slots.get(symbol));
                }
            }
        }
        finishFunction();
        return function;
    }

    private void generateMain(LLVMValueRef setUp, LLVMValueRef begin) {
        LLVMValueRef function = LLVMAddFunction(module, "main", functionTypeOf(i32Type, i32Type, pointerType));
        LLVMPositionBuilderAtEnd(builder, LLVMAppendBasicBlockInContext(context, function, "entry"));

        callRuntime("antro_start", voidType, LLVMGetParam(function, 0), LLVMGetParam(function, 1));
        call(functionTypeOf(voidType), setUp);

        LLVMBasicBlockRef failed = LLVMAppendBasicBlockInContext(context, function, "failed");
        LLVMBasicBlockRef run = LLVMAppendBasicBlockInContext(context, function, "run");
        LLVMValueRef panic = callRuntime("antro_take_panic", pointerType);
        LLVMBuildCondBr(builder, LLVMBuildIsNotNull(builder, panic, ""), failed, run);

        LLVMPositionBuilderAtEnd(builder, failed);
        LLVMValueRef code = callRuntime("antro_report", i32Type, panic, LLVMConstNull(pointerType));
        callRuntime("antro_stop", voidType);
        LLVMBuildRet(builder, code);

        LLVMPositionBuilderAtEnd(builder, run);
        code = call(functionTypeOf(i32Type), begin);
        callRuntime("antro_stop", voidType);
        LLVMBuildRet(builder, code);
    }

    /* ============================
       Functions
    ============================ */

    private LLVMTypeRef functionType(SemanticModel.FunctionBody body) {
        return body.mainBlock() != null ? functionTypeOf(i32Type) : functionType(body.symbol());
    }

    private LLVMTypeRef functionType(CallableTypeSymbol symbol) {
        LLVMTypeRef[] parameters = symbol.getParameterTypes().stream().map(this::llvmType).toArray(LLVMTypeRef[]::new);
        boolean isVoid = symbol.getReturnType().is(Kind.VOID);
        LLVMTypeRef result = !symbol.canEject() ? llvmType(symbol.getReturnType())
            : isVoid ? pointerType : structOf(llvmType(symbol.getReturnType()), pointerType);
        return functionTypeOf(result, parameters);
    }

    private void generateFunction(SemanticModel.FunctionBody body) {
        LLVMValueRef function = functions.get(body.symbol());
        startFunction(body, function, body.mainBlock() != null);

        if (body.function() != null) {
            List<Parameter> parameters = body.function().getParameters();
            for (int index = 0; index < parameters.size(); index++) {
                BasicTypeSymbol symbol = model.getDeclaration(parameters.get(index));
                store(LLVMGetParam(function, index), newSlot(symbol));
            }
            emitStatements(body.function().getBody());
        } else {
            emitStatements(body.mainBlock().getBody());
        }
        finishFunction();
    }

    private void startFunction(SemanticModel.FunctionBody body, LLVMValueRef function, boolean isMain) {
        current = new FunctionState(body, function, isMain);
        current.slotBlock = newBlock("slots");
        LLVMPositionBuilderAtEnd(slotBuilder, current.slotBlock);
        current.exitBlock = newBlock("exit");

        TypePiece result = body.symbol().getReturnType();
        if (!result.is(Kind.VOID)) current.resultSlot = newSlot(llvmType(result), "result");
        current.errorSlot = newSlot(pointerType, "error");
        current.panicSlot = newSlot(pointerType, "panic");

        LLVMPositionBuilderAtEnd(builder, newBlock("body"));
    }

    /**
     * Every way out of a function leads to one exit block. It runs the `defer`
     * blocks, last one first, and then returns or passes the panic on.
     */
    private void finishFunction() {
        LLVMBasicBlockRef body = LLVMGetNextBasicBlock(current.exitBlock);
        branchTo(current.exitBlock);
        LLVMPositionBuilderAtEnd(builder, current.exitBlock);

        for (int index = current.defers.size() - 1; index >= 0; index--) {
            emitPendingDefer(current.defers.get(index));
        }

        LLVMValueRef panic = load(pointerType, current.panicSlot);
        LLVMValueRef error = load(pointerType, current.errorSlot);
        TypePiece result = current.body.symbol().getReturnType();

        if (current.isMain) {
            LLVMValueRef code = callRuntime("antro_report", i32Type, panic, error);
            if (current.resultSlot != null) {
                LLVMValueRef isFine = LLVMBuildICmp(builder, LLVMIntEQ, code, int32(0), "");
                code = LLVMBuildSelect(builder, isFine, load(i32Type, current.resultSlot), code, "");
            }
            LLVMBuildRet(builder, code);
        } else {
            LLVMBasicBlockRef passOn = newBlock("panic.pass");
            LLVMBasicBlockRef leave = newBlock("leave");
            LLVMBuildCondBr(builder, LLVMBuildIsNotNull(builder, panic, ""), passOn, leave);
            LLVMPositionBuilderAtEnd(builder, passOn);
            callRuntime("antro_panic", voidType, panic);
            LLVMBuildBr(builder, leave);
            LLVMPositionBuilderAtEnd(builder, leave);

            boolean ejects = current.body.symbol().canEject();
            if (result.is(Kind.VOID)) {
                if (ejects) LLVMBuildRet(builder, error); else LLVMBuildRetVoid(builder);
            } else {
                LLVMValueRef value = load(llvmType(result), current.resultSlot);
                if (ejects) {
                    LLVMTypeRef pair = structOf(llvmType(result), pointerType);
                    value = LLVMBuildInsertValue(builder, LLVMGetUndef(pair), value, 0, "");
                    value = LLVMBuildInsertValue(builder, value, error, 1, "");
                }
                LLVMBuildRet(builder, value);
            }
        }

        if (current.unwindBlock != null) {
            LLVMPositionBuilderAtEnd(builder, current.unwindBlock);
            store(callRuntime("antro_take_panic", pointerType), current.panicSlot);
            LLVMBuildBr(builder, current.exitBlock);
        }

        LLVMBuildBr(slotBuilder, body);
        current = null;
    }

    private void emitPendingDefer(PendingDefer pending) {
        LLVMBasicBlockRef run = newBlock("defer");
        LLVMBasicBlockRef next = newBlock("defer.next");
        LLVMBasicBlockRef unwind = newBlock("defer.panic");
        LLVMBuildCondBr(builder, load(i1Type, pending.flag()), run, next);

        LLVMPositionBuilderAtEnd(builder, run);
        current.deferUnwindBlock = unwind;
        emitStatements(pending.statement().getBody());
        current.deferUnwindBlock = null;
        branchTo(next);

        /* @HINT: A panic inside a `defer` block takes the place of the one before it */
        LLVMPositionBuilderAtEnd(builder, unwind);
        store(callRuntime("antro_take_panic", pointerType), current.panicSlot);
        LLVMBuildBr(builder, next);

        LLVMPositionBuilderAtEnd(builder, next);
    }

    private LLVMBasicBlockRef unwindTarget() {
        if (current.deferUnwindBlock != null) return current.deferUnwindBlock;
        if (current.unwindBlock == null) current.unwindBlock = newBlock("unwind");
        return current.unwindBlock;
    }

    private void emitPanicCheck() {
        LLVMValueRef panicking = LLVMGetNamedGlobal(module, "antro_panicking");
        if (panicking == null || panicking.isNull()) {
            panicking = LLVMAddGlobal(module, pointerType, "antro_panicking");
        }
        LLVMBasicBlockRef next = newBlock("next");
        LLVMBuildCondBr(builder, LLVMBuildIsNotNull(builder, load(pointerType, panicking), ""), unwindTarget(), next);
        LLVMPositionBuilderAtEnd(builder, next);
    }

    /** Start a panic when the condition is true. */
    private void emitPanicWhen(LLVMValueRef condition, String message, Token at) {
        LLVMBasicBlockRef panic = newBlock("panic");
        LLVMBasicBlockRef next = newBlock("next");
        LLVMBuildCondBr(builder, condition, panic, next);
        LLVMPositionBuilderAtEnd(builder, panic);
        callRuntime("antro_panic_text", voidType, plainText(message + " (" + position(at) + ")"));
        LLVMBuildBr(builder, unwindTarget());
        LLVMPositionBuilderAtEnd(builder, next);
    }

    private String position(Token token) {
        return current.body.unit().getFileName() + ":" + token.getLineNumber();
    }

    /* ============================
       Statements
    ============================ */

    private void emitStatements(Block block) {
        for (Stmt statement : block.getStatements()) {
            if (isTerminated()) return; // @HINT: nothing can reach the rest of this block
            emitStatement(statement);
        }
    }

    private void emitStatement(Stmt statement) {
        switch (statement) {
            case Block block -> emitStatements(block);
            case VariableDeclaration declaration -> {
                for (Declarator declarator : declaration.getDeclarators()) {
                    BasicTypeSymbol symbol = model.getDeclaration(declarator);
                    if (symbol.getType() == null) {
                        continue; // @HINT: declared but never given a value, so it is never read
                    }
                    LLVMValueRef slot = newSlot(symbol);
                    if (declarator.value() != null) store(emitAs(declarator.value(), symbol.getType()), slot);
                }
            }
            case ExpressionSet set -> set.getExpressions().forEach(this::emit);
            case If branch -> emitIf(branch);
            case While loop -> {
                LLVMBasicBlockRef test = newBlock("while.test");
                LLVMBasicBlockRef body = newBlock("while.body");
                LLVMBasicBlockRef end = newBlock("while.end");
                LLVMBuildBr(builder, test);
                LLVMPositionBuilderAtEnd(builder, test);
                LLVMBuildCondBr(builder, emitAs(loop.getCondition(), TypePiece.BOOLEAN), body, end);
                emitLoopBody(loop.getBody(), body, test, end);
                LLVMPositionBuilderAtEnd(builder, end);
            }
            case DoWhile loop -> {
                LLVMBasicBlockRef body = newBlock("do.body");
                LLVMBasicBlockRef test = newBlock("do.test");
                LLVMBasicBlockRef end = newBlock("do.end");
                LLVMBuildBr(builder, body);
                emitLoopBody(loop.getBody(), body, test, end);
                LLVMPositionBuilderAtEnd(builder, test);
                LLVMBuildCondBr(builder, emitAs(loop.getCondition(), TypePiece.BOOLEAN), body, end);
                LLVMPositionBuilderAtEnd(builder, end);
            }
            case For loop -> {
                if (loop.getInitializer() != null) emitStatement(loop.getInitializer());
                LLVMBasicBlockRef test = newBlock("for.test");
                LLVMBasicBlockRef body = newBlock("for.body");
                LLVMBasicBlockRef step = newBlock("for.step");
                LLVMBasicBlockRef end = newBlock("for.end");
                LLVMBuildBr(builder, test);
                LLVMPositionBuilderAtEnd(builder, test);
                if (loop.getCondition() == null) {
                    LLVMBuildBr(builder, body);
                } else {
                    LLVMBuildCondBr(builder, emitAs(loop.getCondition(), TypePiece.BOOLEAN), body, end);
                }
                emitLoopBody(loop.getBody(), body, step, end);
                LLVMPositionBuilderAtEnd(builder, step);
                if (loop.getIncrement() != null) emit(loop.getIncrement());
                LLVMBuildBr(builder, test);
                LLVMPositionBuilderAtEnd(builder, end);
            }
            case ForIn loop -> emitForIn(loop);
            case Switch branches -> emitSwitch(branches);
            case Return result -> emitReturn(result);
            case Break stop -> LLVMBuildBr(builder, current.breakTargets.peek());
            case Continue next -> LLVMBuildBr(builder, current.continueTargets.peek());
            case PanicOn panic -> {
                callRuntime("antro_panic", voidType, emit(panic.getErrorVariable()));
                LLVMBuildBr(builder, unwindTarget());
            }
            case EjectOn eject -> {
                LLVMValueRef error = emit(eject.getErrorVariable());
                callRuntime("antro_eject", voidType, error, LLVMConstNull(pointerType), LLVMConstNull(pointerType));
                store(error, current.errorSlot);
                LLVMBuildBr(builder, current.exitBlock);
            }
            case Defer defer -> {
                LLVMValueRef flag = newSlot(i1Type, "deferred");
                store(LLVMConstInt(i1Type, 1, 0), flag);
                current.defers.add(new PendingDefer(defer, flag));
            }
            case Invariants guard -> emitStatements(guard.getBody());
            case Pause pause -> emitPause(pause);
            case Function function -> { } // @HINT: generated on its own, like every function
            case Struct struct -> { }
            case Enumeration enumeration -> { }
            default -> throw new UnsupportedOperationException(
                "code generation for " + statement.getClass().getSimpleName() + " is not supported yet"
            );
        }
    }

    private void emitIf(If branch) {
        LLVMBasicBlockRef end = newBlock("if.end");
        emitBranch(branch, end);

        for (If elseIf : branch.getElseIfBranches()) emitBranch(elseIf, end);
        if (branch.getElseBranch() != null) emitStatements(branch.getElseBranch());
        branchTo(end);
        LLVMPositionBuilderAtEnd(builder, end);
        dropIfUnreachable(end);
    }

    /** Generate one condition and its block, and continue where the condition is false. */
    private void emitBranch(If branch, LLVMBasicBlockRef end) {
        LLVMBasicBlockRef then = newBlock("if.then");
        LLVMBasicBlockRef otherwise = newBlock("if.else");
        LLVMBuildCondBr(builder, emitAs(branch.getCondition(), TypePiece.BOOLEAN), then, otherwise);
        LLVMPositionBuilderAtEnd(builder, then);
        emitStatements(branch.getIfBranch());
        branchTo(end);
        LLVMPositionBuilderAtEnd(builder, otherwise);
    }

    /** @HINT: When no path leads to a block, end it, so that the code after it is skipped too. */
    private void dropIfUnreachable(LLVMBasicBlockRef block) {
        LLVMValueRef use = LLVMBasicBlockAsValue(block);
        if (LLVMGetFirstUse(use) == null || LLVMGetFirstUse(use).isNull()) LLVMBuildUnreachable(builder);
    }

    private void emitLoopBody(Block body, LLVMBasicBlockRef start, LLVMBasicBlockRef next, LLVMBasicBlockRef end) {
        current.breakTargets.push(end);
        current.continueTargets.push(next);
        LLVMPositionBuilderAtEnd(builder, start);
        emitStatements(body);
        branchTo(next);
        current.breakTargets.pop();
        current.continueTargets.pop();
    }

    private void emitForIn(ForIn loop) {
        BasicTypeSymbol symbol = model.getDeclaration(loop);
        TypePiece itemType = symbol.getType();
        TypePiece iterable = model.getType(loop.getIterable());
        boolean isArray = iterable.is(Kind.ARRAY);

        LLVMTypeRef counterType = isArray ? i64Type : llvmType(itemType);
        LLVMValueRef counter = newSlot(counterType, "counter");
        LLVMValueRef item = newSlot(symbol);
        LLVMValueRef array = null;
        LLVMValueRef limit = null;

        if (isArray) {
            array = emit(loop.getIterable());
            emitNullCheck(array, iterable, loop.getIdentifier());
            store(LLVMConstNull(counterType), counter);
        } else if (loop.getRangeEnd() != null) {
            store(emitAs(loop.getIterable(), itemType), counter);
            limit = emitAs(loop.getRangeEnd(), itemType);
        } else {
            store(LLVMConstNull(counterType), counter);
            limit = emitAs(loop.getIterable(), itemType);
        }

        LLVMBasicBlockRef test = newBlock("each.test");
        LLVMBasicBlockRef body = newBlock("each.body");
        LLVMBasicBlockRef step = newBlock("each.step");
        LLVMBasicBlockRef end = newBlock("each.end");
        LLVMBuildBr(builder, test);

        /* @HINT: The length is read on every turn, because the body can change the array */
        LLVMPositionBuilderAtEnd(builder, test);
        LLVMValueRef position = load(counterType, counter);
        if (isArray) limit = load(i64Type, array);
        int predicate = isArray || itemType.isSigned() ? LLVMIntSLT : LLVMIntULT;
        LLVMBuildCondBr(builder, LLVMBuildICmp(builder, predicate, position, limit, ""), body, end);

        LLVMPositionBuilderAtEnd(builder, body);
        LLVMBasicBlockRef start = newBlock("each.start");
        if (isArray) {
            LLVMValueRef address = callRuntime("antro_arr_at", pointerType, array, position, plainText(position(loop.getToken())));
            store(load(llvmType(itemType), address), item);
        } else {
            store(position, item);
        }
        LLVMBuildBr(builder, start);
        emitLoopBody(loop.getBody(), start, step, end);

        LLVMPositionBuilderAtEnd(builder, step);
        store(LLVMBuildAdd(builder, load(counterType, counter), LLVMConstInt(counterType, 1, 0), ""), counter);
        LLVMBuildBr(builder, test);
        LLVMPositionBuilderAtEnd(builder, end);
    }

    private void emitSwitch(Switch branches) {
        Operand subject = operand(branches.getExpression());
        LLVMBasicBlockRef end = newBlock("switch.end");
        current.breakTargets.push(end);

        for (SwitchCase branch : branches.getCaseBranches()) {
            LLVMBasicBlockRef body = newBlock("case.body");
            for (Expr label : branch.labels()) {
                LLVMBasicBlockRef next = newBlock("case.next");
                LLVMBuildCondBr(builder, emitEqual(subject, operand(label), false, label.getAnchor()), body, next);
                LLVMPositionBuilderAtEnd(builder, next);
            }
            LLVMBasicBlockRef next = LLVMGetInsertBlock(builder);
            LLVMPositionBuilderAtEnd(builder, body);
            emitStatements(branch.body());
            branchTo(end);
            LLVMPositionBuilderAtEnd(builder, next);
        }

        if (branches.getDefaultBranch() != null) emitStatements(branches.getDefaultBranch());
        branchTo(end);
        current.breakTargets.pop();
        LLVMPositionBuilderAtEnd(builder, end);
        dropIfUnreachable(end);
    }

    private void emitReturn(Return statement) {
        switch (statement.getOwner()) {
            case FUNCTION -> {
                if (statement.getValue() != null) {
                    store(emitAs(statement.getValue(), current.body.symbol().getReturnType()), current.resultSlot);
                }
                LLVMBuildBr(builder, current.exitBlock);
            }
            case USE_BLOCK -> leaveWith(statement.getValue(), current.useTargets.peek());
            case MATCH_ARM -> leaveWith(statement.getValue(), current.matchTargets.peek());
        }
    }

    private void leaveWith(Expr value, ValueTarget target) {
        if (value != null) {
            if (target.slot() != null) store(emitAs(value, target.type()), target.slot()); else emit(value);
        }
        LLVMBuildBr(builder, target.end());
    }

    /**
     * Hold back the panic that is passing through the function. In `begin` this
     * is a recovery; anywhere else the panic goes on when the block ends, with 
     * the changes that the block made to it.
     */
    private void emitPause(Pause pause) {
        LLVMBasicBlockRef caught = newBlock("pause");
        LLVMBasicBlockRef end = newBlock("pause.end");
        LLVMValueRef panic = load(pointerType, current.panicSlot);
        LLVMBuildCondBr(builder, LLVMBuildIsNotNull(builder, panic, ""), caught, end);

        LLVMPositionBuilderAtEnd(builder, caught);
        LLVMValueRef slot = newSlot(model.getDeclaration(pause));
        store(panic, slot);
        store(LLVMConstNull(pointerType), current.panicSlot);
        emitStatements(pause.getBody());
        if (!isTerminated() && !current.isMain) store(load(pointerType, slot), current.panicSlot);
        branchTo(end);
        LLVMPositionBuilderAtEnd(builder, end);
    }

    /* ============================
       Values
    ============================ */

    private Operand operand(Expr expression) {
        Object constant = model.getConstant(expression);
        return new Operand(constant == null ? emit(expression) : null, model.getType(expression), constant);
    }

    private LLVMValueRef valueAs(Operand operand, TypePiece target) {
        if (operand.constant() == null) return convert(operand.value(), operand.type(), target);
        return constantAs(operand.constant(), operand.type(), target);
    }

    /** Generate an expression and give its value the type that the surrounding code needs. */
    private LLVMValueRef emitAs(Expr expression, TypePiece target) {
        return valueAs(operand(expression), target);
    }

    private LLVMValueRef constantAs(Object constant, TypePiece type, TypePiece target) {
        if (target.isNumeric() && TypeRules.fits(constant, target)) {
            return switch (constant) {
                case Long number -> target.isFloating()
                    ? LLVMConstReal(llvmType(target), number.doubleValue()) : LLVMConstInt(llvmType(target), number, 1);
                case Double number -> LLVMConstReal(llvmType(target), number);
                default -> LLVMConstInt(llvmType(target), ((String) constant).charAt(0), 0);
            };
        }
        LLVMValueRef value = switch (constant) {
            case Boolean bool -> LLVMConstInt(i1Type, bool ? 1 : 0, 0);
            case String text when type.is(Kind.STRING) -> string(text);
            case String text -> LLVMConstInt(llvmType(type), text.charAt(0), 0);
            case Long number when type.isFloating() -> LLVMConstReal(llvmType(type), number.doubleValue());
            case Long number -> LLVMConstInt(llvmType(type), number, 1);
            case Double number -> LLVMConstReal(llvmType(type), number);
            default -> throw new IllegalStateException("Unexpected constant: " + constant);
        };
        return convert(value, type, target);
    }

    private LLVMValueRef convert(LLVMValueRef value, TypePiece source, TypePiece target) {
        if (source.equals(target) || target.is(Kind.VOID)) return value;

        if (target.isDynamic()) {
            if (!source.isDynamic()) return box(value, source);
            if (source.is(Kind.ANY) && !target.is(Kind.ANY)) {
                int kind = target.getKind().ordinal() - Kind.ANY_NUMBER.ordinal();
                callRuntime("antro_any_require", voidType, spill(value), int32(kind));
                emitPanicCheck();
            }
            return value;
        }
        if (source.is(Kind.NIL)) return LLVMConstNull(llvmType(target));
        if (source.isDynamic()) return unbox(value, target);

        if (source.isInteger() && target.isInteger()) {
            if (source.getBits() >= target.getBits()) return LLVMBuildTrunc(builder, value, llvmType(target), "");
            return source.isSigned()
                ? LLVMBuildSExt(builder, value, llvmType(target), "") : LLVMBuildZExt(builder, value, llvmType(target), "");
        }
        if (source.isInteger() && target.isFloating()) {
            return source.isSigned()
                ? LLVMBuildSIToFP(builder, value, llvmType(target), "") : LLVMBuildUIToFP(builder, value, llvmType(target), "");
        }
        if (source.is(Kind.FLOAT) && target.is(Kind.DOUBLE)) return LLVMBuildFPExt(builder, value, doubleType, "");
        return value; // @HINT: two pointer types that only differ in whether they can be null
    }

    private LLVMValueRef box(LLVMValueRef value, TypePiece type) {
        LLVMValueRef bits;
        if (type.is(Kind.NIL)) {
            bits = LLVMConstInt(i64Type, 0, 0);
        } else if (type.isInteger() || type.is(Kind.BOOLEAN)) {
            bits = type.getBits() == 64 && type.isInteger() ? value
                : type.isSigned() ? LLVMBuildSExt(builder, value, i64Type, "") : LLVMBuildZExt(builder, value, i64Type, "");
        } else if (type.isFloating()) {
            LLVMValueRef wide = type.is(Kind.FLOAT) ? LLVMBuildFPExt(builder, value, doubleType, "") : value;
            bits = LLVMBuildBitCast(builder, wide, i64Type, "");
        } else {
            bits = LLVMBuildPtrToInt(builder, value, i64Type, "");
        }
        LLVMValueRef tag = LLVMConstInt(i64Type, tagOf(type), 0);
        LLVMValueRef pair = LLVMBuildInsertValue(builder, LLVMGetUndef(anyType), tag, 0, "");
        return LLVMBuildInsertValue(builder, pair, bits, 1, "");
    }

    /** Take a value out of a dynamic one. The program panics when it has another type. */
    private LLVMValueRef unbox(LLVMValueRef value, TypePiece target) {
        LLVMValueRef address = spill(value);
        LLVMValueRef result;

        if (target.isFloating()) {
            result = callRuntime("antro_any_to_double", doubleType, address);
            emitPanicCheck();
            return target.is(Kind.FLOAT) ? LLVMBuildFPTrunc(builder, result, llvmType(target), "") : result;
        }
        if (target.isInteger() || target.is(Kind.BOOLEAN)) {
            result = callRuntime("antro_any_to_integer", i64Type, address, int32(tagOf(target)));
            emitPanicCheck();
            return target.isInteger() && target.getBits() == 64 ? result : LLVMBuildTrunc(builder, result, llvmType(target), "");
        }
        result = callRuntime("antro_any_to_pointer", pointerType, address, int32(tagOf(target)),
            target.getDeclaration() == null ? LLVMConstNull(pointerType) : typeName(target.getDeclaration()),
            int32(target.is(Kind.ARRAY) ? tagOf(target.getElementType()) : 0), int32(target.canBeNull() ? 1 : 0));
        emitPanicCheck();
        return result;
    }

    /** @INFO: -1 stands for elements that carry their own tag */
    private int tagOf(TypePiece type) {
        return type.isDynamic() ? -1 : type.getKind().ordinal();
    }

    private LLVMValueRef asText(Operand operand) {
        if (operand.type().is(Kind.STRING) && !operand.type().canBeNull()) return valueAs(operand, TypePiece.STRING);
        return callRuntime("antro_to_str", pointerType, spill(valueAs(operand, TypePiece.ANY)));
    }

    /* ============================
       Expressions
    ============================ */

    private LLVMValueRef emit(Expr expression) {
        Object constant = model.getConstant(expression);
        if (constant != null) return constantAs(constant, model.getType(expression), model.getType(expression));

        return switch (expression) {
            case Literal literal -> LLVMConstInt(i64Type, 0, 0); // @HINT: only `null` is left; its type comes from `convert`
            case Variable variable -> {
                BasicTypeSymbol symbol = model.getVariable(variable);
                yield load(llvmType(symbol.getType()), slots.get(symbol));
            }
            case FormattedString text -> {
                LLVMValueRef result = null;
                for (Expr part : text.getParts()) {
                    LLVMValueRef next = asText(operand(part));
                    result = result == null ? next : callRuntime("antro_str_concat", pointerType, result, next);
                }
                yield result == null ? string("") : result;
            }
            case FieldAccess access -> emitFieldAccess(access);
            case Index index -> {
                EnumVariant variant = model.getVariant(index);
                if (variant != null) {
                    yield emitVariant(variant, List.of(new FieldInit(null, index.getPosition())));
                }
                yield load(llvmType(model.getType(index)), place(index).address());
            }
            case Unary unary -> emitUnary(unary);
            case Binary binary -> emitBinary(binary);
            case Assignment assignment -> emitAssignment(assignment);
            case Ternary ternary -> {
                TypePiece type = model.getType(ternary);
                LLVMValueRef slot = newSlot(llvmType(type), "choice");
                LLVMBasicBlockRef then = newBlock("then");
                LLVMBasicBlockRef otherwise = newBlock("else");
                LLVMBasicBlockRef end = newBlock("end");
                LLVMBuildCondBr(builder, emitAs(ternary.getCondition(), TypePiece.BOOLEAN), then, otherwise);
                LLVMPositionBuilderAtEnd(builder, then);
                store(emitAs(ternary.getThenValue(), type), slot);
                LLVMBuildBr(builder, end);
                LLVMPositionBuilderAtEnd(builder, otherwise);
                store(emitAs(ternary.getElseValue(), type), slot);
                LLVMBuildBr(builder, end);
                LLVMPositionBuilderAtEnd(builder, end);
                yield load(llvmType(type), slot);
            }
            case Call call -> emitCall(call).value();
            case Trial trial -> emitTrial(trial);
            case ArrayLiteral array -> emitArray(array);
            case StructLiteral literal -> {
                EnumVariant variant = model.getVariant(literal);
                yield variant != null ? emitVariant(variant, literal.getFields()) : emitStruct(literal);
            }
            case Match match -> emitMatch(match);
            default -> throw new UnsupportedOperationException(
                "code generation for " + expression.getClass().getSimpleName() + " is not supported yet"
            );
        };
    }

    private LLVMValueRef emitFieldAccess(FieldAccess access) {
        EnumVariant variant = model.getVariant(access);
        if (variant != null) return emitVariant(variant, List.of());

        BasicTypeSymbol constant = model.getVariable(access);
        if (constant != null) return load(llvmType(constant.getType()), slots.get(constant));

        TypePiece target = model.getType(access.getTarget());
        if (target.is(Kind.ERROR) || target.is(Kind.ERROR_CONTEXT)) {
            LLVMValueRef error = emit(access.getTarget());
            emitNullCheck(error, target, access.getField());
            return switch (access.getField().getImage()) {
                case "message" -> callRuntime("antro_err_message", pointerType, error);
                case "cause" -> callRuntime("antro_err_cause", pointerType, error);
                case "isEjected" -> LLVMBuildTrunc(builder, callRuntime("antro_err_is_ejected", i32Type, error), i1Type, "");
                default -> error; // @HINT: `context` is the error itself, seen as an error context
            };
        }
        return load(llvmType(model.getType(access)), place(access).address());
    }

    private void emitNullCheck(LLVMValueRef pointer, TypePiece type, Token at) {
        if (!type.canBeNull()) return;
        emitPanicWhen(LLVMBuildIsNull(builder, pointer, ""), "cannot read `" + at.getImage() + "` of null", at);
    }

    /**
     * Work out where a value is stored. Everything that the place depends on
     * runs once, here; `address()` can then be used more than once.
     */
    private Place place(Expr target) {
        if (target instanceof Variable variable) {
            LLVMValueRef slot = slots.get(model.getVariable(variable));
            return () -> slot;
        }

        if (target instanceof FieldAccess access) {
            TypePiece owner = model.getType(access.getTarget());
            LLVMValueRef object = emit(access.getTarget());
            emitNullCheck(object, owner, access.getField());
            LLVMValueRef address = memberAddress(access.getTarget(), owner, object, model.getMemberPosition(access));
            return () -> address;
        }

        Index index = (Index) target;
        TypePiece owner = model.getType(index.getTarget());
        LLVMValueRef object = emit(index.getTarget());

        if (owner.is(Kind.ENUM)) {
            LLVMValueRef address = memberAddress(index.getTarget(), owner, object, model.getMemberPosition(index));
            return () -> address;
        }

        emitNullCheck(object, owner, index.getBracket());
        LLVMValueRef position = emitAs(index.getPosition(), model.getType(index.getPosition()).is(Kind.UINT64) ? TypePiece.UINT64 : TypePiece.LONG);
        return () -> {
            LLVMValueRef address = callRuntime("antro_arr_at", pointerType, object, position, plainText(position(index.getBracket())));
            emitPanicCheck();
            return address;
        };
    }

    private LLVMValueRef memberAddress(Expr target, TypePiece owner, LLVMValueRef object, int position) {
        if (owner.is(Kind.STRUCT)) {
            return LLVMBuildStructGEP2(builder, structType(owner.getDeclaration()), object, position + 1, "");
        }
        EnumVariant variant = model.getVariable(target).getVariant();
        return LLVMBuildStructGEP2(builder, variantType(variant), object, ENUM_HEADER_FIELDS + position, "");
    }

    private LLVMValueRef emitUnary(Unary unary) {
        TypePiece type = model.getType(unary.getRight());

        switch (unary.getOperator().getType()) {
            case LOGICAL_NOT -> {
                return LLVMBuildNot(builder, emitAs(unary.getRight(), TypePiece.BOOLEAN), "");
            }
            case INCREMENT, DECREMENT -> {
                Place place = place(unary.getRight());
                LLVMValueRef address = place.address();
                LLVMValueRef before = load(llvmType(type), address);
                TokenType operator = unary.getOperator().getType() == TokenType.INCREMENT ? TokenType.PLUS : TokenType.MINUS;
                LLVMValueRef after = emitArithmetic(
                    operator, new Operand(before, type, null), new Operand(null, TypePiece.INT, 1L), type, unary.getOperator()
                );
                store(after, address);
                return unary.isPostfix() ? before : after;
            }
            case MINUS -> {
                LLVMValueRef value = emit(unary.getRight());
                if (type.isFloating()) return LLVMBuildFNeg(builder, value, "");
                if (type.isInteger()) return LLVMBuildNeg(builder, value, "");
                return emitArithmetic(TokenType.MINUS, new Operand(null, TypePiece.INT, 0L),
                    new Operand(value, type, null), type, unary.getOperator());
            }
            default -> {
                return emit(unary.getRight());
            }
        }
    }

    private LLVMValueRef emitBinary(Binary binary) {
        Token operator = binary.getOperator();

        switch (operator.getType()) {
            case LOGICAL_AND, LOGICAL_OR -> {
                boolean isAnd = operator.getType() == TokenType.LOGICAL_AND;
                LLVMValueRef slot = newSlot(i1Type, "logical");
                LLVMBasicBlockRef more = newBlock("logical.more");
                LLVMBasicBlockRef end = newBlock("logical.end");
                LLVMValueRef left = emitAs(binary.getLeft(), TypePiece.BOOLEAN);
                store(left, slot);
                LLVMBuildCondBr(builder, left, isAnd ? more : end, isAnd ? end : more);
                LLVMPositionBuilderAtEnd(builder, more);
                store(emitAs(binary.getRight(), TypePiece.BOOLEAN), slot);
                LLVMBuildBr(builder, end);
                LLVMPositionBuilderAtEnd(builder, end);
                return load(i1Type, slot);
            }
            case EQUAL, NOT_EQUAL, STRICT_EQUAL, STRICT_NOT_EQUAL -> {
                boolean isStrict = operator.getType() == TokenType.STRICT_EQUAL || operator.getType() == TokenType.STRICT_NOT_EQUAL;
                boolean isNegative = operator.getType() == TokenType.NOT_EQUAL || operator.getType() == TokenType.STRICT_NOT_EQUAL;
                Operand left = operand(binary.getLeft());
                LLVMValueRef equal = emitEqual(left, operand(binary.getRight()), isStrict, operator);
                return isNegative ? LLVMBuildNot(builder, equal, "") : equal;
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

    private LLVMValueRef emitEqual(Operand left, Operand right, boolean isStrict, Token at) {
        TypePiece leftType = left.type(), rightType = right.type();

        if (!leftType.isDynamic() && !rightType.isDynamic()) {
            boolean mixesTypes = !leftType.isSameApartFromNull(rightType) && left.constant() == null && right.constant() == null
                && !leftType.is(Kind.NIL) && !rightType.is(Kind.NIL);
            if (isStrict && mixesTypes) return LLVMConstInt(i1Type, 0, 0);

            if (leftType.is(Kind.BOOLEAN) && rightType.is(Kind.BOOLEAN)) {
                return LLVMBuildICmp(builder, LLVMIntEQ, valueAs(left, leftType), valueAs(right, rightType), "");
            }
            if (leftType.is(Kind.ENUM) && rightType.isInteger()) return emitEqual(enumValue(left, at), right, false, at);
            if (rightType.is(Kind.ENUM) && leftType.isInteger()) return emitEqual(left, enumValue(right, at), false, at);

            TypePiece common = TypeRules.commonNumber(leftType, left.constant(), rightType, right.constant());
            if (common == null && left.constant() instanceof String && rightType.isNumeric()) common = rightType;
            if (common == null && right.constant() instanceof String && leftType.isNumeric()) common = leftType;
            if (common != null) {
                LLVMValueRef a = valueAs(left, common), b = valueAs(right, common);
                return common.isFloating()
                    ? LLVMBuildFCmp(builder, LLVMRealOEQ, a, b, "") : LLVMBuildICmp(builder, LLVMIntEQ, a, b, "");
            }
        }

        LLVMValueRef equal = callRuntime("antro_any_equal", i32Type,
            spill(valueAs(left, TypePiece.ANY)), spill(valueAs(right, TypePiece.ANY)), int32(isStrict ? 1 : 0));
        return LLVMBuildTrunc(builder, equal, i1Type, "");
    }

    private Operand enumValue(Operand item, Token at) {
        emitNullCheck(item.value(), item.type(), at);
        LLVMTypeRef header = structOf(pointerType, i64Type, i64Type, pointerType);
        LLVMValueRef address = LLVMBuildStructGEP2(builder, header, item.value(), 2, "");
        return new Operand(load(i64Type, address), TypePiece.LONG, null);
    }

    private LLVMValueRef emitCompare(TokenType operator, Operand left, Operand right) {
        int order = switch (operator) {
            case LESS -> 0;
            case LESS_EQUAL -> 1;
            case GREATER -> 2;
            default -> 3;
        };

        TypePiece common = TypeRules.commonNumber(left.type(), left.constant(), right.type(), right.constant());
        if (common != null) {
            LLVMValueRef a = valueAs(left, common), b = valueAs(right, common);
            if (common.isFloating()) {
                int[] predicates = { LLVMRealOLT, LLVMRealOLE, LLVMRealOGT, LLVMRealOGE };
                return LLVMBuildFCmp(builder, predicates[order], a, b, "");
            }
            int[] signed = { LLVMIntSLT, LLVMIntSLE, LLVMIntSGT, LLVMIntSGE };
            int[] unsigned = { LLVMIntULT, LLVMIntULE, LLVMIntUGT, LLVMIntUGE };
            return LLVMBuildICmp(builder, common.isSigned() ? signed[order] : unsigned[order], a, b, "");
        }

        LLVMValueRef result = callRuntime("antro_any_compare", i32Type,
            spill(valueAs(left, TypePiece.ANY)), spill(valueAs(right, TypePiece.ANY)), int32(order));
        emitPanicCheck();
        return LLVMBuildTrunc(builder, result, i1Type, "");
    }

    /**
     * @param type the type that the type checker gave to the result.
     */
    private LLVMValueRef emitArithmetic(TokenType operator, Operand left, Operand right, TypePiece type, Token at) {
        if (type.is(Kind.STRING)) {
            LLVMValueRef start = asText(left);
            return callRuntime("antro_str_concat", pointerType, start, asText(right));
        }

        if (type.isDynamic()) {
            LLVMValueRef result = newSlot(anyType, "result");
            callRuntime("antro_any_binary", voidType, result,
                spill(valueAs(left, TypePiece.ANY)), spill(valueAs(right, TypePiece.ANY)), int32(operatorCode(operator)));
            emitPanicCheck();
            return load(anyType, result);
        }

        LLVMValueRef a = valueAs(left, type), b = valueAs(right, type);
        if (type.isFloating()) {
            return switch (operator) {
                case PLUS -> LLVMBuildFAdd(builder, a, b, "");
                case MINUS -> LLVMBuildFSub(builder, a, b, "");
                case STAR -> LLVMBuildFMul(builder, a, b, "");
                case SLASH -> LLVMBuildFDiv(builder, a, b, "");
                default -> LLVMBuildFRem(builder, a, b, "");
            };
        }

        /* @HINT: Whole numbers wrap around when they get too large, so there is no `nsw` or `nuw` here */
        return switch (operator) {
            case PLUS -> LLVMBuildAdd(builder, a, b, "");
            case MINUS -> LLVMBuildSub(builder, a, b, "");
            case STAR -> LLVMBuildMul(builder, a, b, "");
            case SLASH, MODULO -> emitDivision(operator == TokenType.SLASH, a, b, type, right.constant() != null, at);
            case BIT_AND -> LLVMBuildAnd(builder, a, b, "");
            case BIT_OR -> LLVMBuildOr(builder, a, b, "");
            default -> {
                /* @HINT: Shifting by the full width or more is undefined, so only the low bits count */
                LLVMValueRef amount = LLVMBuildAnd(builder, b, LLVMConstInt(llvmType(type), type.getBits() - 1, 0), "");
                yield operator == TokenType.SHIFT_LEFT ? LLVMBuildShl(builder, a, amount, "")
                    : type.isSigned() ? LLVMBuildAShr(builder, a, amount, "") : LLVMBuildLShr(builder, a, amount, "");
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

    private LLVMValueRef emitDivision(boolean isQuotient, LLVMValueRef a, LLVMValueRef b, TypePiece type, boolean isConstant, Token at) {
        LLVMTypeRef llvmType = llvmType(type);
        if (!isConstant) {
            emitPanicWhen(LLVMBuildICmp(builder, LLVMIntEQ, b, LLVMConstNull(llvmType), ""), "division by zero", at);
        }
        if (!type.isSigned()) {
            return isQuotient ? LLVMBuildUDiv(builder, a, b, "") : LLVMBuildURem(builder, a, b, "");
        }

        /* @HINT: The lowest number divided by -1 does not fit and stops the processor, so do -1 by hand */
        LLVMValueRef isMinusOne = LLVMBuildICmp(builder, LLVMIntEQ, b, LLVMConstAllOnes(llvmType), "");
        LLVMValueRef safe = LLVMBuildSelect(builder, isMinusOne, LLVMConstInt(llvmType, 1, 0), b, "");
        return isQuotient
            ? LLVMBuildSelect(builder, isMinusOne, LLVMBuildNeg(builder, a, ""), LLVMBuildSDiv(builder, a, safe, ""), "")
            : LLVMBuildSRem(builder, a, safe, "");
    }

    private LLVMValueRef emitAssignment(Assignment assignment) {
        TypePiece type = model.getType(assignment.getLeft());
        TokenType operator = switch (assignment.getOperator().getType()) {
            case PLUS_ASSIGN -> TokenType.PLUS;
            case MINUS_ASSIGN -> TokenType.MINUS;
            case STAR_ASSIGN -> TokenType.STAR;
            case SLASH_ASSIGN -> TokenType.SLASH;
            case MOD_ASSIGN -> TokenType.MODULO;
            default -> null;
        };

        if (operator == null) {
            /* @HINT: The value comes first, because working it out can move the elements of an array */
            LLVMValueRef value = emitAs(assignment.getRight(), type);
            store(value, place(assignment.getLeft()).address());
            return value;
        }

        Place place = place(assignment.getLeft());
        Operand before = new Operand(load(llvmType(type), place.address()), type, null);
        LLVMValueRef value = emitArithmetic(operator, before, operand(assignment.getRight()), type, assignment.getOperator());
        store(value, place.address());
        return value;
    }

    /* ============================
       Calls
    ============================ */

    private CallResult emitCall(Call call) {
        CallableTypeSymbol symbol = model.getCall(call);
        CallableTypeSymbol.RuntimeBinding binding = symbol.getBinding();

        if (binding != null && binding.symbolName().equals("array")) return new CallResult(emitArrayCall(call, symbol), null);
        if (binding != null) return emitRuntimeCall(call, symbol);

        LLVMValueRef[] arguments = new LLVMValueRef[symbol.getArity()];
        for (int index = 0; index < arguments.length; index++) {
            arguments[index] = emitAs(call.getArguments().get(index), symbol.getParameterTypes().get(index));
        }
        LLVMValueRef result = call(functionType(symbol), functions.get(symbol), arguments);
        emitPanicCheck();

        if (!symbol.canEject()) return new CallResult(result, null);
        if (symbol.getReturnType().is(Kind.VOID)) return new CallResult(null, result);
        return new CallResult(
            LLVMBuildExtractValue(builder, result, 0, ""), LLVMBuildExtractValue(builder, result, 1, "")
        );
    }

    /**
     * @HINT: The C functions take dynamic values by address and use 32 bits for
     * everything smaller, because C compilers disagree on how to pass those.
     */
    private CallResult emitRuntimeCall(Call call, CallableTypeSymbol symbol) {
        CallableTypeSymbol.RuntimeBinding binding = symbol.getBinding();
        List<LLVMValueRef> arguments = new ArrayList<>();

        if (symbol.getName().startsWith("str::") || symbol.getName().startsWith("Err::")) {
            LLVMValueRef target = emit(call.getCallee());
            emitNullCheck(target, model.getType(call.getCallee()), call.getIdentifier());
            arguments.add(target);
        }
        for (int index = 0; index < symbol.getArity(); index++) {
            TypePiece type = symbol.getParameterTypes().get(index);
            LLVMValueRef value = emitAs(call.getArguments().get(index), type);
            arguments.add(type.isDynamic() ? spill(value) : isSmall(type) ? LLVMBuildZExt(builder, value, i32Type, "") : value);
        }

        LLVMValueRef errorSlot = null;
        if (binding.fails()) {
            errorSlot = newSlot(pointerType, "failure");
            store(LLVMConstNull(pointerType), errorSlot);
            arguments.add(errorSlot);
        }

        TypePiece result = symbol.getReturnType();
        LLVMTypeRef resultType = isSmall(result) ? i32Type : llvmType(result);
        LLVMValueRef value = callRuntime(binding.symbolName(), resultType, arguments.toArray(new LLVMValueRef[0]));
        if (isSmall(result)) value = LLVMBuildTrunc(builder, value, llvmType(result), "");

        if (!binding.fails()) {
            if (binding.panics()) emitPanicCheck();
            return new CallResult(value, null);
        }

        LLVMValueRef error = load(pointerType, errorSlot);
        if (symbol.canEject()) return new CallResult(value, error);

        /* @HINT: The `FATAL_` version of the function turns its error into a panic */
        LLVMBasicBlockRef failed = newBlock("failed");
        LLVMBasicBlockRef next = newBlock("next");
        LLVMBuildCondBr(builder, LLVMBuildIsNotNull(builder, error, ""), failed, next);
        LLVMPositionBuilderAtEnd(builder, failed);
        callRuntime("antro_panic", voidType, error);
        LLVMBuildBr(builder, unwindTarget());
        LLVMPositionBuilderAtEnd(builder, next);
        return new CallResult(value, null);
    }

    private boolean isSmall(TypePiece type) {
        return type.is(Kind.BOOLEAN) || (type.isInteger() && type.getBits() < 32);
    }

    private LLVMValueRef emitArrayCall(Call call, CallableTypeSymbol symbol) {
        TypePiece arrayType = model.getType(call.getCallee());
        TypePiece element = arrayType.getElementType();
        LLVMTypeRef elementType = llvmType(element);
        List<Expr> arguments = call.getArguments();
        Token name = call.getIdentifier();

        LLVMValueRef array = emit(call.getCallee());
        emitNullCheck(array, arrayType, name);

        switch (name.getImage()) {
            case "push" -> {
                callRuntime("antro_arr_push", voidType, array, spill(emitAs(arguments.get(0), element)));
                emitPanicCheck();
                return null;
            }
            case "pop" -> {
                LLVMValueRef address = callRuntime("antro_arr_pop", pointerType, array);
                emitPanicCheck();
                return load(elementType, address);
            }
            case "length" -> {
                return callRuntime("antro_arr_length", i32Type, array);
            }
            case "get", "set" -> {
                LLVMValueRef position = emitAs(arguments.get(0), TypePiece.LONG);
                LLVMValueRef value = arguments.size() > 1 ? emitAs(arguments.get(1), element) : null;
                LLVMValueRef address = callRuntime("antro_arr_at", pointerType, array, position, plainText(position(name)));
                emitPanicCheck();
                if (value == null) return load(elementType, address);
                store(value, address);
                return null;
            }
            case "slice" -> {
                LLVMValueRef start = emitAs(arguments.get(0), TypePiece.INT);
                LLVMValueRef slice = callRuntime("antro_arr_slice", pointerType, array, start, emitAs(arguments.get(1), TypePiece.INT));
                emitPanicCheck();
                return slice;
            }
            case "contains" -> {
                /* @HINT: Convert to the type of the elements first, and only then to a dynamic value */
                LLVMValueRef wanted = convert(emitAs(arguments.get(0), element), element, TypePiece.ANY);
                return LLVMBuildTrunc(builder, callRuntime("antro_arr_contains", i32Type, array, spill(wanted)), i1Type, "");
            }
            case "reverse" -> {
                callRuntime("antro_arr_reverse", voidType, array);
                return null;
            }
            case "sort" -> {
                callRuntime("antro_arr_sort", voidType, array);
                if (element.isDynamic()) emitPanicCheck();
                return null;
            }
            default -> {
                return callRuntime("antro_arr_join", pointerType, array, emitAs(arguments.get(0), TypePiece.STRING));
            }
        }
    }

    private LLVMValueRef emitTrial(Trial trial) {
        CallResult result = emitCall(trial.getCallExpression());
        TypePiece type = model.getType(trial);
        LLVMValueRef slot = null;
        if (!type.is(Kind.VOID)) {
            slot = newSlot(llvmType(type), "attempt");
            store(result.value(), slot);
        }

        LLVMBasicBlockRef failed = newBlock("ejected");
        LLVMBasicBlockRef end = newBlock("attempt.end");
        LLVMBuildCondBr(builder, LLVMBuildIsNotNull(builder, result.error(), ""), failed, end);

        LLVMPositionBuilderAtEnd(builder, failed);
        LLVMValueRef error = emit(trial.getEjectVariable());
        LLVMValueRef note = trial.getPrefix() == null ? LLVMConstNull(pointerType) : emitAs(trial.getPrefix(), TypePiece.STRING);
        callRuntime("antro_eject", voidType, error, result.error(), note);

        if (trial.getUseBlock() == null) {
            store(error, current.errorSlot);
            LLVMBuildBr(builder, current.exitBlock);
        } else {
            current.useTargets.push(new ValueTarget(slot, type, end));
            emitStatements(trial.getUseBlock());
            current.useTargets.pop();
            branchTo(end);
        }

        LLVMPositionBuilderAtEnd(builder, end);
        return slot == null ? null : load(llvmType(type), slot);
    }

    /* ============================
       Compound values
    ============================ */

    private LLVMValueRef emitArray(ArrayLiteral literal) {
        TypePiece type = model.getType(literal);
        TypePiece element = type.getElementType();
        int size = element.isDynamic() ? 16 : element.is(Kind.BOOLEAN) ? 1
            : element.isInteger() ? element.getBits() / 8 : element.is(Kind.FLOAT) ? 4 : 8;

        /* @HINT: Work out the elements first; one of them can panic */
        List<LLVMValueRef> values = new ArrayList<>();
        for (Expr value : literal.getElements()) values.add(emitAs(value, element));

        LLVMValueRef array = callRuntime("antro_arr_new", pointerType, int32(size), int32(tagOf(element)),
            LLVMConstInt(i64Type, type.getMaximumSize(), 1), LLVMConstInt(i64Type, values.size(), 0));
        if (values.isEmpty()) return array;

        LLVMTypeRef header = structOf(i64Type, i64Type, i64Type, i32Type, i32Type, pointerType);
        LLVMValueRef data = load(pointerType, LLVMBuildStructGEP2(builder, header, array, 5, ""));
        for (int index = 0; index < values.size(); index++) {
            LLVMValueRef[] position = { LLVMConstInt(i64Type, index, 0) };
            store(values.get(index), LLVMBuildInBoundsGEP2(builder, llvmType(element), data, new PointerPointer<>(position), 1, ""));
        }
        return array;
    }

    private LLVMValueRef emitStruct(StructLiteral literal) {
        ComplexTypeSymbol declaration = model.getType(literal).getDeclaration();
        List<String> names = new ArrayList<>(declaration.getMembers().keySet());
        List<TypePiece> types = new ArrayList<>(declaration.getMembers().values());

        LLVMValueRef[] values = emitFields(literal.getFields(), names, types);
        LLVMTypeRef type = structType(declaration);
        LLVMValueRef object = callRuntime("antro_alloc", pointerType, LLVMSizeOf(type));
        store(typeName(declaration), LLVMBuildStructGEP2(builder, type, object, 0, ""));
        for (int index = 0; index < values.length; index++) {
            store(values[index], LLVMBuildStructGEP2(builder, type, object, index + 1, ""));
        }
        return object;
    }

    private LLVMValueRef emitVariant(EnumVariant variant, List<FieldInit> fields) {
        LLVMValueRef[] values = emitFields(fields, variant.fieldNames(), variant.types());
        LLVMTypeRef type = variantType(variant);
        LLVMValueRef item = callRuntime("antro_alloc", pointerType, LLVMSizeOf(type));

        long number = variant.value() != null ? variant.value() : variant.index();
        store(typeName(variant.owner()), LLVMBuildStructGEP2(builder, type, item, 0, ""));
        store(LLVMConstInt(i64Type, variant.index(), 0), LLVMBuildStructGEP2(builder, type, item, 1, ""));
        store(LLVMConstInt(i64Type, number, 1), LLVMBuildStructGEP2(builder, type, item, 2, ""));
        store(string(variant.name()), LLVMBuildStructGEP2(builder, type, item, 3, ""));
        for (int index = 0; index < values.length; index++) {
            store(values[index], LLVMBuildStructGEP2(builder, type, item, ENUM_HEADER_FIELDS + index, ""));
        }
        return item;
    }

    private LLVMValueRef[] emitFields(List<FieldInit> fields, List<String> names, List<TypePiece> types) {
        LLVMValueRef[] values = new LLVMValueRef[types.size()];
        for (int index = 0; index < fields.size(); index++) {
            FieldInit field = fields.get(index);
            int position = field.name() == null ? index : names.indexOf(field.name().getImage());
            values[position] = emitAs(field.value(), types.get(position));
        }
        for (int index = 0; index < values.length; index++) {
            if (values[index] != null) continue;
            boolean isText = types.get(index).is(Kind.STRING) && !types.get(index).canBeNull();
            values[index] = isText ? string("") : LLVMConstNull(llvmType(types.get(index)));
        }
        return values;
    }

    private LLVMValueRef emitMatch(Match match) {
        TypePiece type = model.getType(match);
        TypePiece subjectType = model.getWrittenType(match.getSubjectType());
        LLVMValueRef subject = emitAs(match.getSubject(), subjectType);
        Operand operand = new Operand(subject, subjectType, null);

        LLVMValueRef slot = type.is(Kind.VOID) ? null : newSlot(llvmType(type), "match");
        LLVMBasicBlockRef end = newBlock("match.end");
        ValueTarget target = new ValueTarget(slot, type, end);

        for (MatchArm arm : match.getArms()) {
            LLVMBasicBlockRef body = newBlock("match.item");
            LLVMBasicBlockRef next = newBlock("match.next");
            LLVMValueRef matches = emitPattern(arm, operand);
            LLVMBuildCondBr(builder, matches, body, next);

            LLVMPositionBuilderAtEnd(builder, body);
            BasicTypeSymbol known = model.getDeclaration(arm);
            if (known != null) store(convert(subject, subjectType, known.getType()), newSlot(known));

            if (arm.body() != null) {
                current.matchTargets.push(target);
                emitStatements(arm.body());
                current.matchTargets.pop();
            } else if (slot != null) {
                store(emitAs(arm.value(), type), slot);
            } else {
                emit(arm.value());
            }
            branchTo(end);
            LLVMPositionBuilderAtEnd(builder, next);
        }

        /* @HINT: The type checker made sure that a `match` with a value covers everything */
        if (slot != null) LLVMBuildUnreachable(builder); else LLVMBuildBr(builder, end);
        LLVMPositionBuilderAtEnd(builder, end);
        if (slot != null) dropIfUnreachable(end);
        if (slot != null && isTerminated()) {
            /* @HINT: Every item left the function; go on in a block that never runs */
            LLVMPositionBuilderAtEnd(builder, newBlock("never"));
        }
        return slot == null ? null : load(llvmType(type), slot);
    }

    private LLVMValueRef emitPattern(MatchArm arm, Operand subject) {
        LLVMValueRef always = LLVMConstInt(i1Type, 1, 0);
        if (arm.literal() != null) return emitEqual(subject, operand(arm.literal()), false, arm.token());
        if (arm.type() == null) return always;

        TypePiece type = model.getWrittenType(arm.type());
        EnumVariant variant = model.getArmVariant(arm);
        boolean needsCheck = subject.type().canBeNull() || (subject.type().isDynamic() && !type.isDynamic());

        if (needsCheck && !(variant == null && subject.type().equals(type))) {
            LLVMValueRef matches = callRuntime("antro_any_is", i32Type,
                spill(valueAs(subject, TypePiece.ANY)), int32(tagOf(type)),
                type.getDeclaration() == null ? LLVMConstNull(pointerType) : typeName(type.getDeclaration()),
                LLVMConstInt(i64Type, variant == null ? -1 : variant.index(), 1),
                int32(type.is(Kind.ARRAY) ? tagOf(type.getElementType()) : 0));
            return LLVMBuildTrunc(builder, matches, i1Type, "");
        }
        if (variant == null) return always;

        LLVMTypeRef header = structOf(pointerType, i64Type, i64Type, pointerType);
        LLVMValueRef index = load(i64Type, LLVMBuildStructGEP2(builder, header, subject.value(), 1, ""));
        return LLVMBuildICmp(builder, LLVMIntEQ, index, LLVMConstInt(i64Type, variant.index(), 0), "");
    }

    /* ============================
       LLVM helpers
    ============================ */

    private LLVMTypeRef llvmType(TypePiece type) {
        if (type.isDynamic()) return anyType;
        return switch (type.getKind()) {
            case VOID -> voidType;
            case BOOLEAN -> i1Type;
            case CHAR, UINT8 -> i8Type;
            case UINT16 -> LLVMInt16TypeInContext(context);
            case INT, UINT32 -> i32Type;
            case LONG, UINT64, NIL -> i64Type;
            case FLOAT -> LLVMFloatTypeInContext(context);
            case DOUBLE -> doubleType;
            case UNKNOWN -> throw new IllegalStateException("a type was left unknown by the type checker");
            default -> pointerType;
        };
    }

    private LLVMTypeRef structOf(LLVMTypeRef... fields) {
        return LLVMStructTypeInContext(context, new PointerPointer<>(fields), fields.length, 0);
    }

    private LLVMTypeRef functionTypeOf(LLVMTypeRef result, LLVMTypeRef... parameters) {
        return parameters.length == 0
            ? LLVMFunctionType(result, (PointerPointer<?>) null, 0, 0)
            : LLVMFunctionType(result, new PointerPointer<>(parameters), parameters.length, 0);
    }

    private LLVMTypeRef structType(ComplexTypeSymbol declaration) {
        return structTypes.computeIfAbsent(declaration, key -> {
            List<LLVMTypeRef> fields = new ArrayList<>(List.of(pointerType));
            for (TypePiece field : key.getMembers().values()) fields.add(llvmType(field));
            return structOf(fields.toArray(new LLVMTypeRef[0]));
        });
    }

    private LLVMTypeRef variantType(EnumVariant variant) {
        return variantTypes.computeIfAbsent(variant, key -> {
            List<LLVMTypeRef> fields = new ArrayList<>(List.of(pointerType, i64Type, i64Type, pointerType));
            for (TypePiece field : key.types()) fields.add(llvmType(field));
            return structOf(fields.toArray(new LLVMTypeRef[0]));
        });
    }

    private LLVMValueRef call(LLVMTypeRef type, LLVMValueRef function, LLVMValueRef... arguments) {
        return arguments.length == 0
            ? LLVMBuildCall2(builder, type, function, (PointerPointer<?>) null, 0, "")
            : LLVMBuildCall2(builder, type, function, new PointerPointer<>(arguments), arguments.length, "");
    }

    private LLVMValueRef callRuntime(String name, LLVMTypeRef result, LLVMValueRef... arguments) {
        LLVMValueRef function = LLVMGetNamedFunction(module, name);
        if (function == null || function.isNull()) {
            LLVMTypeRef[] parameters = new LLVMTypeRef[arguments.length];
            for (int index = 0; index < arguments.length; index++) parameters[index] = LLVMTypeOf(arguments[index]);
            LLVMTypeRef type = functionTypeOf(result, parameters);
            runtimeTypes.put(name, type);
            function = LLVMAddFunction(module, name, type);
        }
        return call(runtimeTypes.get(name), function, arguments);
    }

    private LLVMValueRef int32(long value) {
        return LLVMConstInt(i32Type, value, 1);
    }

    private LLVMValueRef load(LLVMTypeRef type, LLVMValueRef address) {
        return LLVMBuildLoad2(builder, type, address, "");
    }

    private void store(LLVMValueRef value, LLVMValueRef address) {
        LLVMBuildStore(builder, value, address);
    }

    private LLVMBasicBlockRef newBlock(String name) {
        return LLVMAppendBasicBlockInContext(context, current.function, name);
    }

    private boolean isTerminated() {
        LLVMValueRef terminator = LLVMGetBasicBlockTerminator(LLVMGetInsertBlock(builder));
        return terminator != null && !terminator.isNull();
    }

    private void branchTo(LLVMBasicBlockRef target) {
        if (!isTerminated()) LLVMBuildBr(builder, target);
    }

    /** @HINT: Slots live in the first block, so that a loop does not use more stack on every turn. */
    private LLVMValueRef newSlot(LLVMTypeRef type, String name) {
        LLVMValueRef slot = LLVMBuildAlloca(slotBuilder, type, name);
        LLVMBuildStore(slotBuilder, LLVMConstNull(type), slot);
        return slot;
    }

    private LLVMValueRef newSlot(BasicTypeSymbol symbol) {
        LLVMValueRef slot = newSlot(llvmType(symbol.getType()), symbol.getName());
        slots.put(symbol, slot);
        return slot;
    }

    /** Put a value in memory, for a C function that takes its address. */
    private LLVMValueRef spill(LLVMValueRef value) {
        LLVMValueRef slot = newSlot(LLVMTypeOf(value), "spill");
        store(value, slot);
        return slot;
    }

    private LLVMValueRef newString(String text, String name) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        LLVMValueRef[] fields = {
            LLVMConstInt(i64Type, bytes.length, 0),
            LLVMConstStringInContext2(context, new BytePointer(bytes), bytes.length, 0)
        };
        LLVMValueRef value = LLVMConstStructInContext(context, new PointerPointer<>(fields), fields.length, 0);
        LLVMValueRef global = LLVMAddGlobal(module, LLVMTypeOf(value), name);
        LLVMSetInitializer(global, value);
        LLVMSetGlobalConstant(global, 1);
        LLVMSetLinkage(global, LLVMPrivateLinkage);
        return global;
    }

    private LLVMValueRef string(String text) {
        return strings.computeIfAbsent(text, key -> newString(key, "text"));
    }

    /** @HINT: The address of this string is what identifies the type at runtime, so it is never shared. */
    private LLVMValueRef typeName(ComplexTypeSymbol declaration) {
        return typeNames.computeIfAbsent(declaration, key -> newString(key.getName(), "type." + key.getName()));
    }

    /** A C string, for messages. */
    private LLVMValueRef plainText(String text) {
        return plainTexts.computeIfAbsent(text, key -> {
            byte[] bytes = key.getBytes(StandardCharsets.UTF_8);
            LLVMValueRef value = LLVMConstStringInContext2(context, new BytePointer(bytes), bytes.length, 0);
            LLVMValueRef global = LLVMAddGlobal(module, LLVMTypeOf(value), "where");
            LLVMSetInitializer(global, value);
            LLVMSetGlobalConstant(global, 1);
            LLVMSetLinkage(global, LLVMPrivateLinkage);
            return global;
        });
    }

    /* ============================
       Output
    ============================ */

    /** The major version of the LLVM library that writes the IR. */
    public static int getLlvmVersion() {
        IntPointer major = new IntPointer(1), minor = new IntPointer(1), patch = new IntPointer(1);
        LLVMGetVersion(major, minor, patch);
        return major.get();
    }

    /**
     * Check the module and write it to a file as text.
     *
     * @throws IllegalStateException when LLVM finds the IR to be invalid, which
     * is always a mistake in this class and never in the source program.
     */
    public void verifyAndEmitIR(String outputFilePath) {
        BytePointer error = new BytePointer((Pointer) null);
        if (LLVMVerifyModule(module, LLVMReturnStatusAction, error) != 0) {
            String message = error.getString();
            LLVMDisposeMessage(error);
            throw new IllegalStateException("LLVM module verification failed: " + message);
        }
        LLVMDisposeMessage(error);

        BytePointer fileError = new BytePointer((Pointer) null);
        if (LLVMPrintModuleToFile(module, outputFilePath, fileError) != 0) {
            String message = fileError.getString();
            LLVMDisposeMessage(fileError);
            throw new IllegalStateException("Failed to write the IR file: " + message);
        }
    }

    @Override
    public void close() {
        LLVMDisposeBuilder(slotBuilder);
        LLVMDisposeBuilder(builder);
        LLVMDisposeModule(module);
        LLVMContextDispose(context);
    }
}
