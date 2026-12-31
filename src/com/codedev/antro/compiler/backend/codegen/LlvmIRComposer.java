package com.codedev.antro.compiler.backend.codegen;

import java.nio.charset.StandardCharsets;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ImplementationSymbol;
import com.codedev.antro.compiler.middle.mir.BasicBlock;
import com.codedev.antro.compiler.middle.mir.Instruction;
import com.codedev.antro.compiler.middle.mir.MirFunction;
import com.codedev.antro.compiler.middle.mir.MirModule;
import com.codedev.antro.compiler.middle.mir.MirType;
import com.codedev.antro.compiler.middle.mir.Terminator;
import com.codedev.antro.compiler.middle.mir.TypeLayout;
import com.codedev.antro.compiler.middle.mir.Value;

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
 * Translates the mid-level IR to LLVM IR with the LLVM C API, verifies the 
 * module and finally dumps a ".ll" file ready for clang.
 *
 * @INFO: Every decision about the program has been made before this step, so 
 * one instruction here becomes one or a few instructions of LLVM.
 */
public final class LlvmIRComposer implements AutoCloseable {

    /** @NOTE: Shared with `AntroBlock` in `antro_runtime.h`: how far in front of an object its stamp is. */
    private static final long STAMP_OFFSET = -32;

    /** @NOTE: The same for the count of references, which stands there in every program. */
    private static final long COUNT_OFFSET = -8;
    private static final long SIZE_OFFSET = -16;

    /** @NOTE: What `AntroArr` looks like in `antro_runtime.h`, and the kinds of blocks. */
    private static final int ARRAY_SIZE = 40, ARRAY_ELEMENT_SIZE = 24, ARRAY_DATA = 32;
    private static final int ARRAY_KIND = 1, ELEMENTS_KIND = 2, OBJECT_KIND = 3;

    private final LLVMContextRef context;
    private final LLVMModuleRef module;
    private final LLVMBuilderRef builder;

    private final LLVMTypeRef voidType;
    private final LLVMTypeRef i1Type;
    private final LLVMTypeRef i8Type;
    private final LLVMTypeRef i32Type;
    private final LLVMTypeRef i64Type;
    private final LLVMTypeRef doubleType;
    private final LLVMTypeRef pointerType;
    private final LLVMTypeRef anyType;

    /** @NOTE: From here on, the tags of `.any` stand for references; see `ANTRO_TAG_STR`. */
    private static final long FIRST_REFERENCE_TAG = 11;

    private MirModule program;
    private boolean usesActors;

    private final Map<String, LLVMValueRef> functions = new HashMap<>();
    private final Map<String, LLVMTypeRef> functionTypes = new HashMap<>();
    private final Map<BasicTypeSymbol, LLVMValueRef> globals = new IdentityHashMap<>();
    private final Map<TypeLayout, LLVMTypeRef> layouts = new HashMap<>();
    private final Map<TypeLayout, LLVMValueRef> typeInfos = new HashMap<>();
    private final Map<ComplexTypeSymbol, LLVMValueRef> typeNames = new IdentityHashMap<>();
    private final Map<String, LLVMValueRef> strings = new HashMap<>();
    private final Map<String, LLVMValueRef> plainTexts = new HashMap<>();
    private final Map<String, LLVMValueRef> functionObjects = new HashMap<>();

    // @INFO: Only of the function that is being translated
    private LLVMValueRef function;
    private LLVMValueRef stackArea;
    private final Map<Integer, LLVMValueRef> temps = new HashMap<>();
    private final Map<Value.Slot, LLVMValueRef> slots = new IdentityHashMap<>();
    private final Map<BasicBlock, LLVMBasicBlockRef> blocks = new IdentityHashMap<>();

    public LlvmIRComposer(String moduleName) {
        this.context = LLVMContextCreate();
        this.module = LLVMModuleCreateWithNameInContext(moduleName, context);
        this.builder = LLVMCreateBuilderInContext(context);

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
     * @return whether there is a `begin` block, without which nothing can run.
     */
    public boolean generateFrom(MirModule mirModule) {
        program = mirModule;
        usesActors = program.usesActors();

        for (Value.Global global : program.getGlobals()) {
            LLVMTypeRef type = llvmType(global.content());
            LLVMValueRef value = globalOf(global);
            limit(value, false);
            LLVMSetInitializer(value, LLVMConstNull(type));
        }

        /* @HINT: Declare every function first, so that they can call each other in any order */
        for (MirFunction next : program.getFunctions().values()) {
            LLVMTypeRef[] parameters = next.getParameters().stream().map(value -> llvmType(value.type())).toArray(LLVMTypeRef[]::new);
            LLVMTypeRef type = functionTypeOf(llvmType(next.getReturnType()), parameters);
            LLVMValueRef value = LLVMAddFunction(module, next.getName(), type);
            limit(value, next.isShared());
            functions.put(next.getName(), value);
            functionTypes.put(next.getName(), type);
        }
        for (MirFunction next : program.getFunctions().values()) generateFunction(next);

        boolean canRun = functions.containsKey("antro.begin");
        if (canRun && !program.isPart()) generateMain(functions.get("antro.begin"));
        return canRun;
    }

    /** Translate the part of a program that starts it. `begin` is in another part. */
    public void generateStart(MirModule start) {
        generateFrom(start);
        LLVMValueRef begin = LLVMAddFunction(module, "antro.begin", functionTypeOf(i32Type));
        LLVMSetVisibility(begin, LLVMHiddenVisibility);
        generateMain(begin);
    }

    /**
     * Nothing outside of the program needs to see its functions and constants. 
     * When it is compiled in parts, those parts still have to find each other.
     *
     * @param isShared whether other parts have the same thing, so that the linker has to pick one.
     */
    private void limit(LLVMValueRef value, boolean isShared) {
        LLVMSetLinkage(value, !program.isPart() ? LLVMInternalLinkage : isShared ? LLVMLinkOnceODRLinkage : LLVMExternalLinkage);
        if (program.isPart()) LLVMSetVisibility(value, LLVMHiddenVisibility);
    }

    /** A constant of another file is only declared here. */
    private LLVMValueRef globalOf(Value.Global global) {
        return globals.computeIfAbsent(global.symbol(), key -> {
            LLVMValueRef value = LLVMAddGlobal(module, llvmType(global.content()), global.name());
            if (program.isPart()) LLVMSetVisibility(value, LLVMHiddenVisibility);
            return value;
        });
    }

    private void generateMain(LLVMValueRef begin) {
        LLVMValueRef main = LLVMAddFunction(module, "main", functionTypeOf(i32Type, i32Type, pointerType));
        LLVMPositionBuilderAtEnd(builder, LLVMAppendBasicBlockInContext(context, main, "entry"));
        callRuntime("antro_start", voidType, LLVMGetParam(main, 0), LLVMGetParam(main, 1));
        LLVMBuildRet(builder, callRuntime("antro_run", i32Type, functions.get("antro.constants"), begin));
    }

    private void generateFunction(MirFunction source) {
        function = functions.get(source.getName());
        temps.clear();
        slots.clear();
        blocks.clear();

        LLVMPositionBuilderAtEnd(builder, LLVMAppendBasicBlockInContext(context, function, "slots"));
        for (Value.Slot slot : slotsOf(source)) {
            /* @HINT: All slots are made here, so that a loop does not use more stack on every turn */
            LLVMTypeRef type = llvmType(slot.content());
            LLVMValueRef place = LLVMBuildAlloca(builder, type, slot.name());
            LLVMBuildStore(builder, LLVMConstNull(type), place);
            slots.put(slot, place);
        }
        stackArea = null;
        if (source.getStackArea() > 0) {
            stackArea = LLVMBuildAlloca(builder, LLVMArrayType2(i8Type, source.getStackArea()), "stack");
            LLVMSetAlignment(stackArea, 16);
        }
        for (int index = 0; index < source.getParameters().size(); index++) {
            temps.put(source.getParameters().get(index).id(), LLVMGetParam(function, index));
        }
        for (BasicBlock block : source.getBlocks()) {
            blocks.put(block, LLVMAppendBasicBlockInContext(context, function, block.getName()));
        }
        LLVMBuildBr(builder, blocks.get(source.getEntry()));

        /* @HINT: A value is always made in a block that comes first on every path, so follow the paths */
        for (BasicBlock block : new com.codedev.antro.compiler.middle.analysis.ControlFlowGraph(source).getOrder()) {
            LLVMPositionBuilderAtEnd(builder, blocks.get(block));
            for (Instruction instruction : block.getInstructions()) {
                LLVMValueRef result = translate(instruction);
                if (instruction.result() != null) temps.put(instruction.result().id(), result);
            }
            translate(block.getTerminator());
        }
        for (LLVMBasicBlockRef block : blocks.values()) {
            LLVMValueRef terminator = LLVMGetBasicBlockTerminator(block);
            if (terminator != null && !terminator.isNull()) continue;
            LLVMPositionBuilderAtEnd(builder, block);
            LLVMBuildUnreachable(builder);
        }
    }

    private Set<Value.Slot> slotsOf(MirFunction source) {
        Set<Value.Slot> used = new LinkedHashSet<>();
        for (BasicBlock block : source.getBlocks()) {
            for (Instruction instruction : block.getInstructions()) {
                for (Value operand : instruction.operands()) {
                    if (operand instanceof Value.Slot slot) used.add(slot);
                }
            }
        }
        return used;
    }

    /* ============================
       Instructions
    ============================ */

    private LLVMValueRef translate(Instruction instruction) {
        return switch (instruction) {
            case Instruction.Load i -> LLVMBuildLoad2(builder, llvmType(i.result().type()), value(i.address()), "");
            case Instruction.Store i -> LLVMBuildStore(builder, value(i.value()), value(i.address()));
            case Instruction.Binary i -> translate(i);
            case Instruction.Compare i -> translate(i);
            case Instruction.Cast i -> translate(i);
            case Instruction.Select i -> LLVMBuildSelect(builder, value(i.condition()), value(i.left()), value(i.right()), "");
            case Instruction.FieldAddress i -> LLVMBuildStructGEP2(builder, structType(i.layout()), value(i.base()), i.position(), "");
            case Instruction.ElementAddress i -> LLVMBuildInBoundsGEP2(
                builder, llvmType(i.element()), value(i.base()), oneOf(value(i.position())), 1, "");
            case Instruction.SizeOf i -> LLVMSizeOf(structType(i.layout()));
            case Instruction.Insert i -> LLVMBuildInsertValue(builder, value(i.whole()), value(i.part()), i.position(), "");
            case Instruction.Extract i -> LLVMBuildExtractValue(builder, value(i.whole()), i.position(), "");
            case Instruction.Call i when i.callee().equals("antro_arr_at") -> generateElementAddress(i);
            case Instruction.Call i -> {
                LLVMValueRef[] arguments = i.arguments().stream().map(this::value).toArray(LLVMValueRef[]::new);
                yield functions.containsKey(i.callee())
                    ? call(functionTypes.get(i.callee()), functions.get(i.callee()), arguments)
                    : callRuntime(i.callee(), llvmType(i.returnType()), arguments);
            }
            case Instruction.CallValue i -> {
                LLVMValueRef[] arguments = i.arguments().stream().map(this::value).toArray(LLVMValueRef[]::new);
                LLVMTypeRef[] parameters = i.arguments().stream().map(argument -> llvmType(argument.type())).toArray(LLVMTypeRef[]::new);
                yield call(functionTypeOf(llvmType(i.returnType()), parameters), value(i.function()), arguments);
            }
            case Instruction.StackPlace i -> {
                LLVMValueRef place = at(stackArea, i.offset());
                yield i.arguments().size() > 1 ? generateStackArray(place, i) : generateStackBlock(place, value(i.arguments().get(0)), OBJECT_KIND, 0);
            }
            case Instruction.Barrier i -> {
                if (usesActors) generateBarrier(value(i.base()));
                yield null;
            }
            case Instruction.Retain i -> generateCount(i.value(), "antro.retain");
            case Instruction.Release i -> generateCount(i.value(), "antro.release");
            case Instruction.YieldPoint i -> {
                if (usesActors) generateYieldPoint();
                yield null;
            }
            default -> null; // @HINT: notes for the analyses
        };
    }

    private LLVMValueRef translate(Instruction.Binary i) {
        LLVMValueRef a = value(i.left()), b = value(i.right());
        return switch (i.operator()) {
            case ADD -> LLVMBuildAdd(builder, a, b, ""); // @HINT: no `nsw` or `nuw`, because numbers wrap around
            case SUB -> LLVMBuildSub(builder, a, b, "");
            case MUL -> LLVMBuildMul(builder, a, b, "");
            case SDIV -> LLVMBuildSDiv(builder, a, b, "");
            case UDIV -> LLVMBuildUDiv(builder, a, b, "");
            case SREM -> LLVMBuildSRem(builder, a, b, "");
            case UREM -> LLVMBuildURem(builder, a, b, "");
            case AND -> LLVMBuildAnd(builder, a, b, "");
            case OR -> LLVMBuildOr(builder, a, b, "");
            case XOR -> LLVMBuildXor(builder, a, b, "");
            case SHL -> LLVMBuildShl(builder, a, b, "");
            case ASHR -> LLVMBuildAShr(builder, a, b, "");
            case LSHR -> LLVMBuildLShr(builder, a, b, "");
            case FADD -> LLVMBuildFAdd(builder, a, b, "");
            case FSUB -> LLVMBuildFSub(builder, a, b, "");
            case FMUL -> LLVMBuildFMul(builder, a, b, "");
            case FDIV -> LLVMBuildFDiv(builder, a, b, "");
            case FREM -> LLVMBuildFRem(builder, a, b, "");
        };
    }

    private LLVMValueRef translate(Instruction.Compare i) {
        LLVMValueRef a = value(i.left()), b = value(i.right());
        return switch (i.operator()) {
            case EQ -> LLVMBuildICmp(builder, LLVMIntEQ, a, b, "");
            case NE -> LLVMBuildICmp(builder, LLVMIntNE, a, b, "");
            case SLT -> LLVMBuildICmp(builder, LLVMIntSLT, a, b, "");
            case SLE -> LLVMBuildICmp(builder, LLVMIntSLE, a, b, "");
            case SGT -> LLVMBuildICmp(builder, LLVMIntSGT, a, b, "");
            case SGE -> LLVMBuildICmp(builder, LLVMIntSGE, a, b, "");
            case ULT -> LLVMBuildICmp(builder, LLVMIntULT, a, b, "");
            case ULE -> LLVMBuildICmp(builder, LLVMIntULE, a, b, "");
            case UGT -> LLVMBuildICmp(builder, LLVMIntUGT, a, b, "");
            case UGE -> LLVMBuildICmp(builder, LLVMIntUGE, a, b, "");
            case FEQ -> LLVMBuildFCmp(builder, LLVMRealOEQ, a, b, "");
            case FLT -> LLVMBuildFCmp(builder, LLVMRealOLT, a, b, "");
            case FLE -> LLVMBuildFCmp(builder, LLVMRealOLE, a, b, "");
            case FGT -> LLVMBuildFCmp(builder, LLVMRealOGT, a, b, "");
            case FGE -> LLVMBuildFCmp(builder, LLVMRealOGE, a, b, "");
        };
    }

    private LLVMValueRef translate(Instruction.Cast i) {
        LLVMValueRef source = value(i.value());
        LLVMTypeRef type = llvmType(i.result().type());
        return switch (i.operator()) {
            case TRUNC -> LLVMBuildTrunc(builder, source, type, "");
            case SEXT -> LLVMBuildSExt(builder, source, type, "");
            case ZEXT -> LLVMBuildZExt(builder, source, type, "");
            case SITOFP -> LLVMBuildSIToFP(builder, source, type, "");
            case UITOFP -> LLVMBuildUIToFP(builder, source, type, "");
            case FPEXT -> LLVMBuildFPExt(builder, source, type, "");
            case FPTRUNC -> LLVMBuildFPTrunc(builder, source, type, "");
            case BITS_OF_DOUBLE -> LLVMBuildBitCast(builder, source, type, "");
            case POINTER_TO_INT -> LLVMBuildPtrToInt(builder, source, type, "");
        };
    }

    private void translate(Terminator terminator) {
        switch (terminator) {
            case Terminator.Jump t -> LLVMBuildBr(builder, blocks.get(t.target()));
            case Terminator.Branch t ->
                LLVMBuildCondBr(builder, value(t.condition()), blocks.get(t.then()), blocks.get(t.otherwise()));
            case Terminator.CheckPanic t -> {
                LLVMValueRef panic = LLVMBuildLoad2(builder, pointerType, runtimeGlobal("antro_panicking", pointerType), "");
                LLVMBuildCondBr(builder, LLVMBuildIsNull(builder, panic, ""), blocks.get(t.next()), blocks.get(t.unwind()));
            }
            case Terminator.Return t -> {
                if (t.value() == null) LLVMBuildRetVoid(builder); else LLVMBuildRet(builder, value(t.value()));
            }
            case Terminator.Never t -> LLVMBuildUnreachable(builder);
            case Terminator.MissingValue t -> LLVMBuildUnreachable(builder);
        }
    }

    private LLVMValueRef at(LLVMValueRef base, long offset) {
        return LLVMBuildInBoundsGEP2(builder, i8Type, base, oneOf(LLVMConstInt(i64Type, offset, 1)), 1, "");
    }

    /** Only a position that is wrong needs the function of the runtime, for the message of its panic. */
    private LLVMValueRef generateElementAddress(Instruction.Call i) {
        LLVMValueRef array = value(i.arguments().get(0)), position = value(i.arguments().get(1));
        LLVMBasicBlockRef inside = LLVMAppendBasicBlockInContext(context, function, "element");
        LLVMBasicBlockRef outside = LLVMAppendBasicBlockInContext(context, function, "element.outside");
        LLVMBasicBlockRef next = LLVMAppendBasicBlockInContext(context, function, "element.next");
        LLVMValueRef length = LLVMBuildLoad2(builder, i64Type, array, "");
        LLVMBuildCondBr(builder, LLVMBuildICmp(builder, LLVMIntULT, position, length, ""), inside, outside);

        LLVMPositionBuilderAtEnd(builder, inside);
        LLVMValueRef size = LLVMBuildSExt(builder, LLVMBuildLoad2(builder, i32Type, at(array, ARRAY_ELEMENT_SIZE), ""), i64Type, "");
        LLVMValueRef data = LLVMBuildLoad2(builder, pointerType, at(array, ARRAY_DATA), "");
        LLVMValueRef address = LLVMBuildInBoundsGEP2(builder, i8Type, data, oneOf(LLVMBuildMul(builder, position, size, "")), 1, "");
        LLVMBuildBr(builder, next);

        LLVMPositionBuilderAtEnd(builder, outside);
        LLVMValueRef none = callRuntime("antro_arr_at", pointerType, array, position, value(i.arguments().get(2)));
        LLVMBuildBr(builder, next);

        LLVMPositionBuilderAtEnd(builder, next);
        LLVMValueRef result = LLVMBuildPhi(builder, pointerType, "");
        LLVMAddIncoming(result, oneOf(address), new PointerPointer<>(inside, null), 1);
        LLVMAddIncoming(result, oneOf(none), new PointerPointer<>(outside, null), 1);
        return result;
    }

    /** The same as `stack_block` in `antro_runtime.c`: an `AntroBlock`, and then the value. */
    private LLVMValueRef generateStackBlock(LLVMValueRef place, LLVMValueRef size, int kind, int elementTag) {
        int header = usesActors ? 40 : 16;
        LLVMBuildMemSet(builder, place, LLVMConstNull(i8Type), LLVMBuildAdd(builder, size, LLVMConstInt(i64Type, header, 0), ""), 8);
        LLVMValueRef value = at(place, header);
        if (usesActors) {
            LLVMBuildStore(builder, LLVMBuildLoad2(builder, i64Type, runtimeGlobal("antro_message", i64Type), ""), at(value, STAMP_OFFSET));
        }
        LLVMBuildStore(builder, size, at(value, SIZE_OFFSET));
        LLVMBuildStore(builder, LLVMConstInt(i32Type, -1, 1), at(value, COUNT_OFFSET));
        LLVMBuildStore(builder, LLVMConstInt(i8Type, elementTag, 1), at(value, COUNT_OFFSET + 6));
        LLVMBuildStore(builder, LLVMConstInt(i8Type, kind, 0), at(value, COUNT_OFFSET + 7));
        return value;
    }

    private LLVMValueRef generateStackArray(LLVMValueRef place, Instruction.StackPlace i) {
        LLVMValueRef elementSize = value(i.arguments().get(0)), elementTag = value(i.arguments().get(1));
        int tag = (int) LLVMConstIntGetSExtValue(elementTag);
        LLVMValueRef array = generateStackBlock(place, LLVMConstInt(i64Type, ARRAY_SIZE, 0), ARRAY_KIND, 0);
        LLVMValueRef bytes = LLVMConstInt(i64Type, i.room() * LLVMConstIntGetSExtValue(elementSize), 0);
        LLVMValueRef data = generateStackBlock(at(array, ARRAY_SIZE), bytes, ELEMENTS_KIND, tag);

        LLVMBuildStore(builder, value(i.arguments().get(3)), array);
        LLVMBuildStore(builder, LLVMConstInt(i64Type, i.room(), 0), at(array, 8));
        LLVMBuildStore(builder, value(i.arguments().get(2)), at(array, 16));
        LLVMBuildStore(builder, elementSize, at(array, ARRAY_ELEMENT_SIZE));
        LLVMBuildStore(builder, elementTag, at(array, ARRAY_ELEMENT_SIZE + 4));
        LLVMBuildStore(builder, data, at(array, ARRAY_DATA));
        return array;
    }

    /** Before the first change to an object in every message, the runtime keeps a copy of it. */
    private void generateBarrier(LLVMValueRef object) {
        LLVMValueRef stampAddress = LLVMBuildInBoundsGEP2(
            builder, i8Type, object, oneOf(LLVMConstInt(i64Type, STAMP_OFFSET, 1)), 1, "");
        LLVMValueRef stamp = LLVMBuildLoad2(builder, i64Type, stampAddress, "");
        LLVMValueRef message = LLVMBuildLoad2(builder, i64Type, runtimeGlobal("antro_message", i64Type), "");
        LLVMBasicBlockRef save = LLVMAppendBasicBlockInContext(context, function, "barrier");
        LLVMBasicBlockRef next = LLVMAppendBasicBlockInContext(context, function, "barrier.next");
        LLVMBuildCondBr(builder, LLVMBuildICmp(builder, LLVMIntEQ, stamp, message, ""), next, save);
        LLVMPositionBuilderAtEnd(builder, save);
        callRuntime("antro_barrier", voidType, object);
        LLVMBuildBr(builder, next);
        LLVMPositionBuilderAtEnd(builder, next);
    }

    /** Count one reference more or less, with a small function that LLVM can move into place. */
    private LLVMValueRef generateCount(Value counted, String name) {
        LLVMValueRef value = value(counted);
        if (counted.type() == MirType.POINTER) return call(functionTypeOf(voidType, pointerType), countFunction(name), value);
        LLVMValueRef tag = LLVMBuildExtractValue(builder, value, 0, ""), bits = LLVMBuildExtractValue(builder, value, 1, "");
        LLVMValueRef isReference = LLVMBuildICmp(builder, LLVMIntSGE, tag, LLVMConstInt(i64Type, FIRST_REFERENCE_TAG, 0), "");
        LLVMValueRef pointer = LLVMBuildIntToPtr(builder, bits, pointerType, "");
        LLVMValueRef target = LLVMBuildSelect(builder, isReference, pointer, LLVMConstNull(pointerType), "");
        return call(functionTypeOf(voidType, pointerType), countFunction(name), target);
    }

    private LLVMValueRef countFunction(String name) {
        LLVMValueRef known = LLVMGetNamedFunction(module, name);
        if (known != null && !known.isNull()) return known;

        LLVMBasicBlockRef outer = LLVMGetInsertBlock(builder);
        LLVMValueRef made = LLVMAddFunction(module, name, functionTypeOf(voidType, pointerType));
        LLVMSetLinkage(made, LLVMInternalLinkage);
        LLVMBasicBlockRef entry = LLVMAppendBasicBlockInContext(context, made, "entry");
        LLVMBasicBlockRef look = LLVMAppendBasicBlockInContext(context, made, "look");
        LLVMBasicBlockRef change = LLVMAppendBasicBlockInContext(context, made, "change");
        LLVMBasicBlockRef end = LLVMAppendBasicBlockInContext(context, made, "end");
        LLVMValueRef object = LLVMGetParam(made, 0);

        LLVMPositionBuilderAtEnd(builder, entry);
        LLVMBuildCondBr(builder, LLVMBuildIsNull(builder, object, ""), end, look);
        LLVMPositionBuilderAtEnd(builder, look);
        LLVMValueRef place = LLVMBuildInBoundsGEP2(builder, i8Type, object, oneOf(LLVMConstInt(i64Type, COUNT_OFFSET, 1)), 1, "");
        LLVMValueRef count = LLVMBuildLoad2(builder, i32Type, place, "");
        /* @HINT: A negative count is for values that are never freed. They can be in memory that cannot be written. */
        LLVMBuildCondBr(builder, LLVMBuildICmp(builder, LLVMIntSLT, count, LLVMConstNull(i32Type), ""), end, change);

        LLVMPositionBuilderAtEnd(builder, change);
        boolean isRetain = name.equals("antro.retain");
        LLVMValueRef after = LLVMBuildAdd(builder, count, LLVMConstInt(i32Type, isRetain ? 1 : -1, 1), "");
        LLVMBuildStore(builder, after, place);
        if (isRetain) {
            LLVMBuildBr(builder, end);
        } else {
            LLVMBasicBlockRef last = LLVMAppendBasicBlockInContext(context, made, "last");
            LLVMBuildCondBr(builder, LLVMBuildICmp(builder, LLVMIntEQ, after, LLVMConstNull(i32Type), ""), last, end);
            LLVMPositionBuilderAtEnd(builder, last);
            callRuntime("antro_destroy", voidType, object);
            LLVMBuildBr(builder, end);
        }
        LLVMPositionBuilderAtEnd(builder, end);
        LLVMBuildRetVoid(builder);
        LLVMPositionBuilderAtEnd(builder, outer);
        return made;
    }

    private void generateYieldPoint() {
        LLVMValueRef place = runtimeGlobal("antro_budget", i32Type);
        LLVMValueRef left = LLVMBuildSub(builder, LLVMBuildLoad2(builder, i32Type, place, ""), LLVMConstInt(i32Type, 1, 0), "");
        LLVMBuildStore(builder, left, place);
        LLVMBasicBlockRef yield = LLVMAppendBasicBlockInContext(context, function, "yield");
        LLVMBasicBlockRef next = LLVMAppendBasicBlockInContext(context, function, "yield.next");
        LLVMBuildCondBr(builder, LLVMBuildICmp(builder, LLVMIntSLT, left, LLVMConstNull(i32Type), ""), yield, next);
        LLVMPositionBuilderAtEnd(builder, yield);
        callRuntime("antro_yield", voidType);
        LLVMBuildBr(builder, next);
        LLVMPositionBuilderAtEnd(builder, next);
    }

    /** @HINT: Every core runs one fibre at a time, so what belongs to the fibre that runs is thread-local. */
    private LLVMValueRef runtimeGlobal(String name, LLVMTypeRef type) {
        LLVMValueRef global = LLVMGetNamedGlobal(module, name);
        if (global == null || global.isNull()) {
            global = LLVMAddGlobal(module, type, name);
            if (usesActors) LLVMSetThreadLocalMode(global, LLVMInitialExecTLSModel);
        }
        return global;
    }

    /* ============================
       Values and types
    ============================ */

    private LLVMValueRef value(Value value) {
        return switch (value) {
            case Value.Temp temp -> temps.get(temp.id());
            case Value.Slot slot -> slots.get(slot);
            case Value.Global global -> globalOf(global);
            case Value.Text text -> strings.computeIfAbsent(text.content(), key -> newString(key, "text"));
            case Value.PlainText text -> plainTexts.computeIfAbsent(text.content(), this::newPlainText);
            case Value.TypeName name -> typeName(name.declaration());
            case Value.TypeInfo info -> typeInfo(info.layout());
            case Value.FunctionAddress address -> functions.get(address.name());
            case Value.FunctionObject object -> functionObjects.computeIfAbsent(object.name(), this::newFunctionObject);
            case Value.Constant constant -> {
                LLVMTypeRef type = llvmType(constant.type());
                yield switch (constant.content()) {
                    case Long number -> LLVMConstInt(type, number, 1);
                    case Double number -> LLVMConstReal(type, number);
                    case null, default -> LLVMConstNull(type);
                };
            }
        };
    }

    private LLVMTypeRef llvmType(MirType type) {
        return switch (type.kind()) {
            case VOID -> voidType;
            case I1 -> i1Type;
            case I8 -> i8Type;
            case I16 -> LLVMInt16TypeInContext(context);
            case I32 -> i32Type;
            case I64 -> i64Type;
            case F32 -> LLVMFloatTypeInContext(context);
            case F64 -> doubleType;
            case POINTER -> pointerType;
            case ANY -> anyType;
            case PAIR -> structOf(llvmType(type.inner()), pointerType);
        };
    }

    private LLVMTypeRef structType(TypeLayout layout) {
        return layouts.computeIfAbsent(layout, key ->
            structOf(key.fields().stream().map(this::llvmType).toArray(LLVMTypeRef[]::new)));
    }

    private LLVMTypeRef structOf(LLVMTypeRef... fields) {
        return LLVMStructTypeInContext(context, new PointerPointer<>(fields), fields.length, 0);
    }

    /** @HINT: `new PointerPointer<>(value)` with a single value would take it for the address of a list. */
    private PointerPointer<LLVMValueRef> oneOf(LLVMValueRef value) {
        return new PointerPointer<>(new LLVMValueRef[] { value });
    }

    private LLVMTypeRef functionTypeOf(LLVMTypeRef result, LLVMTypeRef... parameters) {
        return parameters.length == 0
            ? LLVMFunctionType(result, (PointerPointer<?>) null, 0, 0)
            : LLVMFunctionType(result, new PointerPointer<>(parameters), parameters.length, 0);
    }

    private LLVMValueRef call(LLVMTypeRef type, LLVMValueRef callee, LLVMValueRef... arguments) {
        return arguments.length == 0
            ? LLVMBuildCall2(builder, type, callee, (PointerPointer<?>) null, 0, "")
            : LLVMBuildCall2(builder, type, callee, new PointerPointer<>(arguments), arguments.length, "");
    }

    private LLVMValueRef callRuntime(String name, LLVMTypeRef result, LLVMValueRef... arguments) {
        LLVMValueRef callee = LLVMGetNamedFunction(module, name);
        if (callee == null || callee.isNull()) {
            LLVMTypeRef[] parameters = new LLVMTypeRef[arguments.length];
            for (int index = 0; index < arguments.length; index++) parameters[index] = LLVMTypeOf(arguments[index]);
            LLVMTypeRef type = functionTypeOf(result, parameters);
            functionTypes.put(name, type);
            callee = LLVMAddFunction(module, name, type);
            if (name.startsWith("antro.")) LLVMSetVisibility(callee, LLVMHiddenVisibility); // @HINT: it is in another part
            if (name.equals("antro_alloc_block") || name.equals("antro_arr_new")) {
                /* @HINT: Nothing else points to new memory, so LLVM can follow what is stored in it */
                int kind = LLVMGetEnumAttributeKindForName("noalias", 7);
                LLVMAddAttributeAtIndex(callee, LLVMAttributeReturnIndex, LLVMCreateEnumAttribute(context, kind, 0));
            }
        }
        return call(functionTypes.get(name), callee, arguments);
    }

    private LLVMValueRef newConstant(LLVMValueRef value, String name) {
        LLVMValueRef global = LLVMAddGlobal(module, LLVMTypeOf(value), name);
        LLVMSetInitializer(global, value);
        LLVMSetGlobalConstant(global, 1);
        LLVMSetLinkage(global, LLVMPrivateLinkage);
        return global;
    }

    private LLVMValueRef constantStruct(LLVMValueRef... fields) {
        return LLVMConstStructInContext(context, new PointerPointer<>(fields), fields.length, 0);
    }

    private LLVMValueRef newString(String text, String name) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        /* @HINT: The same start as `AntroBlock`, with a count that says that nobody frees it */
        LLVMValueRef block = newConstant(constantStruct(
            LLVMConstNull(i64Type), LLVMConstInt(i32Type, -1, 1), LLVMConstNull(i32Type),
            LLVMConstInt(i64Type, bytes.length, 0), LLVMConstStringInContext2(context, new BytePointer(bytes), bytes.length, 0)
        ), name);
        LLVMValueRef[] path = { LLVMConstNull(i32Type), LLVMConstInt(i32Type, 3, 0) };
        return LLVMConstGEP2(LLVMGlobalGetValueType(block), block, new PointerPointer<>(path), 2);
    }

    /** A function without an environment, in a block that nobody frees. */
    private LLVMValueRef newFunctionObject(String name) {
        LLVMValueRef object = constantStruct(typeInfo(TypeLayout.PLAIN_FUNCTION), functions.get(name));
        LLVMValueRef[] parts = usesActors
            ? new LLVMValueRef[] { LLVMConstNull(i64Type), LLVMConstNull(i64Type), LLVMConstNull(i64Type), null, null, null, null, null, object }
            : new LLVMValueRef[] { null, null, null, null, null, object };
        int header = parts.length - 6;
        parts[header] = LLVMConstInt(i64Type, 16, 0);
        parts[header + 1] = LLVMConstInt(i32Type, -1, 1);
        parts[header + 2] = LLVMConstNull(LLVMInt16TypeInContext(context));
        parts[header + 3] = LLVMConstNull(i8Type);
        parts[header + 4] = LLVMConstInt(i8Type, OBJECT_KIND, 0);
        LLVMValueRef block = newConstant(constantStruct(parts), "function." + name);
        LLVMSetAlignment(block, 16);
        LLVMValueRef[] path = { LLVMConstNull(i32Type), LLVMConstInt(i32Type, parts.length - 1, 0) };
        return LLVMConstGEP2(LLVMGlobalGetValueType(block), block, new PointerPointer<>(path), 2);
    }

    /** A C string, for messages. */
    private LLVMValueRef newPlainText(String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        return newConstant(LLVMConstStringInContext2(context, new BytePointer(bytes), bytes.length, 0), "where");
    }

    /** @HINT: The address of this string is what identifies the type at runtime, so it is never shared. */
    private LLVMValueRef typeName(ComplexTypeSymbol declaration) {
        return typeNames.computeIfAbsent(declaration, key -> {
            LLVMValueRef text = newString(key.getName(), program.isPart() ? "antro.type." + key.getUniqueName() : "type." + key.getName());
            /* @HINT: `text` is a place inside the constant; the parts have to share the constant itself */
            if (program.isPart()) limit(LLVMGetOperand(text, 0), true);
            return text;
        });
    }

    /** @NOTE: The layout is shared with `AntroType` in `antro_runtime.h`. */
    private LLVMValueRef typeInfo(TypeLayout layout) {
        LLVMValueRef known = typeInfos.get(layout);
        if (known != null) return known;

        LLVMTypeRef type = structType(layout);
        java.util.List<LLVMValueRef> fields = new java.util.ArrayList<>();
        for (int index = 0; index < layout.fields().size(); index++) {
            if (layout.tags().get(index) == TypeLayout.NO_TAG) continue;
            LLVMValueRef[] path = { LLVMConstNull(i32Type), LLVMConstInt(i32Type, index, 0) };
            LLVMValueRef address = LLVMConstGEP2(type, LLVMConstNull(pointerType), new PointerPointer<>(path), 2);
            LLVMValueRef offset = LLVMConstPtrToInt(address, i64Type);
            fields.add(constantStruct(offset, LLVMConstInt(i64Type, layout.tags().get(index), 1)));
        }
        LLVMTypeRef fieldType = structOf(i64Type, i64Type);
        LLVMValueRef list = fields.isEmpty() ? LLVMConstNull(pointerType) : newConstant(
            LLVMConstArray2(fieldType, new PointerPointer<>(fields.toArray(new LLVMValueRef[0])), fields.size()), "fields");
        LLVMValueRef info = newConstant(constantStruct(
            typeName(layout.declaration()), LLVMSizeOf(type), list,
            LLVMConstInt(i32Type, fields.size(), 0), LLVMConstInt(i32Type, layout.isActor() ? 1 : 0, 0)
        ), "info." + layout.name());
        if (program.isPart() && layout.identity() instanceof ImplementationSymbol self) {
            /* @HINT: A call on a trait compares the address of this, so all parts have to use the same one */
            LLVMSetValueName2(info, "antro.info." + self.getUniqueName(), ("antro.info." + self.getUniqueName()).getBytes(StandardCharsets.UTF_8).length);
            limit(info, true);
        }
        typeInfos.put(layout, info);
        return info;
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
        verify();
        BytePointer fileError = new BytePointer((Pointer) null);
        if (LLVMPrintModuleToFile(module, outputFilePath, fileError) != 0) {
            String message = fileError.getString();
            LLVMDisposeMessage(fileError);
            throw new IllegalStateException("Failed to write the IR file: " + message);
        }
    }

    /** The same, but give the text back. */
    public String verifyAndGetIR() {
        verify();
        BytePointer text = LLVMPrintModuleToString(module);
        try {
            return text.getString(StandardCharsets.UTF_8);
        } finally {
            LLVMDisposeMessage(text);
        }
    }

    private void verify() {
        BytePointer error = new BytePointer((Pointer) null);
        if (LLVMVerifyModule(module, LLVMReturnStatusAction, error) != 0) {
            String message = error.getString();
            LLVMDisposeMessage(error);
            throw new IllegalStateException("LLVM module verification failed: " + message);
        }
        LLVMDisposeMessage(error);
    }

    @Override
    public void close() {
        LLVMDisposeBuilder(builder);
        LLVMDisposeModule(module);
        LLVMContextDispose(context);
    }
}
