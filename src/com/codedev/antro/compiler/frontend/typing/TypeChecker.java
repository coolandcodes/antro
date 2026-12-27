package com.codedev.antro.compiler.frontend.typing;

import java.util.ArrayList;
import java.util.List;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;
import com.codedev.antro.compiler.frontend.lexer.TokenType.*;

import com.codedev.antro.compiler.frontend.ast.rules.*;

import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;

import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.Symbol;

import com.codedev.antro.compiler.frontend.ast.support.semantics.SymbolTable;
import com.codedev.antro.compiler.frontend.ast.support.semantics.LexicalScopeChain;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */


/**
 * Two-pass type checker; Pass 1 = capture all definitions; Pass 2 = actual type checking
 */
public final class TypeChecker
        implements Stmt.Visitor<Void>,
                   Expr.Visitor<TypePiece> {

    private final SymbolTable symbolTable;

    private final List<TypeDiagnostic> diagnostics =
        new ArrayList<>();

    private LexicalScopeChain currentScope;

    private TypePiece currentFunctionReturnType = TypePiece.UNKNOWN;

    private boolean insideFunction = false;

    private int loopDepth = 0;

    private int switchDepth = 0;

    public TypeChecker() {

        this.symbolTable = new SymbolTable();

        this.currentScope =
            symbolTable.getGlobalScope();
    }

    public SymbolTable getSymbolTable() {
        return symbolTable;
    }

    public List<TypeDiagnostic> getDiagnostics() {
        return List.copyOf(diagnostics);
    }

    public boolean hasErrors() {

        return diagnostics.stream().anyMatch(
            d -> d.getSeverity()
                == TypeDiagnostic.Severity.ERROR
        );
    }

    private void error(Token token, String message) {

        diagnostics.add(
            new TypeDiagnostic(
                TypeDiagnostic.Severity.ERROR,
                token != null ? token.getLineNumber() : 0,
                token != null ? token.getColumnNumber() : 0,
                message
            )
        );
    }

    private void warning(Token token, String message) {

        diagnostics.add(
            new TypeDiagnostic(
                TypeDiagnostic.Severity.WARNING,
                token != null ? token.getLineNumber() : 0,
                token != null ? token.getColumnNumber() : 0,
                message
            )
        );
    }

    /**
     * Report syntax errors using the token at the point of offending sequence
     */
    private void error(Token token, String messageSuffix) throws Exception {
        String messagePrefix = "";

        if (token != null) {
            messagePrefix = "[line: " + token.getLineNumber() + ", column: " + token.getColumnNumber() + "]; ";
        }

        throw new Exception(
            messagePrefix + messageSuffix
        );
    }

    private void registerDeclarations(Program program) {

        /*
        * First register all function signatures.
        */
        for (Stmt definition : program.getDefinitions()) {

            if (definition instanceof Function) {
                registerFunction(definition);
            }
        }

        /*
        * Register functions declared inside the main block
        * or other top-level constructs within the grammar.
        *
        * This is also where class and struct registration
        * will be added.
        */
    }

    private void registerFunction(Function function) {

        List<TypePiece> parameterTypes = new ArrayList<>();

        for (Token parameter : function.getParameters()) {

            TypePiece type = TypeMapper.fromToken(
                parameter
            );

            parameterTypes.add(type);
        }

        TypePiece returnType = TypeMapper.fromToken(
            function.getReturnType()
        );

        CallableTypeSymbol symbol = new CallableTypeSymbol(
            function.getName().getImage(),
            parameterTypes,
            returnType
        );

        if (!symbolTable.defineFunction(symbol)) {

            error(
                function.getName(),
                "Duplicate function declaration: "
                    + function.getName().getImage()
            );
        }

        /*
        * Register the function in the global lexical scope too.
        */
        if (!symbolTable.getGlobalScope().define(symbol)) {

            error(
                function.getName(),
                "Duplicate global declaration: "
                    + function.getName().getImage()
            );
        }
    }

    private boolean isAssignable(TypePiece target, TypePiece source) {

        if (target == null || source == null) {
            return false;
        }

        if (target.equals(source)) {
            return true;
        }

        if (target.isUnknown() || source.isUnknown()) {
            return true;
        }

        /*
        * Integer-to-float widening.
        */
        if (target.equals(TypePiece.FLOAT)
                && source.equals(TypePiece.INT)) {
            return true;
        }

        /*
        * Array element compatibility.
        */
        if (target.getKind() == TypePiece.Kind.ARRAY
                && source.getKind() == TypePiece.Kind.ARRAY) {

            return isAssignable(
                target.getElementType(),
                source.getElementType()
            );
        }

        /*
        * Class inheritance compatibility.
        */
        if (target.getKind() == TypePiece.Kind.CLASS
                && source.getKind() == TypePiece.Kind.CLASS) {

            ComplexTypeSymbol sourceSymbol = symbolTable.resolveComplexType(source.getName());

            while (sourceSymbol != null) {

                if (sourceSymbol.getType().equals(target)) {
                    return true;
                }

                sourceSymbol = sourceSymbol.getParent();
            }
        }

        return false;
    }

    private void beginScope() {
        currentScope = new LexicalScopeChain(currentScope);
    }

    private void endScope() {

        if (currentScope.getParent() != null) {
            currentScope = currentScope.getParent();
        }
    }

    // @INFO: Pass implementations follow.

    public List<TypeDiagnostic> check(Program program) {

        diagnostics.clear();

        /*
        * @HINT: PASS 1
        */
        registerDeclarations(program);

        /*
        * @HINT: PASS 2
        */
        currentScope = symbolTable.getGlobalScope();

        program.accept(this);

        return getDiagnostics();
    }

    @Override
    public Void visitProgram(Program program) {

        Stmt module = program.getModule();
        module.accept(this);

        for (Stmt require : program.getRequires()) {
            require.accept(this);
        }

        /*
        * Function bodies are checked only now,
        * after all signatures have been registered.
        */
        for (Stmt definition : program.getDefinitions()) {
            definition.accept(this);
        }

        Stmt mainBlk = program.getMainBlock();
        
        if (mainBlk != null) {
            mainBlk.accept(this);
        }

        Stmt export = program.getExport();
        export.accept(this);

        return null;
    }

    @Override
    public Void visitFunction(Function function) {

        CallableTypeSymbol symbol =
            symbolTable.resolveFunction(
                function.getName().getImage()
            );

        if (symbol == null) {
            error(
                function.getName(),
                "Function signature was not registered."
            );

            return null;
        }

        boolean previousInsideFunction = insideFunction;

        TypePiece previousReturnType = currentFunctionReturnType;

        insideFunction = true;

        currentFunctionReturnType =
            symbol.getReturnType();

        beginScope();

        /*
        * Register parameters in the function's local scope.
        */
        List<Token> params = function.getParameters();

        for (int i = 0; i < params.size(); i++) {

            Token parameter =
                params.get(i);

            TypePiece parameterType =
                symbol.getParameterTypes().get(i);

            BasicTypeSymbol parameterSymbol =
                new BasicTypeSymbol(
                    parameter.getName().getImage(),
                    parameterType,
                    false,
                    true
                );

            if (!currentScope.define(parameterSymbol)) {

                error(
                    parameter.getName(),
                    "Duplicate parameter: "
                        + parameter.getName().getImage()
                );
            }
        }

        /*
        * Check the function body.
        */
        function.getBody().accept(this);

        endScope();

        insideFunction = previousInsideFunction;

        currentFunctionReturnType = previousReturnType;

        return null;
    }

    @Override
    public TypePiece visitLiteral(Literal expression) {

        String type = expression.getFormat();

        switch (type) {

            case ".int":
                return TypePiece.INT;

            case ".float":
                return TypePiece.FLOAT;

            case ".str":
                return TypePiece.STRING;

            case ".bool":
                return TypePiece.BOOLEAN;

            case ".nil":
                return TypePiece.NIL;

            default:
                return TypePiece.UNKNOWN;
        }
    }

    @Override
    public TypePiece visitUnary(Unary expression) {

        TypePiece operandType = expression.getRight().accept(this);

        Token operator = expression.getOperator();

        switch (operator.getType()) {

            case PLUS:
            case MINUS:

                if (!operandType.isNumeric()
                        && !operandType.isUnknown()) {

                    error(
                        operator,
                        "Unary arithmetic operator requires "
                            + "a numeric operand."
                    );
                }

                return operandType;

            case LOGICAL_NOT:

                if (!operandType.equals(TypePiece.BOOLEAN)
                        && !operandType.isUnknown()) {

                    error(
                        operator,
                        "Logical negation requires a boolean operand."
                    );
                }

                return TypePiece.BOOLEAN;

            default:
                return TypePiece.UNKNOWN;
        }
    }

    @Override
    public TypePiece visitBinary(Binary expression) {

        TypePiece left =
            expression.getLeft().accept(this);

        TypePiece right =
            expression.getRight().accept(this);

        Token operator = expression.getOperator();

        TokenType op = operator.getType();

        /*
        * Arithmetic operators.
        */
        switch (op) {

            case PLUS:
            case MINUS:
            case MULTIPLY:
            case DIVIDE:
            case MODULO:

                if (op == TokenType.PLUS
                        && left.equals(TypePiece.STRING)
                        && right.equals(TypePiece.STRING)) {

                    return TypePiece.STRING;
                }

                if (!left.isNumeric() || !right.isNumeric()) {

                    if (!left.isUnknown() && !right.isUnknown()) {

                        error(
                            operator,
                            "Arithmetic operators require numeric operands."
                        );
                    }

                    return TypePiece.UNKNOWN;
                }

                return left.equals(TypePiece.FLOAT)
                        || right.equals(TypePiece.FLOAT)
                    ? TypePiece.FLOAT
                    : TypePiece.INT;
        }

        /*
        * Relational operators.
        */
        switch (op) {

            case GREATER:
            case GREATER_EQUAL:
            case LESS:
            case LESS_EQUAL:

                if ((!left.isNumeric() || !right.isNumeric())
                        && !left.isUnknown()
                        && !right.isUnknown()) {

                    error(
                        operator,
                        "Relational operators require numeric operands."
                    );
                }

                return TypePiece.BOOLEAN;
        }

        /*
        * Equality operators.
        */
        switch (op) {

            case EQUAL:
            case NOT_EQUAL:

                if (!isAssignable(left, right)
                        && !isAssignable(right, left)) {

                    error(
                        operator,
                        "Incompatible operands for equality comparison: "
                            + left + " and " + right
                    );
                }

                return TypePiece.BOOLEAN;
        }

        /*
        * Logical operators.
        */
        switch (op) {

            case LOGICAL_AND:
            case LOGICAL_OR:

                if ((!left.equals(TypePiece.BOOLEAN)
                        || !right.equals(TypePiece.BOOLEAN))
                        && !left.isUnknown()
                        && !right.isUnknown()) {

                    error(
                        operator,
                        "Logical operators require boolean operands."
                    );
                }

                return TypePiece.BOOLEAN;
        }

        /*
        * Bitwise operators.
        */
        switch (op) {

            case BITWISE_AND:
            case BITWISE_OR:
            case SHIFT_LEFT:
            case SHIFT_RIGHT:

                if (!left.equals(Type.INT)
                        || !right.equals(Type.INT)) {

                    if (!left.isUnknown() && !right.isUnknown()) {

                        error(
                            operator,
                            "Bitwise operators require integer operands."
                        );
                    }
                }

                return TypePiece.INT;
        }

        return TypePiece.UNKNOWN;
    }

    @Override
    public TypePiece visitAssignment(Assignment expression) {

        Variable variable = (Variable) expression.getLeft();

        String name = variable.getIdentifier().getImage();

        Symbol symbol = currentScope.resolve(name);

        if (symbol == null) {

            error(
                variable.getIdentifier(),
                "Cannot assign to undefined variable: " + name
            );

            expression.getRight().accept(this);

            return TypePiece.UNKNOWN;
        }

        if (symbol instanceof BasicTypeSymbol) {

            if (!symbol.isMutable()) {

                error(
                    variable.getIdentifier(),
                    "Cannot assign to immutable variable: " + name
                );
            }
        }

        TypePiece valueType =
            expression.getRight().accept(this);

        TypePiece targetType = symbol.getType();

        if (!isAssignable(targetType, valueType)) {

            error(
                variable.getIdentifier(),
                "Cannot assign value of type "
                    + valueType + " to variable '"
                    + name + "' of type " + targetType
            );
        }

        return targetType;
    }

    @Override
    public Void visitBlock(Block block) {

        beginScope();

        for (Stmt statement : block.getStatements()) {
            statement.accept(this);
        }

        endScope();

        return null;
    }

    @Override
    public Void visitReturn(Return statement) {

        if (!insideFunction) {

            // @TODO: [Claude] Consider adding RETURN keyword token to `Return` statement object so error-reporting is richer with line number / column number
            // @FIXME: [Claude] Then, replace `null` in the `error(...)` method call with RETURN keyword token added to `Return` statement object
            error(
                null,
                "'retn' cannot be used outside a function."
            );
        }

        TypePiece actualType = TypePiece.VOID;
        Expr returnValue = statement.getValue();

        if (returnValue != null) {

            actualType = returnValue.accept(this);
        }

        if (!isAssignable(
                currentFunctionReturnType,
                actualType
        )) {

            // @TODO: [Claude] Consider adding RETURN keyword token to `Return` statement object so error-reporting is richer with line number / column number
            // @FIXME: [Claude] Then, replace `null` in the `error(...)` method call with RETURN keyword token added to `Return` statement object
            error(
                null,
                "Function expects return type "
                    + currentFunctionReturnType
                    + " but received " + actualType
            );
        }

        return null;
    }

    @Override
    public Void visitIf(If statement) {

        TypePiece conditionType =
            statement.getCondition().accept(this);

        if (!conditionType.equals(TypePiece.BOOLEAN)
                && !conditionType.isUnknown()) {

            // @TODO: [Claude] Consider adding IF keyword token to `If` statement object so error-reporting is richer with line number / column number
            // @FIXME: [Claude] Then, replace `null` in the `error(...)` method call with IF keyword token added to `If` statement object
            error(
                null,
                "An if condition must evaluate to boolean."
            );
        }

        statement.getIfBranch().accept(this);

        for (Stmt elif : statement.getElseIfBranches()) {
            elif.accept(this);
        }

        Stmt elseBranch = statement.getElseBranch();

        if (elseBranch != null) {
            elseBranch.accept(this);
        }

        return null;
    }

    @Override
    public Void visitWhile(While statement) {

        TypePiece conditionType =
            statement.getCondition().accept(this);

        if (!conditionType.equals(TypePiece.BOOLEAN)
                && !conditionType.isUnknown()) {
            
            // @TODO: [Claude] Consider adding WHILE keyword token to `While` statement object so error-reporting is richer with line number / column number
            // @FIXME: [Claude] Then, replace `null` in the `error(...)` method call with WHILE keyword token added to `While` statement object
            error(
                null,
                "While condition must be boolean."
            );
        }

        loopDepth++;

        statement.getBody().accept(this);

        loopDepth--;

        return null;
    }

    @Override
    public Void visitDoWhile(DoWhile statement) {

        loopDepth++;

        statement.getBody().accept(this);

        loopDepth--;

        TypePiece conditionType =
            statement.getCondition().accept(this);

        if (!conditionType.equals(TypePiece.BOOLEAN)
                && !conditionType.isUnknown()) {

            error(
                null,
                "Do-while condition must be boolean."
            );
        }

        return null;
    }

    @Override
    public TypePiece visitCallExpr(Call expression) {

        Token iden = expression.getIdentifier();

        String name = iden.getImage();

        CallableTypeSymbol function =
            symbolTable.resolveFunction(name);

        /*
        * Check every argument even when the function
        * does not exist, so we can report additional errors.
        */
        List<TypePiece> argumentTypes = new ArrayList<>();

        for (Expr argument : expression.getArguments()) {

            argumentTypes.add(
                argument.accept(this)
            );
        }

        if (function == null) {

            error(
                iden,
                "Undefined function: " + name
            );

            return TypePiece.UNKNOWN;
        }

        /*
        * Check argument count.
        */
        if (argumentTypes.size() != function.getArity()) {

            error(
                iden,
                "Function '" + name
                    + "' expects " + function.getArity()
                    + " argument(s), but received "
                    + argumentTypes.size()
            );

            return function.getReturnType();
        }

        /*
        * Check each argument.
        */
        for (int i = 0; i < argumentTypes.size(); i++) {

            TypePiece expected =
                function.getParameterTypes().get(i);

            TypePiece actual =
                argumentTypes.get(i);

            if (!isAssignable(expected, actual)) {

                error(
                    iden,
                    "Argument " + (i + 1)
                        + " of function '" + name
                        + "' expects " + expected
                        + " but received " + actual
                );
            }
        }

        return function.getReturnType();
    }

    @Override
    public TypePiece visitTrial(Trial expression) {

        Expr call = expression.getCallExpression();
        
        String name = call.getIdentifier().getImage();

        /*
        * Validate optional message prefix.
        */
        Expr prefix = expression.getPrefix();

        if (prefix != null) {

            TypePiece prefixType =
                prefix.accept(this);

            if (!prefixType.equals(TypePiece.STRING)
                    && !prefixType.isUnknown()) {

                error(
                    name,
                    "Trial expression prefix must be a string."
                );
            }
        }

        /*
        * Validate the function call.
        */
        TypePiece callType =
            call.accept(this);

        /*
        * Validate chains.
        */
        for (Trial.Chain chain : expression.getChains()) {

            TokenType chainType = chain.getType().getType();

            switch (chainType) {

                case EJECT_ON:
                case PANIC_ON:

                    Expr value = chain.getValue();

                    if (value != null) {

                        TypePiece handlerType =
                            value.accept(this);

                        /*
                        * The handler should resolve to a valid
                        * identifier or the special ## marker.
                        *
                        * Its exact semantics will be determined
                        * by the runtime/error-handling system.
                        */
                    }

                    break;

                case USE:

                    Stmt hook = chain.getHookBlock();

                    if (hook != null) {
                        hook.accept(this);
                    }

                    break;

                default:

                    error(
                        chain.getType(),
                        "Unsupported trial-expression chain."
                    );
            }
        }

        return callType;
    }

    @Override
    public Void visitSwitch(Switch statement) {

        TypePiece switchType =
            statement.getExpression().accept(this);

        switchDepth++;

        for (Switch.Case switchCase : statement.getCaseBranches()) {

            TypePiece caseType =
                switchCase.value().accept(this);

            if (!isAssignable(switchType, caseType)
                    && !isAssignable(caseType, switchType)) {

                error(
                    null,
                    "Switch case type " + caseType
                        + " is incompatible with switch expression "
                        + switchType
                );
            }

            beginScope();

            for (Stmt bodyStatement : switchCase.getBody()) {
                bodyStatement.accept(this);
            }

            endScope();
        }

        Stmt defaultBranch = statement.getDefaultBranch();

        if (defaultBranch != null) {
            defaultBranch.accept(this);
        }

        switchDepth--;

        return null;
    }

    @Override
    public Void visitFor(For statement) {

        beginScope();

        loopDepth++;

        Stmt init = statement.getInitializer()

        if (init != null) {
            init.accept(this);
        }

        Expr cond = statement.getCondition();

        if (cond != null) {

            TypePiece conditionType =
                cond.accept(this);

            if (!conditionType.equals(TypePiece.BOOLEAN)
                    && !conditionType.isUnknown()) {

                error(
                    null,
                    "For-loop condition must be boolean."
                );
            }
        }

        Expr incr = statement.getIncrement();

        if (incr != null) {
            incr.accept(this);
        }

        statement.getBody().accept(this);

        loopDepth--;

        endScope();

        return null;
    }

    @Override
    public Void visitDefer(Defer statement) {

        if (statement.hasExpressionSet()) {
            for (Expr expression : statement.getAttachedStatement().getExpressions()) {
                expression.accept(this);
            }
        }

        return null;
    }

    @Override
    public Void visitInvariants(
        Invariants statement
    ) {
        for (Expr expression : statement.getExpressions()) {

            TypePiece expressionType =
                expression.accept(this);

            if (!expressionType.equals(TypePiece.BOOLEAN)
                    && !expressionType.isUnknown()) {

            // @TODO: [Claude] Consider adding INVARIANTS keyword token to `Invariants` statement object so error-reporting is richer with line number / column number
            // @FIXME: [Claude] Then, replace `null` in the `error(...)` method call with INVARIANTS keyword token added to `Invariant` statement object
                error(
                    null,
                    "Invariant expression must evaluate to boolean."
                );
            }
        }

        return null;
    }

    @Override
    public Void visitBreak(Break statement) {

        if (loopDepth == 0 && switchDepth == 0) {

            error(
                null,
                "'break' must appear inside a loop or switch."
            );
        }

        return null;
    }

    @Override
    public Void visitContinue(Continue statement) {

        if (loopDepth == 0) {

            error(
                null,
                "'continue' must appear inside a loop."
            );
        }

        return null;
    }

    @Override
    public Void visitMain(MainBlock main) {

        boolean previousInsideFunction = insideFunction;

        insideFunction = false;

        beginScope();

        // @TODO: [Claude] Check `main.getParameters()` can affect type safety

        for (Stmt statement : main.getBody()) {
            statement.accept(this);
        }

        endScope();

        insideFunction = previousInsideFunction;

        return null;
    }

    @Override
    public Void visitExport(Export statement) {

        for (Token exported : statement.getMembers()) {

            String name = exported.getImage();

            Symbol symbol =
                symbolTable.getGlobalScope().resolveLocal(name);

            if (symbol == null) {

                error(
                    exported,
                    "Cannot export undefined global symbol: " + name
                );
            }
        }

        return null;
    }

    @Override
    public Void visitRequire(Stmt.Require statement) {
        return null;
    }

    @Override
    public Void visitModule(Stmt.Module statement) {
        return null;
    }
}