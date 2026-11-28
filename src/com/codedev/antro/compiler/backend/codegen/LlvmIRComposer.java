package com.codedev.antro.compiler.backend.codegen;

import com.codedev.antro.compiler.frontend.ast.rules.*;
import org.bytedeco.javacpp.BytePointer;
import org.bytedeco.javacpp.PointerPointer;
import org.bytedeco.llvm.LLVM.*;

import static org.bytedeco.llvm.global.LLVM.*;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Emits on each AST node as it lowers AST to LLVM IR, verifies 
 * the module and finally dumps a ".ll" file ready for clang.
 */
public class LlvmIRComposser implements AutoCloseable {
    private final LLVMContextRef context;
    private final LLVMModuleRef module;
    private final LLVMBuilderRef builder;

    public LlvmIRComposser (String moduleName) {
        LLVMInitializeCore(LLVMGetGlobalPassRegistry());
        LLVMInitializeNativeTarget();
        LLVMInitializeNativeAsmPrinter();

        this.context = LLVMContextCreate();
        this.module = LLVMModuleCreateWithNameInContext(moduleName, context);
        this.builder = LLVMCreateBuilderInContext(context);
    }

    /**
     * 
     * 
     */
    public void generateFrom (Program program) {
        /* @HINT: Lower Antro's `begin: (void) void` entry point to C/LLVM `@main` */
        LLVMTypeRef i32Type = LLVMInt32TypeInContext(context);
        LLVMTypeRef mainType = LLVMFunctionType(i32Type, (PointerPointer<?>) null, 0, 0);
        LLVMValueRef mainFunc = LLVMAddFunction(module, "main", mainType);

        LLVMasicBlockRef entry = LLVMAppendBasicBlockInContext(context, mainFunc, "entry");
        LLVMPositionBuilderAtEnd(builder, entry);

        emitStmt(program.getModule());

        for (Stmt _stmt: program.getRequires()) {
            emitStmt(stmt);
        }

        for (Stmt stmt: program.getDefinitions()) {
            emitStmt(stmt);
        }

        emitStmt(program.getMainBlock());

        emitStmt(program.getExport());

        /* @HINT: Default exit 0 if `begin` block returns void */
        if (LLVMGetBaicBlockTerminator(LLVMGetInsertBlock(builder)) == null) {
            LLVMBuildRet(builder, LLVMConstInt(i32Type, 0, 0));
        }
    }

    /**
     * 
     * 
     */
    private void emitStmt (Stmt stmt) {
        switch (stmt) {
            case Return ret -> {
                LLVMValueRef val = emitExpr(ret.getValue());
                LLVMBuildRet(builder, val);
            }
            case Assignment asssigm -> {
                /* @HINT: Allocate stack slot for `var` local variable */
                LLVMTypeRef i32Type = LLVMInt32TypeInContext(context);
                LLVMValueRef alloca = LLVMBuildAlloca(builder, i32Type, asssigm.getLeft().getIdentifier().getImage());
                if (asssigm.getRight() != null) {
                    LLVMBuildStore(builder, emitExpr(asssigm.getRight()), alloca);
                }
            }
        }
    }

    /**
     * 
     * @throws UnsupportedOperationException
     */
    private LLVMValueRef emitExpr (Expr expr) {
        LLVMTypeRef i32Type = LLVMInt32TypeInContext(context);
        return switch (expr) {
            case Literal lit -> {
                yield switch (lit.getFormat()) {
                    case ".int" -> LLVMConstInt(i32Type, lit.getValue(), 1);
                    case ".bool" -> LLVMInt1Type(lit.getValue() ? 1 : 0);
                    case ".long" -> LLVMConstInt(i32Type, lit.getValue(), 1);
                    case ".float" -> LLVMConstReal(i32Type, lit.getValue());
                    case ".double" -> LLVMConstReal(i32Type, lit.getValue());
                    case ".str" -> LLVMConstStringInContext2(context, lit.getValue(), lit.getValue().length(), 0);
                    // Array: LLVMConstArray2(LLVMTypeRef ElementTy, PointerPointer<LLVMValueRef> ConstantVals, long Length);
                    // Struct: LLVMConstStructInContext(LLVMContextRef C, PointerPointer<LLVMValueRef> ConstantVals, int Count, int Packed);
                    default -> throw new UnsupportedOperationException("Unknown literal type");
                };
            }
            case Binary binr -> {
                LLVMValueRef lhs = emitExpr(binr.getLeft());
                LLVMValueRef rhs = emitExpr(binr.getRight());
                yield switch (binr.getOperator().getImage()) {
                    case "+" -> LLVMBuildAdd(builder, lhs, rhs, "addtmp");
                    case "-" -> LLVMBuildSub(builder, lhs, rhs, "subtmp");
                    case "*" -> LLVMBuildMul(builder, lhs, rhs, "multmp");
                    case "/" -> LLVMBuildDiv(builder, lhs, rhs, "divtmp");
                    default -> throw new UnsupportedOperationException("Unknown binary operator: " + binr.getOperator().getImage());
                };
            }
        };
    }

    /**
     * 
     * @throws RuntimeException
     */
    public void verifyAndEmitIR (String outputFilePath) {
        BytePointer error = new BytePointer();
        if (LLVMVerifyModule(module, LLVMPrintMessageAction, error) != 0) {
            String msg = error.getString();
            LLVMDisposeMessage(error);
            /* @NOTE: `IllegalStateException` inherits from `RuntimeException` */
            throw new IllegalStateException("LLVM module verification failed: "+ msg);
        }
        LLVMDisposeMessage(error);

        BytePointer fileError = new BytePointer();
        if (LLVMPrintModuleToFile(module, outputFilePath, fileError) != 0) {
            String msg = fileError.getString();
            LLVMDisposeMessage(fileError);
            throw new RuntimeException("Failed to write IR file to output file path: " + msg);
        }
        LLVMDisposeMessage(fileError);
    }

    @Override
    public void close () {
        LLVMDisposeBuilder(builder);
        LLVMDisposeModule(module);
        LLVMContextDispose(context);
    }
}
