package com.codedev.antro.compiler.frontend.typing;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.codedev.antro.compiler.frontend.ast.StatementSubTreeResolver;
import com.codedev.antro.compiler.frontend.ast.rules.*;
import com.codedev.antro.compiler.frontend.ast.support.BasicTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.CallableTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ComplexTypeSymbol;
import com.codedev.antro.compiler.frontend.ast.support.EnumVariant;
import com.codedev.antro.compiler.frontend.ast.support.Symbol;
import com.codedev.antro.compiler.frontend.ast.support.semantics.LexicalScopeChain;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;
import com.codedev.antro.compiler.frontend.modules.CompilationUnit;
import com.codedev.antro.compiler.frontend.modules.RuntimeLibrary;
import com.codedev.antro.compiler.frontend.typing.TypePiece.Kind;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * Stage 1: scope/symbol resolution and type checking.
 *
 * Links every name to its declaration, gives every expression a type and 
 * checks the rules on types, errors (`->> .Err`) and build modes. The results 
 * go into a `SemanticModel`.
 */
public final class TypeChecker {

    private final List<CompilationUnit> units;
    private final RuntimeLibrary library;
    private final BuildMode mode;
    private final DiagnosticBag diagnostics;
    private final SemanticModel model = new SemanticModel();

    private CompilationUnit unit;
    private LexicalScopeChain currentScope;

    // @INFO: What surrounds the code that is being checked right now
    private CallableTypeSymbol currentFunction = null;
    private int loopDepth = 0;
    private int switchDepth = 0;
    private int useDepth = 0;
    private boolean insideDefer = false;
    private TypePiece useBlockType = null;
    private MatchResult matchResult = null;

    /** The type that the arms of a `match` agree on; null until the first arm settles it. */
    private static final class MatchResult {
        private TypePiece type;
        private final boolean valueUsed;

        private MatchResult(TypePiece type, boolean valueUsed) {
            this.type = type;
            this.valueUsed = valueUsed;
        }
    }

    /** Takes the place of a name that was declared with a problem. */
    private static final class InvalidSymbol extends Symbol {
        private InvalidSymbol(String name) {
            super(name, Symbol.Kind.INVALID, TypePiece.UNKNOWN);
        }
    }

    public TypeChecker(List<CompilationUnit> units, RuntimeLibrary library, BuildMode mode, DiagnosticBag diagnostics) {
        this.units = units;
        this.library = library;
        this.mode = mode;
        this.diagnostics = diagnostics;
    }

    /* =========================
       DIAGNOSTICS
       ========================= */

    private void error(Token token, String message) {
        diagnostics.error(unit.getFileName(), token, message);
    }

    private void error(Token token, String message, String help) {
        diagnostics.error(unit.getFileName(), token, message, help);
    }

    private void warning(Token token, String message, String help) {
        diagnostics.warning(unit.getFileName(), token, message, help);
    }

    /* =========================
       DECLARATIONS
       ========================= */

    public SemanticModel check() {
        /* @HINT: Declare every name before looking at any body, so that the order in a file does not matter */
        for (CompilationUnit next : units) {
            enter(next);
            for (Stmt definition : unit.getProgram().getDefinitions()) declareType(definition);
        }
        for (CompilationUnit next : units) {
            enter(next);
            for (Stmt definition : unit.getProgram().getDefinitions()) completeType(definition);
        }
        for (CompilationUnit next : units) {
            enter(next);
            for (Stmt definition : unit.getProgram().getDefinitions()) {
                if (definition instanceof Function function) declareFunction(function);
            }
        }
        for (CompilationUnit next : units) {
            enter(next);
            for (Stmt definition : unit.getProgram().getDefinitions()) {
                if (definition instanceof VariableDeclaration declaration) checkVariableDeclaration(declaration);
            }
            checkExports();
        }
        for (CompilationUnit next : units) {
            enter(next);
            for (Stmt definition : unit.getProgram().getDefinitions()) {
                if (definition instanceof Function function
                        && unit.getGlobalScope().resolveLocal(function.getName().getImage()) instanceof CallableTypeSymbol symbol
                        && symbol.getDefinition() == function) {
                    checkFunction(function, symbol);
                }
            }
            if (unit.getProgram().getMainBlock() != null) checkMain(unit.getProgram().getMainBlock());
        }
        return model;
    }

    private void enter(CompilationUnit next) {
        unit = next;
        currentScope = next.getGlobalScope();
    }

    private void beginScope() {
        currentScope = new LexicalScopeChain(currentScope);
    }

    private void endScope() {
        if (mode.isProduction()) {
            for (Symbol symbol : currentScope.getSymbols().values()) {
                if (symbol instanceof BasicTypeSymbol variable && !variable.isUsed()
                        && !variable.getName().startsWith("_")) {
                    error(variable.getToken(), "`" + variable.getName() + "` is never used",
                        "remove it, or start its name with `_`; `--build-mode=dev` allows it");
                }
            }
        }
        currentScope = currentScope.getParent();
    }

    private void define(String key, Symbol symbol, Token at) {
        if (!currentScope.define(key, symbol)) {
            error(at, "`" + key + "` is already defined in this scope");
        }
    }

    private void declareType(Stmt definition) {
        switch (definition) {
            case Struct struct -> {
                if (!struct.getTypeParameters().isEmpty()) {
                    declareUnsupported(struct.getName(), "generic types");
                    return;
                }
                define("." + struct.getName().getImage(),
                    new ComplexTypeSymbol(struct.getName().getImage(), Symbol.Kind.STRUCT, unit.getFileName()), struct.getName());
            }
            case Enumeration enumeration -> {
                if (!enumeration.getTypeParameters().isEmpty()) {
                    declareUnsupported(enumeration.getName(), "generic types");
                    return;
                }
                define("." + enumeration.getName().getImage(),
                    new ComplexTypeSymbol(enumeration.getName().getImage(), Symbol.Kind.ENUM, unit.getFileName()), enumeration.getName());
            }
            case Trait trait -> declareUnsupported(trait.getName(), "`trait` declarations");
            case Implementation implementation -> declareUnsupported(implementation.getName(), "`impl` blocks");
            default -> { }
        }
    }

    /* @TODO: Compile traits, implementations and generic types */
    private void declareUnsupported(Token name, String what) {
        define("." + name.getImage(), new InvalidSymbol(name.getImage()), name);
        error(name, what + " are parsed but cannot be compiled yet");
    }

    private void completeType(Stmt definition) {
        if (definition instanceof Struct struct
                && currentScope.resolveLocal("." + struct.getName().getImage()) instanceof ComplexTypeSymbol symbol
                && symbol.getMembers().isEmpty()) {
            for (FieldDeclaration field : struct.getFields()) {
                if (!symbol.defineMember(field.name().getImage(), resolveType(field.type()))) {
                    error(field.name(), "the field `" + field.name().getImage() + "` is declared twice");
                }
            }
        }

        if (definition instanceof Enumeration enumeration
                && currentScope.resolveLocal("." + enumeration.getName().getImage()) instanceof ComplexTypeSymbol symbol
                && symbol.getVariants().isEmpty()) {
            for (EnumItem item : enumeration.getItems()) {
                List<String> names = new ArrayList<>();
                List<TypePiece> types = new ArrayList<>();
                for (TypeRef type : item.types()) types.add(resolveType(type));
                for (FieldDeclaration field : item.fields()) {
                    if (names.contains(field.name().getImage())) {
                        error(field.name(), "the field `" + field.name().getImage() + "` is declared twice");
                    }
                    names.add(field.name().getImage());
                    types.add(resolveType(field.type()));
                }

                Long value = null;
                if (item.value() != null) {
                    checkExpression(item.value(), null);
                    if (model.getConstant(item.value()) instanceof Long number) {
                        value = number;
                    } else {
                        error(item.value().getAnchor(), "the value of an enum item has to be a whole number that is known while compiling");
                    }
                }

                EnumVariant variant = new EnumVariant(symbol, item.name().getImage(), symbol.getVariants().size(),
                    item.isPublic(), List.copyOf(names), List.copyOf(types), value);
                if (!symbol.defineVariant(variant)) {
                    error(item.name(), "the item `" + item.name().getImage() + "` is declared twice");
                }
            }
        }
    }

    private CallableTypeSymbol declareFunction(Function function) {
        List<TypePiece> parameters = new ArrayList<>();
        for (Parameter parameter : function.getParameters()) {
            if (parameter.type() == null && mode.isProduction()) {
                error(parameter.name(), "the parameter `" + parameter.name().getImage() + "` has no type",
                    "`--build-mode=prod` needs a type on every declaration");
            }
            parameters.add(parameter.type() == null ? TypePiece.ANY : resolveType(parameter.type()));
        }

        CallableTypeSymbol symbol = new CallableTypeSymbol(
            function.getName().getImage(), parameters,
            resolveReturnType(function.getReturnSignature(), function.getBody(), function.getName()),
            function.getReturnSignature().ejects(), function, unit.getFileName(), null
        );
        define(function.getName().getImage(), symbol, function.getName());
        return symbol;
    }

    private TypePiece resolveReturnType(ReturnSignature signature, Block body, Token name) {
        if (signature.isVoid()) return TypePiece.VOID;
        if (signature.type() != null) return resolveType(signature.type());

        /* @HINT: Without a type, a function that returns something returns `.any` */
        if (!returnsValue(body)) return TypePiece.VOID;
        if (mode.isProduction()) {
            error(name, "`" + name.getImage() + "` returns a value but has no return type",
                "`--build-mode=prod` needs a return type here");
        }
        return TypePiece.ANY;
    }

    private boolean returnsValue(Block body) {
        boolean[] found = new boolean[1];
        new StatementSubTreeResolver() {
            @Override
            public Void visitReturn(Return stmt) {
                found[0] |= stmt.getOwner() == ReturnOwner.FUNCTION && stmt.getValue() != null;
                return super.visitReturn(stmt);
            }

            @Override
            public Void visitFunction(Function stmt) {
                return null; // @HINT: the `retn` of a local function is its own
            }
        }.visitBlock(body);
        return found[0];
    }

    private void checkExports() {
        if (unit.getProgram().getExport() == null) return;

        for (Token item : unit.getProgram().getExport().getItems()) {
            if (item.getType() == TokenType.STAR) continue;
            String name = item.getImage();
            if (unit.getGlobalScope().resolveLocal(name) == null
                    && !(unit.getGlobalScope().resolveLocal("." + name) instanceof ComplexTypeSymbol)) {
                error(item, "cannot export `" + name + "` because this file does not define it");
            }
        }
    }

    /* =========================
       NAMES
       ========================= */

    /**
     * Find a name in the scopes around the current code, and then in what 
     * the required files export.
     */
    private Symbol resolveName(String name, Token at) {
        Symbol symbol = currentScope.resolve(name);
        if (symbol != null) return symbol;

        CompilationUnit found = null;
        for (CompilationUnit.Import imported : unit.getImports()) {
            if (imported.unit() == null || imported.alias() != null || imported.unit() == found) continue;

            Symbol candidate = imported.unit().getGlobalScope().resolveLocal(name);
            if (candidate == null || !imported.unit().exports(name)) continue;
            if (symbol != null) {
                error(at, "`" + name + "` is exported by both " + found.getFileName() + " and "
                    + imported.unit().getFileName(), "give one of them a name with `require: \"...\" as name;`");
                return symbol;
            }
            symbol = candidate;
            found = imported.unit();
        }
        return symbol;
    }

    private String helpForMissing(String name) {
        for (CompilationUnit.Import imported : unit.getImports()) {
            if (imported.unit() != null && imported.unit().getGlobalScope().resolveLocal(name) != null) {
                return imported.unit().getFileName() + " defines it but does not export it";
            }
        }
        return null;
    }

    private TypePiece resolveType(TypeRef annotation) {
        TypePiece type = resolveBaseType(annotation);

        if (!type.isUnknown()) {
            for (long maximum : annotation.dimensions()) type = TypePiece.array(type, maximum);
            if (annotation.reference()) type = type.asNullable();
        }
        model.setWrittenType(annotation, type);
        return type;
    }

    private TypePiece resolveBaseType(TypeRef annotation) {
        Token name = annotation.name();

        if (name.getType() == TokenType.TYPE_ARR) {
            if (annotation.arguments().size() != 1) {
                error(name, "`.arr` needs the type of its elements", "write it as `.arr<.int>` or `.int[]`");
                return TypePiece.UNKNOWN;
            }
            TypePiece element = resolveType(annotation.arguments().get(0));
            return element.isUnknown() ? element : TypePiece.array(element, -1);
        }

        if (!annotation.arguments().isEmpty()) {
            error(name, "`" + name.getImage() + "` does not take a type between `<` and `>`");
            return TypePiece.UNKNOWN;
        }

        return switch (name.getType()) {
            case TYPE_INT -> TypePiece.INT;
            case TYPE_LONG -> TypePiece.LONG;
            case TYPE_ULONG -> TypePiece.UINT64;
            case TYPE_FLT -> TypePiece.FLOAT;
            case TYPE_DBL -> TypePiece.DOUBLE;
            case TYPE_CHAR -> TypePiece.CHAR;
            case TYPE_BYTE -> TypePiece.UINT8;
            case TYPE_STR -> TypePiece.STRING;
            case TYPE_BOOL -> TypePiece.BOOLEAN;
            case TYPE_NIL -> TypePiece.NIL;
            case TYPE_ERR -> TypePiece.ERROR;
            case TYPE_ANY -> TypePiece.ANY;
            case TYPE_ANYNUMBER -> TypePiece.ANY_NUMBER;
            case TYPE_ANYPOINTER -> TypePiece.ANY_POINTER;
            case TYPE_ANYSTRUCT -> TypePiece.ANY_STRUCT;
            case TYPE_ANYARRAY -> TypePiece.ANY_ARRAY;
            case TYPE_UINT -> switch (name.getImage()) {
                case ".uint8" -> TypePiece.UINT8;
                case ".uint16" -> TypePiece.UINT16;
                case ".uint32" -> TypePiece.UINT32;
                default -> TypePiece.UINT64;
            };
            case TYPE_FILE -> {
                /* @TODO: Give `.File` a meaning once files can be kept open */
                error(name, "`.File` values cannot be compiled yet",
                    "`UNSAFE_readFile` and `UNSAFE_writeFile` in \"sys.module/io\" work with a path");
                yield TypePiece.UNKNOWN;
            }
            case IDENTIFIER -> {
                error(name, "unknown type `" + name.getImage() + "`", "types start with a dot, as in `.int`");
                yield TypePiece.UNKNOWN;
            }
            default -> {
                Symbol symbol = resolveName(name.getImage(), name);
                if (symbol instanceof ComplexTypeSymbol) yield symbol.getType();
                if (symbol == null) {
                    String help = switch (name.getImage()) {
                        case ".any_number" -> "did you mean `.anynumber`?";
                        case ".any_pointer" -> "did you mean `.anypointer`?";
                        case ".string" -> "did you mean `.str`?";
                        case ".boolean" -> "did you mean `.bool`?";
                        default -> helpForMissing(name.getImage());
                    };
                    error(name, "unknown type `" + name.getImage() + "`", help);
                }
                yield TypePiece.UNKNOWN;
            }
        };
    }

    /* =========================
       FUNCTIONS
       ========================= */

    private void checkFunction(Function function, CallableTypeSymbol symbol) {
        if (mode.isProduction() && !hasGuard(function.getBody())) {
            error(function.getName(), "`" + function.getName().getImage() + "` has no `guard` block",
                "`--build-mode=prod` needs invariants in every function");
        }
        model.addFunction(new SemanticModel.FunctionBody(symbol, function, null, unit));
        checkBody(symbol, function.getParameters(), function.getBody());
    }

    private boolean hasGuard(Block body) {
        boolean[] found = new boolean[1];
        new StatementSubTreeResolver() {
            @Override
            public Void visitInvariants(Invariants stmt) {
                found[0] = true;
                return null;
            }
        }.visitBlock(body);
        return found[0];
    }

    private void checkMain(MainBlock main) {
        if (!main.getParameters().isEmpty()) {
            error(main.getParameters().get(0).name(), "`begin` takes no parameters",
                "write `begin: (void)`; `args()` in \"sys.module/os\" gives the command-line arguments");
        }
        TypePiece result = main.getReturnSignature().type() == null
            ? TypePiece.VOID : resolveType(main.getReturnSignature().type());
        if (!result.isUnknown() && !result.is(Kind.VOID) && !result.is(Kind.INT)) {
            error(main.getReturnSignature().type().name(), "`begin` can only return `void` or an `.int` exit code");
        }

        CallableTypeSymbol symbol = new CallableTypeSymbol(
            "begin", List.of(), result, main.getReturnSignature().ejects(), null, unit.getFileName(), null
        );
        model.addFunction(new SemanticModel.FunctionBody(symbol, null, main, unit));
        checkBody(symbol, List.of(), main.getBody());
    }

    private void checkBody(CallableTypeSymbol symbol, List<Parameter> parameters, Block body) {
        CallableTypeSymbol outerFunction = currentFunction;
        int outerLoops = loopDepth, outerSwitches = switchDepth, outerUses = useDepth;
        boolean outerDefer = insideDefer;
        TypePiece outerUse = useBlockType;
        MatchResult outerMatch = matchResult;

        currentFunction = symbol;
        loopDepth = switchDepth = useDepth = 0;
        insideDefer = false;

        beginScope();
        for (int index = 0; index < parameters.size(); index++) {
            Parameter parameter = parameters.get(index);
            BasicTypeSymbol variable = new BasicTypeSymbol(
                parameter.name(), symbol.getParameterTypes().get(index), true, true, symbol
            );
            define(variable.getName(), variable, parameter.name());
            model.setDeclaration(parameter, variable);
        }
        checkStatements(body.getStatements());
        endScope();

        currentFunction = outerFunction;
        loopDepth = outerLoops;
        switchDepth = outerSwitches;
        useDepth = outerUses;
        insideDefer = outerDefer;
        useBlockType = outerUse;
        matchResult = outerMatch;
    }

    /* =========================
       STATEMENTS
       ========================= */

    private void checkStatements(List<Stmt> statements) {
        for (Stmt statement : statements) checkStatement(statement);
    }

    private void checkBlock(Block block) {
        beginScope();
        checkStatements(block.getStatements());
        endScope();
    }

    private void checkStatement(Stmt statement) {
        switch (statement) {
            case VariableDeclaration declaration -> checkVariableDeclaration(declaration);
            case ExpressionSet set -> {
                for (Expr expression : set.getExpressions()) {
                    if (expression instanceof Trial || expression instanceof Match || expression instanceof Call) {
                        model.markValueUnused(expression);
                    }
                    checkExpression(expression, null);
                }
            }
            case Block block -> checkBlock(block);
            case If branch -> {
                checkCondition(branch.getCondition());
                checkBlock(branch.getIfBranch());
                for (If elseIf : branch.getElseIfBranches()) checkStatement(elseIf);
                if (branch.getElseBranch() != null) checkBlock(branch.getElseBranch());
            }
            case While loop -> {
                checkCondition(loop.getCondition());
                checkLoopBody(loop.getBody());
            }
            case DoWhile loop -> {
                checkLoopBody(loop.getBody());
                checkCondition(loop.getCondition());
            }
            case For loop -> {
                beginScope();
                if (loop.getInitializer() != null) checkStatement(loop.getInitializer());
                if (loop.getCondition() != null) checkCondition(loop.getCondition());
                if (loop.getIncrement() != null) checkExpression(loop.getIncrement(), null);
                checkLoopBody(loop.getBody());
                endScope();
            }
            case ForIn loop -> checkForIn(loop);
            case Switch branches -> checkSwitch(branches);
            case Function function -> {
                CallableTypeSymbol symbol = declareFunction(function);
                checkFunction(function, symbol);
            }
            case Struct struct -> {
                declareType(struct);
                completeType(struct);
            }
            case Enumeration enumeration -> {
                declareType(enumeration);
                completeType(enumeration);
            }
            case Trait trait -> declareType(trait);
            case Return result -> checkReturn(result);
            case Break stop -> {
                if (loopDepth == 0 && switchDepth == 0) {
                    error(stop.getToken(), "`break` can only be used inside a loop or a `switch`");
                }
            }
            case Continue next -> {
                if (loopDepth == 0) error(next.getToken(), "`continue` can only be used inside a loop");
            }
            case PanicOn panic -> {
                checkErrorVariable(panic.getErrorVariable());
                boolean allowed = useDepth > 0 || currentFunction.getDefinition() == null
                    || currentFunction.getName().startsWith("FATAL_")
                    || currentFunction.getName().startsWith("UNSTABLE_FATAL_");
                if (mode.isProduction() && !allowed) {
                    error(panic.getToken(), "`panic_on` can only be used in a `use` block, in `begin` or in a `FATAL_` function",
                        "`--build-mode=dev` allows it anywhere");
                }
            }
            case EjectOn eject -> {
                checkErrorVariable(eject.getErrorVariable());
                checkCanEject(eject.getToken());
            }
            case Defer defer -> {
                if (loopDepth > 0) {
                    error(defer.getToken(), "`defer` cannot be used inside a loop",
                        "move the body of the loop into a function of its own");
                }
                boolean outer = insideDefer;
                int outerLoops = loopDepth, outerSwitches = switchDepth;
                insideDefer = true;
                loopDepth = switchDepth = 0;
                checkBlock(defer.getBody());
                insideDefer = outer;
                loopDepth = outerLoops;
                switchDepth = outerSwitches;
            }
            case Invariants guard -> checkBlock(guard.getBody());
            case Pause pause -> {
                beginScope();
                BasicTypeSymbol caught = new BasicTypeSymbol(pause.getErrorName(), TypePiece.ERROR, true, true, currentFunction);
                caught.markUsed();
                define(caught.getName(), caught, pause.getErrorName());
                model.setDeclaration(pause, caught);
                checkStatements(pause.getBody().getStatements());
                endScope();
            }
            case Synchronize sync -> {
                if (sync.getTarget() != null) checkExpression(sync.getTarget(), null);
            }
            default -> throw new IllegalStateException("Unexpected statement: " + statement.getClass().getSimpleName());
        }
    }

    private void checkLoopBody(Block body) {
        loopDepth++;
        checkBlock(body);
        loopDepth--;
    }

    private void checkCondition(Expr condition) {
        TypePiece type = checkExpression(condition, TypePiece.BOOLEAN);
        requireAssignable(condition, type, TypePiece.BOOLEAN, "a condition");
    }

    private void checkErrorVariable(Variable variable) {
        TypePiece type = checkExpression(variable, null);
        if (!type.isUnknown() && !type.is(Kind.ERROR)) {
            error(variable.getAnchor(), "expected an `.Err` value, but `" + variable.getIdentifier().getImage() + "` is `" + type + "`");
        }
    }

    private void checkCanEject(Token at) {
        if (insideDefer) {
            error(at, "a `defer` block cannot eject an error, because the function is already ending",
                "handle the error in a `use` block that does not eject");
        } else if (!currentFunction.canEject()) {
            error(at, "`" + currentFunction.getName() + "` ejects an error but its signature does not say so",
                "add `->> .Err` after its return type, or handle the error in a `use` block");
        }
    }

    private void checkVariableDeclaration(VariableDeclaration statement) {
        boolean isMutable = statement.getKeyword().getType() == TokenType.VAR;

        for (Declarator declarator : statement.getDeclarators()) {
            TypePiece declared = declarator.type() == null ? null : resolveType(declarator.type());
            EnumVariant variant = declarator.variant() == null ? null : resolveVariant(declared, declarator.variant());
            boolean isGlobal = currentFunction == null;

            TypePiece type = declared;
            Object constant = null;

            if (declarator.value() != null) {
                TypePiece actual = checkInitializer(declarator.value(), declared, variant);
                constant = model.getConstant(declarator.value());

                if (declared != null) {
                    requireAssignable(declarator.value(), actual, declared, "`" + declarator.name().getImage() + "`");
                } else if (actual.is(Kind.VOID)) {
                    error(declarator.value().getAnchor(), "this call returns nothing, so it cannot be stored");
                    type = TypePiece.UNKNOWN;
                } else if (actual.is(Kind.NIL)) {
                    error(declarator.name(), "the type of `" + declarator.name().getImage() + "` cannot be told from `null`",
                        "add the type after the name, as in `" + declarator.name().getImage() + " .any`");
                    type = TypePiece.UNKNOWN;
                } else {
                    type = actual;
                }
                if (declared == null && mode.isProduction() && constant == null && !isRuntimeCall(declarator.value())) {
                    error(declarator.name(), "`" + declarator.name().getImage() + "` has no type",
                        "`--build-mode=prod` needs a type unless the value is a literal or comes from the standard library");
                }
                if (statement.getKeyword().getType() == TokenType.DEF && constant == null && !type.isUnknown()) {
                    error(declarator.value().getAnchor(), "the value of a `def` constant has to be known while compiling",
                        "use `const` for a value that is worked out when the program starts");
                }
            } else {
                if (isGlobal) {
                    error(declarator.name(), "`" + declarator.name().getImage() + "` needs a value");
                }
                if (declared == null && mode.isProduction()) {
                    error(declarator.name(), "`" + declarator.name().getImage() + "` has no type",
                        "`--build-mode=prod` needs a type on every declaration");
                }
            }

            BasicTypeSymbol symbol = new BasicTypeSymbol(
                declarator.name(), type, isMutable, declarator.value() != null, currentFunction
            );
            if (!isMutable) symbol.setConstantValue(constant);
            symbol.setVariant(variant);
            define(symbol.getName(), symbol, declarator.name());
            model.setDeclaration(declarator, symbol);
        }
    }

    private boolean isRuntimeCall(Expr expression) {
        Expr call = expression instanceof Trial trial ? trial.getCallExpression() : expression;
        return call instanceof Call && model.getCall(call) != null && model.getCall(call).getBinding() != null;
    }

    /**
     * Check a value for a variable that is declared to hold one enum item
     * (`of X`). A literal without a name is then a value of that item.
     */
    private TypePiece checkInitializer(Expr value, TypePiece declared, EnumVariant variant) {
        if (variant == null) return checkExpression(value, declared);

        if (value instanceof StructLiteral literal && literal.getTypeName() == null) {
            return checkPayload(literal, literal.getFields(), literal.getBracket(), variant);
        }
        TypePiece type = checkExpression(value, declared);
        if (!type.isUnknown() && model.getVariant(value) != variant) {
            error(value.getAnchor(), "expected the enum item `" + variant.owner().getName() + ":" + variant.name() + "`");
        }
        return type;
    }

    private EnumVariant resolveVariant(TypePiece type, Token name) {
        if (type == null || type.isUnknown()) return null;
        if (!type.is(Kind.ENUM)) {
            error(name, "`" + type + "` is not an enum, so it has no item `" + name.getImage() + "`");
            return null;
        }
        EnumVariant variant = type.getDeclaration().resolveVariant(name.getImage());
        if (variant == null) {
            error(name, "the enum `" + type + "` has no item `" + name.getImage() + "`",
                "its items are " + String.join(", ", type.getDeclaration().getVariants().keySet()));
        } else if (!variant.isPublic() && !type.getDeclaration().getFileName().equals(unit.getFileName())) {
            error(name, "the enum item `" + name.getImage() + "` is private to " + type.getDeclaration().getFileName());
        }
        return variant;
    }

    private void checkForIn(ForIn loop) {
        TypePiece item;
        TypePiece iterable = checkExpression(loop.getIterable(), null);

        if (loop.getRangeEnd() != null) {
            TypePiece end = checkExpression(loop.getRangeEnd(), null);
            item = commonNumber(loop.getIterable(), iterable, loop.getRangeEnd(), end);
            if (item == null || !item.isInteger()) {
                if (!iterable.isUnknown() && !end.isUnknown()) {
                    error(loop.getToken(), "a range needs two whole numbers, but this is `" + iterable + "` to `" + end + "`");
                }
                item = TypePiece.UNKNOWN;
            }
        } else if (iterable.isInteger() || iterable.isUnknown()) {
            item = iterable;
        } else if (iterable.is(Kind.ARRAY)) {
            item = iterable.getElementType();
        } else {
            error(loop.getIterable().getAnchor(), "cannot loop over a value of type `" + iterable + "`",
                "use an array, or a range such as `0..8`");
            item = TypePiece.UNKNOWN;
        }

        beginScope();
        BasicTypeSymbol symbol = new BasicTypeSymbol(loop.getIdentifier(), item, false, true, currentFunction);
        define(symbol.getName(), symbol, loop.getIdentifier());
        model.setDeclaration(loop, symbol);
        checkLoopBody(loop.getBody());
        endScope();
    }

    private void checkSwitch(Switch statement) {
        TypePiece subject = checkExpression(statement.getExpression(), null);
        Set<Object> seen = new HashSet<>();

        switchDepth++;
        for (SwitchCase branch : statement.getCaseBranches()) {
            for (Expr label : branch.labels()) {
                TypePiece type = checkExpression(label, subject);
                checkComparable(label.getAnchor(), statement.getExpression(), subject, label, type);

                Object constant = model.getConstant(label);
                if (constant != null && !seen.add(constant)) {
                    error(label.getAnchor(), "this `case` value is used twice");
                }
            }
            checkBlock(branch.body());
        }
        if (statement.getDefaultBranch() != null) checkBlock(statement.getDefaultBranch());
        switchDepth--;
    }

    private void checkReturn(Return statement) {
        Token at = statement.getToken();

        switch (statement.getOwner()) {
            case FUNCTION -> {
                if (insideDefer) {
                    error(at, "a `defer` block cannot use `retn`, because the function is already ending");
                    return;
                }
                checkReturnedValue(statement, currentFunction.getReturnType(), "`" + currentFunction.getName() + "`");
            }
            case USE_BLOCK -> checkReturnedValue(statement, useBlockType, "this call");
            case MATCH_ARM -> {
                if (statement.getValue() == null) {
                    if (matchResult.valueUsed) error(at, "this `match` item has to give a value");
                    return;
                }
                settleMatch(statement.getValue(), checkExpression(statement.getValue(), matchResult.type));
            }
        }
    }

    private void checkReturnedValue(Return statement, TypePiece expected, String owner) {
        if (statement.getValue() == null) {
            if (!expected.is(Kind.VOID) && !expected.isUnknown()) {
                error(statement.getToken(), owner + " has to return a value of type `" + expected + "`");
            }
            return;
        }

        TypePiece actual = checkExpression(statement.getValue(), expected);
        if (expected.is(Kind.VOID)) {
            error(statement.getValue().getAnchor(), owner + " returns nothing, so `retn` cannot have a value here");
            return;
        }
        requireAssignable(statement.getValue(), actual, expected, "the return value");
    }

    /* =========================
       ASSIGNABILITY
       ========================= */

    /**
     * Check that a value can be stored where another type is expected.
     *
     * @HINT: What is allowed:
     *   - the same type, or `null` where the type can hold it
     *   - a value known while compiling that fits (e.g., `200` in `.uint8`)
     *   - a number that fits without losing anything (`--build-mode=dev` only)
     *   - anything in a dynamic type (`.any`), and back again with a check when 
     *     the program runs (`--build-mode=dev` only)
     */
    private boolean requireAssignable(Expr value, TypePiece source, TypePiece target, String where) {
        if (source.isUnknown() || target.isUnknown() || source.equals(target)) return true;
        Token at = value.getAnchor();

        if (source.is(Kind.VOID)) {
            error(at, "this call returns nothing, but " + where + " needs a value of type `" + target + "`");
            return false;
        }

        if (source.is(Kind.NIL)) {
            if (target.canBeNull()) return true;
            error(at, where + " is `" + target + "`, which cannot be null",
                target.isDynamic() || target.isNumeric() || target.is(Kind.BOOLEAN) ? null
                    : "write the type as `&" + target + "` to allow null");
            return false;
        }

        if (target.isSameApartFromNull(source)) {
            if (!source.canBeNull() || target.canBeNull()) return true;
            error(at, where + " is `" + target + "`, but this value can be null",
                "compare it with `null` first, or write the type as `&" + target + "`");
            return false;
        }

        Object constant = model.getConstant(value);
        if (constant != null && fits(constant, target)) return true;

        if (constant instanceof Long number && target.isInteger()) {
            error(at, "the number " + number + " does not fit in `" + target + "`");
            return false;
        }

        if (target.isDynamic()) {
            boolean accepted = switch (target.getKind()) {
                case ANY -> true;
                case ANY_NUMBER -> source.isNumeric();
                case ANY_POINTER -> !source.isNumeric() && !source.is(Kind.BOOLEAN);
                case ANY_STRUCT -> source.is(Kind.STRUCT);
                default -> source.is(Kind.ARRAY);
            };
            if (accepted || source.is(Kind.ANY)) {
                return target.is(Kind.ANY) || !source.isDynamic() || requireDevelopment(at, source, target);
            }
        } else if (source.isDynamic()) {
            boolean possible = switch (source.getKind()) {
                case ANY -> true;
                case ANY_NUMBER -> target.isNumeric();
                case ANY_POINTER -> !target.isNumeric() && !target.is(Kind.BOOLEAN);
                case ANY_STRUCT -> target.is(Kind.STRUCT);
                default -> target.is(Kind.ARRAY);
            };
            if (possible && !target.is(Kind.ERROR_CONTEXT)) return requireDevelopment(at, source, target);
        } else if (target.canWidenFrom(source)) {
            return requireDevelopment(at, source, target);
        }

        String help = null;
        if (source.isNumeric() && target.isNumeric()) {
            help = source.isFloating() && target.isInteger()
                ? "this would drop part of the number; `UNSAFE_toInt` in \"sys.module/math\" does it on purpose"
                : "this could change the number";
        } else if (target.is(Kind.STRING)) {
            help = "put it in a formatted string, as in f\"{value}\"";
        }
        error(at, where + " is `" + target + "`, but this value is `" + source + "`", help);
        return false;
    }

    private boolean requireDevelopment(Token at, TypePiece source, TypePiece target) {
        if (!mode.isProduction()) return true;
        error(at, "this changes the type from `" + source + "` to `" + target + "` without saying so",
            "`--build-mode=prod` does not allow implicit type coercion");
        return false;
    }

    private boolean fits(Object constant, TypePiece target) {
        return TypeRules.fits(constant, target);
    }

    /**
     * The type in which two numbers can be used together, or null.
     */
    private TypePiece commonNumber(Expr left, TypePiece leftType, Expr right, TypePiece rightType) {
        Object leftConstant = model.getConstant(left);
        Object rightConstant = model.getConstant(right);
        TypePiece common = TypeRules.commonNumber(leftType, leftConstant, rightType, rightConstant);

        boolean leftChanges = common != null && !common.equals(leftType) && leftConstant == null;
        boolean rightChanges = common != null && !common.equals(rightType) && rightConstant == null;
        if (leftChanges) requireDevelopment(left.getAnchor(), leftType, common);
        if (rightChanges) requireDevelopment(right.getAnchor(), rightType, common);
        return common;
    }

    /* =========================
       EXPRESSIONS
       ========================= */

    /**
     * @param expected the type that the surrounding code wants, or null. It 
     * only helps to understand literals; the caller still checks the result.
     */
    private TypePiece checkExpression(Expr expression, TypePiece expected) {
        TypePiece type = switch (expression) {
            case Literal literal -> checkLiteral(literal);
            case FormattedString text -> {
                for (Expr part : text.getParts()) {
                    if (checkExpression(part, null).is(Kind.VOID)) {
                        error(part.getAnchor(), "this call returns nothing, so it cannot be part of a string");
                    }
                }
                yield TypePiece.STRING;
            }
            case Variable variable -> checkVariable(variable);
            case FieldAccess access -> checkFieldAccess(access);
            case Index index -> checkIndex(index);
            case Unary unary -> checkUnary(unary);
            case Binary binary -> checkBinary(binary);
            case Assignment assignment -> checkAssignment(assignment);
            case Ternary ternary -> checkTernary(ternary, expected);
            case Call call -> {
                TypePiece result = checkCall(call);
                CallableTypeSymbol symbol = model.getCall(call);
                if (symbol != null && symbol.canEject()) {
                    String fatal = symbol.getName().replaceFirst("^UNSAFE_", "FATAL_");
                    boolean hasFatal = !fatal.equals(symbol.getName())
                        && (symbol.getBinding() != null || currentScope.resolve(fatal) != null);
                    error(call.getIdentifier(), "unhandled error from `" + symbol.getName() + "`; this call can eject an `.Err`",
                        "add `-> eject_on <error>` after it" + (hasFatal ? ", or call `" + fatal + "` to panic instead" : ""));
                }
                yield result;
            }
            case Trial trial -> checkTrial(trial);
            case ArrayLiteral array -> checkArrayLiteral(array, expected);
            case StructLiteral literal -> checkStructLiteral(literal, expected);
            case Match match -> checkMatch(match, expected);
            default -> throw new IllegalStateException("Unexpected expression: " + expression.getClass().getSimpleName());
        };
        model.setType(expression, type);
        return type;
    }

    private TypePiece checkLiteral(Literal literal) {
        model.setConstant(literal, literal.getValue());
        return switch (literal.getFormat()) {
            case ".int" -> TypePiece.INT;
            case ".long" -> TypePiece.LONG;
            case ".double" -> TypePiece.DOUBLE;
            case ".bool" -> TypePiece.BOOLEAN;
            case ".nil" -> TypePiece.NIL;
            default -> TypePiece.STRING;
        };
    }

    private TypePiece checkVariable(Variable variable) {
        Token name = variable.getIdentifier();
        Symbol symbol = resolveName(name.getImage(), name);

        if (symbol instanceof BasicTypeSymbol found) {
            found.markUsed();
            if (found.isGlobal() && insideDefer) {
                error(name, "a `defer` block cannot use the global `" + name.getImage() + "`",
                    "copy it into a local variable before the `defer`");
            }
            if (!found.isGlobal() && found.getOwner() != currentFunction) {
                /* @TODO: Closures */
                error(name, "a local function cannot use `" + name.getImage() + "` from the function around it yet",
                    "pass it as a parameter");
            }
            model.setVariable(variable, found);
            model.setConstant(variable, found.getConstantValue());
            return found.getType() == null ? TypePiece.UNKNOWN : found.getType();
        }

        if (symbol instanceof InvalidSymbol) return TypePiece.UNKNOWN;
        if (symbol instanceof CallableTypeSymbol) {
            error(name, "`" + name.getImage() + "` is a function; call it with `call: " + name.getImage() + "(...)`");
            return TypePiece.UNKNOWN;
        }
        if (resolveName("." + name.getImage(), name) != null) {
            error(name, "`" + name.getImage() + "` is a type, not a value");
            return TypePiece.UNKNOWN;
        }
        error(name, "`" + name.getImage() + "` is not defined", helpForMissing(name.getImage()));
        return TypePiece.UNKNOWN;
    }

    /**
     * The enum that an expression names (e.g., `ShipState` in
     * `ShipState:SINK`), or null when it is an ordinary value.
     */
    private ComplexTypeSymbol namedType(Expr expression, Symbol.Kind kind) {
        if (!(expression instanceof Variable variable)) return null;
        Token name = variable.getIdentifier();
        if (currentScope.resolve(name.getImage()) != null) return null;

        return resolveName("." + name.getImage(), name) instanceof ComplexTypeSymbol symbol && symbol.getKind() == kind
            ? symbol : null;
    }

    private EnumVariant namedVariant(Expr expression) {
        if (!(expression instanceof FieldAccess access)) return null;
        ComplexTypeSymbol owner = namedType(access.getTarget(), Symbol.Kind.ENUM);
        return owner == null ? null : resolveVariant(owner.getType(), access.getField());
    }

    private TypePiece checkFieldAccess(FieldAccess access) {
        Token field = access.getField();

        /* @HINT: `ShipState:SINK` makes an enum value */
        if (namedType(access.getTarget(), Symbol.Kind.ENUM) != null) {
            EnumVariant variant = namedVariant(access);
            if (variant == null) return TypePiece.UNKNOWN;
            if (!variant.types().isEmpty() && variant.value() == null) {
                error(field, "the enum item `" + variant.name() + "` needs its values",
                    "write them between `[` and `]` after the name");
            }
            for (TypePiece type : variant.types()) {
                if (!type.canBeNull() && !type.isNumeric() && !type.is(Kind.BOOLEAN) && !type.is(Kind.STRING) && !type.isUnknown()) {
                    error(field, "the enum item `" + variant.name() + "` needs its values, because `" + type + "` has no empty value",
                        "write them between `[` and `]` after the name");
                    break;
                }
            }
            model.setVariant(access, variant);
            return variant.owner().getType();
        }

        /* @HINT: `module:NAME` reaches a constant of a file required with `as module` */
        if (access.getTarget() instanceof Variable prefix && currentScope.resolve(prefix.getIdentifier().getImage()) == null) {
            CompilationUnit.Import aliased = findAlias(prefix.getIdentifier().getImage());
            if (aliased != null && aliased.unit() != null
                    && aliased.unit().getGlobalScope().resolveLocal(field.getImage()) instanceof BasicTypeSymbol constant
                    && aliased.unit().exports(field.getImage())) {
                model.setVariable(access, constant);
                model.setConstant(access, constant.getConstantValue());
                return constant.getType();
            }
            if (aliased != null) {
                error(field, "`" + prefix.getIdentifier().getImage() + "` does not export a constant `" + field.getImage() + "`");
                return TypePiece.UNKNOWN;
            }
        }

        TypePiece target = checkExpression(access.getTarget(), null);
        if (target.isUnknown()) return target;

        TypePiece type = null;
        String help = null;

        switch (target.getKind()) {
            case STRUCT -> {
                type = target.getDeclaration().resolveMember(field.getImage());
                List<String> names = new ArrayList<>(target.getDeclaration().getMembers().keySet());
                if (type != null) model.setMemberPosition(access, names.indexOf(field.getImage()));
                help = "its fields are " + String.join(", ", names);
            }
            case ENUM -> {
                EnumVariant variant = access.getTarget() instanceof Variable variable && model.getVariable(variable) != null
                    ? model.getVariable(variable).getVariant() : null;
                if (variant == null) {
                    error(field, "it is not known here which item of `" + target + "` this value is",
                        "use `match` and read `" + field.getImage() + "` in the `" + target + " of ...` branch");
                    return TypePiece.UNKNOWN;
                }
                int position = variant.fieldNames().indexOf(field.getImage());
                if (position >= 0) {
                    type = variant.types().get(position);
                    model.setMemberPosition(access, position);
                }
            }
            case ERROR -> type = switch (field.getImage()) {
                case "message" -> TypePiece.STRING;
                case "isEjected" -> TypePiece.BOOLEAN;
                case "context" -> TypePiece.ERROR_CONTEXT;
                default -> null;
            };
            case ERROR_CONTEXT -> type = field.getImage().equals("cause") ? TypePiece.STRING : null;
            default -> { }
        }

        if (type == null) {
            error(field, "`" + target + "` has no field `" + field.getImage() + "`", help);
            return TypePiece.UNKNOWN;
        }
        return type;
    }

    private TypePiece checkIndex(Index index) {
        /* @HINT: `Item:NAME[value]` looks like an array position but gives an enum item its value */
        EnumVariant variant = namedVariant(index.getTarget());
        if (variant != null) {
            return checkPayload(index, List.of(new FieldInit(null, index.getPosition())), index.getBracket(), variant);
        }

        TypePiece target = checkExpression(index.getTarget(), null);
        TypePiece position = checkExpression(index.getPosition(), TypePiece.INT);

        /* @HINT: Inside `match`, `item[0]` reads the first value of an enum item without field names */
        if (target.is(Kind.ENUM) && index.getTarget() instanceof Variable variable
                && model.getVariable(variable) != null && model.getVariable(variable).getVariant() != null) {
            EnumVariant known = model.getVariable(variable).getVariant();
            if (model.getConstant(index.getPosition()) instanceof Long number && number >= 0 && number < known.types().size()) {
                model.setMemberPosition(index, number.intValue());
                return known.types().get(number.intValue());
            }
            error(index.getPosition().getAnchor(), "`" + known.name() + "` has " + known.types().size()
                + " value(s), so the position has to be a number from 0 to " + (known.types().size() - 1));
            return TypePiece.UNKNOWN;
        }

        if (target.isUnknown()) return target;
        if (!target.is(Kind.ARRAY)) {
            error(index.getBracket(), "`" + target + "` is not an array",
                target.is(Kind.STRING) ? "use `call: text::charAt(...)` from \"sys.module/str\"" : null);
            return TypePiece.UNKNOWN;
        }
        if (!position.isInteger() && !position.isUnknown() && !position.isDynamic()) {
            error(index.getPosition().getAnchor(), "an array position has to be a whole number, but this is `" + position + "`");
        }
        return target.getElementType();
    }

    private TypePiece checkUnary(Unary unary) {
        Token operator = unary.getOperator();
        TypePiece type = checkExpression(unary.getRight(), null);

        switch (operator.getType()) {
            case LOGICAL_NOT -> {
                requireAssignable(unary.getRight(), type, TypePiece.BOOLEAN, "the value after `!`");
                if (model.getConstant(unary.getRight()) instanceof Boolean value) model.setConstant(unary, !value);
                return TypePiece.BOOLEAN;
            }
            case INCREMENT, DECREMENT -> {
                checkTarget(unary.getRight(), operator);
                if (!type.isUnknown() && !type.isNumeric()) {
                    error(operator, "`" + operator.getImage() + "` needs a number, but this is `" + type + "`");
                }
                return type;
            }
            default -> {
                if (type.isUnknown() || type.isDynamic()) return type;
                if (!type.isNumeric()) {
                    error(operator, "`" + operator.getImage() + "` needs a number, but this is `" + type + "`");
                    return TypePiece.UNKNOWN;
                }

                Object constant = model.getConstant(unary.getRight());
                boolean negative = operator.getType() == TokenType.MINUS;
                if (constant instanceof Long value) {
                    long result = negative ? -value : value;
                    model.setConstant(unary, result);
                    /* @HINT: 2147483648 is a `.long`, but -2147483648 is an `.int` */
                    return TypePiece.INT.canHold(result) && !type.is(Kind.UINT64) ? TypePiece.INT : type;
                }
                if (constant instanceof Double value) model.setConstant(unary, negative ? -value : value);
                if (negative && type.isInteger() && !type.isSigned()) {
                    error(operator, "`" + type + "` has no negative numbers");
                }
                return type;
            }
        }
    }

    private TypePiece checkBinary(Binary binary) {
        Token operator = binary.getOperator();
        TypePiece left = checkExpression(binary.getLeft(), null);
        TypePiece right = checkExpression(binary.getRight(), null);

        switch (operator.getType()) {
            case LOGICAL_AND, LOGICAL_OR -> {
                requireAssignable(binary.getLeft(), left, TypePiece.BOOLEAN, "the left side of `" + operator.getImage() + "`");
                requireAssignable(binary.getRight(), right, TypePiece.BOOLEAN, "the right side of `" + operator.getImage() + "`");
                return TypePiece.BOOLEAN;
            }
            case EQUAL, NOT_EQUAL, STRICT_EQUAL, STRICT_NOT_EQUAL -> {
                checkComparable(operator, binary.getLeft(), left, binary.getRight(), right);
                return TypePiece.BOOLEAN;
            }
            case LESS, LESS_EQUAL, GREATER, GREATER_EQUAL -> {
                boolean comparable = left.isUnknown() || right.isUnknown() || left.isDynamic() || right.isDynamic()
                    || (left.is(Kind.STRING) && right.is(Kind.STRING))
                    || commonNumber(binary.getLeft(), left, binary.getRight(), right) != null;
                if (!comparable) {
                    error(operator, "`" + operator.getImage() + "` cannot compare `" + left + "` with `" + right + "`");
                }
                return TypePiece.BOOLEAN;
            }
            default -> {
                TypePiece type = arithmeticType(operator, binary.getLeft(), left, binary.getRight(), right);
                Object constant = fold(operator.getType(), model.getConstant(binary.getLeft()), model.getConstant(binary.getRight()));
                if (constant instanceof Long number && type.is(Kind.INT) && !TypePiece.INT.canHold(number)) return TypePiece.LONG;
                /* @HINT: A result that wraps around is left for the program to work out */
                if (!(constant instanceof Long number && type.isInteger() && !type.canHold(number))) {
                    model.setConstant(binary, constant);
                }
                return type;
            }
        }
    }

    private TypePiece arithmeticType(Token operator, Expr leftExpr, TypePiece left, Expr rightExpr, TypePiece right) {
        if (left.isUnknown() || right.isUnknown()) return TypePiece.UNKNOWN;

        boolean isPlus = operator.getType() == TokenType.PLUS || operator.getType() == TokenType.PLUS_ASSIGN;
        if (isPlus && (left.is(Kind.STRING) || right.is(Kind.STRING))) {
            TypePiece other = left.is(Kind.STRING) ? right : left;
            if (other.is(Kind.VOID)) {
                error(operator, "this call returns nothing, so it cannot be part of a string");
            } else if (!other.is(Kind.STRING)) {
                requireDevelopment(left.is(Kind.STRING) ? rightExpr.getAnchor() : leftExpr.getAnchor(), other, TypePiece.STRING);
            }
            return TypePiece.STRING;
        }

        if ((left.isDynamic() && (right.isDynamic() || right.isNumeric())) || (right.isDynamic() && left.isNumeric())) {
            requireDevelopment(operator, left.isDynamic() ? left : right, left.isDynamic() ? right : left);
            return TypePiece.ANY;
        }

        TypePiece common = commonNumber(leftExpr, left, rightExpr, right);
        if (common == null) {
            error(operator, "`" + operator.getImage() + "` cannot be used on `" + left + "` and `" + right + "`",
                left.isNumeric() && right.isNumeric() ? "neither type can hold every value of the other" : null);
            return TypePiece.UNKNOWN;
        }

        boolean isBitwise = switch (operator.getType()) {
            case BIT_AND, BIT_OR, SHIFT_LEFT, SHIFT_RIGHT -> true;
            default -> false;
        };
        if (isBitwise && !common.isInteger()) {
            error(operator, "`" + operator.getImage() + "` needs whole numbers, but this is `" + common + "`");
            return TypePiece.UNKNOWN;
        }
        if (common.isInteger() && model.getConstant(rightExpr) instanceof Long divisor && divisor == 0
                && (operator.getType() == TokenType.SLASH || operator.getType() == TokenType.MODULO
                    || operator.getType() == TokenType.SLASH_ASSIGN || operator.getType() == TokenType.MOD_ASSIGN)) {
            error(rightExpr.getAnchor(), "this divides by zero");
        }
        return common;
    }

    /** Work out an operation on two values that are known while compiling. */
    private Object fold(TokenType operator, Object left, Object right) {
        if (left instanceof Long a && right instanceof Long b) {
            try {
                return switch (operator) {
                    case PLUS -> Math.addExact(a, b);
                    case MINUS -> Math.subtractExact(a, b);
                    case STAR -> Math.multiplyExact(a, b);
                    case SLASH -> b == 0 ? null : (Object) (a / b);
                    case MODULO -> b == 0 ? null : (Object) (a % b);
                    default -> null;
                };
            } catch (ArithmeticException ex) {
                return null;
            }
        }
        if (left instanceof Number a && right instanceof Number b) {
            double x = a.doubleValue(), y = b.doubleValue();
            return switch (operator) {
                case PLUS -> x + y;
                case MINUS -> x - y;
                case STAR -> x * y;
                case SLASH -> x / y;
                case MODULO -> x % y;
                default -> null;
            };
        }
        if (left instanceof String a && right instanceof String b && operator == TokenType.PLUS) return a + b;
        return null;
    }

    private void checkComparable(Token at, Expr leftExpr, TypePiece left, Expr rightExpr, TypePiece right) {
        if (left.isUnknown() || right.isUnknown() || left.isDynamic() || right.isDynamic()) return;

        if (left.is(Kind.NIL) || right.is(Kind.NIL)) {
            TypePiece other = left.is(Kind.NIL) ? right : left;
            if (!other.canBeNull()) {
                warning(at, "`" + other + "` is never null, so this comparison always gives the same answer",
                    other.isNumeric() || other.is(Kind.BOOLEAN) ? null : "write the type as `&" + other + "` to allow null");
            }
            return;
        }
        if (left.isSameApartFromNull(right)) return;

        /* @HINT: An enum item with a number can be compared with a number */
        if ((left.is(Kind.ENUM) && right.isInteger()) || (right.is(Kind.ENUM) && left.isInteger())) return;

        Object leftConstant = model.getConstant(leftExpr);
        Object rightConstant = model.getConstant(rightExpr);
        if ((rightConstant != null && fits(rightConstant, left)) || (leftConstant != null && fits(leftConstant, right))) return;
        if (commonNumber(leftExpr, left, rightExpr, right) != null) return;

        error(at, "`" + left + "` cannot be compared with `" + right + "`");
    }

    private TypePiece checkAssignment(Assignment assignment) {
        Token operator = assignment.getOperator();
        BasicTypeSymbol unsettled = assignment.getLeft() instanceof Variable variable
            && currentScope.resolve(variable.getIdentifier().getImage()) instanceof BasicTypeSymbol symbol
            && symbol.getType() == null ? symbol : null;

        TypePiece target = checkExpression(assignment.getLeft(), null);
        checkTarget(assignment.getLeft(), operator);

        EnumVariant variant = assignment.getLeft() instanceof Variable variable && model.getVariable(variable) != null
            ? model.getVariable(variable).getVariant() : null;
        TypePiece value = checkInitializer(assignment.getRight(), target.isUnknown() ? null : target, variant);

        if (unsettled != null && operator.getType() == TokenType.ASSIGN) {
            if (value.is(Kind.NIL) || value.is(Kind.VOID)) {
                error(assignment.getRight().getAnchor(), "the type of `" + unsettled.getName() + "` cannot be told from this value",
                    "add the type where it is declared, as in `var " + unsettled.getName() + " .int;`");
                value = TypePiece.UNKNOWN;
            }
            unsettled.settleType(value);
            model.setType(assignment.getLeft(), value);
            return value;
        }

        if (operator.getType() != TokenType.ASSIGN) {
            TypePiece result = arithmeticType(operator, assignment.getLeft(), target, assignment.getRight(), value);
            if (!result.isUnknown() && !result.equals(target) && !target.isDynamic()) {
                error(operator, "`" + operator.getImage() + "` gives `" + result + "`, which cannot be stored in `" + target + "`");
            }
            return target;
        }

        requireAssignable(assignment.getRight(), value, target, "`"
            + new com.codedev.antro.compiler.frontend.ast.ExpressionSubTreePrinter().print(assignment.getLeft()) + "`");
        return target;
    }

    private void checkTarget(Expr target, Token operator) {
        if (target instanceof Variable variable) {
            BasicTypeSymbol symbol = model.getVariable(variable);
            if (symbol == null || symbol.isMutable()) return;

            /* @HINT: `const x;` gets its value later; definite assignment checks that this happens once */
            if (!symbol.isInitialized() && operator.getType() == TokenType.ASSIGN) return;
            error(operator, "`" + symbol.getName() + "` cannot be changed after it has a value",
                symbol.isGlobal() ? "copy it into a `var` first" : null);
        } else if (model.getVariant(target) != null || model.getVariable(target) != null) {
            error(operator, "this value cannot be changed");
        }
    }

    private TypePiece checkTernary(Ternary ternary, TypePiece expected) {
        checkCondition(ternary.getCondition());
        TypePiece left = checkExpression(ternary.getThenValue(), expected);
        TypePiece right = checkExpression(ternary.getElseValue(), expected);

        if (left.isUnknown() || right.isUnknown()) return TypePiece.UNKNOWN;
        if (left.equals(right) && !left.is(Kind.VOID)) return left;
        if (expected != null && !expected.isUnknown() && !expected.is(Kind.BOOLEAN)) {
            requireAssignable(ternary.getThenValue(), left, expected, "this value");
            requireAssignable(ternary.getElseValue(), right, expected, "this value");
            return expected;
        }

        TypePiece common = commonNumber(ternary.getThenValue(), left, ternary.getElseValue(), right);
        if (common != null) return common;
        if (left.is(Kind.NIL) && !right.isNumeric() && !right.is(Kind.BOOLEAN)) return right.asNullable();
        if (right.is(Kind.NIL) && !left.isNumeric() && !left.is(Kind.BOOLEAN)) return left.asNullable();
        if (left.isSameApartFromNull(right)) return left.canBeNull() ? left : right;

        error(ternary.getOperator(), "the two sides of `? :` have different types: `" + left + "` and `" + right + "`");
        return TypePiece.UNKNOWN;
    }

    /* =========================
       CALLS
       ========================= */

    private CompilationUnit.Import findAlias(String name) {
        for (CompilationUnit.Import imported : unit.getImports()) {
            if (name.equals(imported.alias())) return imported;
        }
        return null;
    }

    private TypePiece checkCall(Call call) {
        Token name = call.getIdentifier();
        CallableTypeSymbol symbol;

        if (call.getCallee() == null) {
            Symbol found = resolveName(name.getImage(), name);
            if (found instanceof CallableTypeSymbol function) {
                symbol = function;
            } else if (found != null) {
                if (!(found instanceof InvalidSymbol)) error(name, "`" + name.getImage() + "` is not a function");
                return checkArgumentsOnly(call);
            } else {
                symbol = resolveRuntime(name.getImage(), name, null);
            }
        } else {
            String prefix = call.getCallee() instanceof Variable variable
                && currentScope.resolve(variable.getIdentifier().getImage()) == null
                ? variable.getIdentifier().getImage() : null;

            if ("Error".equals(prefix)) {
                symbol = resolveRuntime("Error::" + name.getImage(), name, null);
            } else if (prefix != null && findAlias(prefix) != null) {
                symbol = resolveInModule(findAlias(prefix), name, prefix);
            } else if (prefix != null && resolveName("." + prefix, name) instanceof InvalidSymbol) {
                return checkArgumentsOnly(call);
            } else {
                return checkMethodCall(call);
            }
        }

        if (symbol == null) return checkArgumentsOnly(call);
        return checkArguments(call, symbol);
    }

    private TypePiece checkArgumentsOnly(Call call) {
        for (Expr argument : call.getArguments()) checkExpression(argument, null);
        return TypePiece.UNKNOWN;
    }

    private TypePiece checkArguments(Call call, CallableTypeSymbol symbol) {
        List<Expr> arguments = call.getArguments();
        model.setCall(call, symbol);

        if (arguments.size() != symbol.getArity()) {
            error(call.getIdentifier(), "`" + symbol.getName() + "` takes " + symbol.getArity() + " argument"
                + (symbol.getArity() == 1 ? "" : "s") + ", but this call has " + arguments.size());
        }
        for (int index = 0; index < arguments.size(); index++) {
            TypePiece expected = index < symbol.getArity() ? symbol.getParameterTypes().get(index) : null;
            TypePiece actual = checkExpression(arguments.get(index), expected);
            if (expected != null) {
                requireAssignable(arguments.get(index), actual, expected, "argument " + (index + 1));
            }
        }
        return symbol.getReturnType();
    }

    private CallableTypeSymbol resolveInModule(CompilationUnit.Import imported, Token name, String alias) {
        if (imported.unit() == null) return resolveRuntime(name.getImage(), name, imported.runtimeModule());

        if (imported.unit().getGlobalScope().resolveLocal(name.getImage()) instanceof CallableTypeSymbol symbol) {
            if (imported.unit().exports(name.getImage())) return symbol;
            error(name, "`" + alias + "` does not export `" + name.getImage() + "`");
            return null;
        }
        error(name, "`" + alias + "` has no function `" + name.getImage() + "`");
        return null;
    }

    /**
     * @param module the only module to look in, or null for every module that
     * the file requires without a name.
     */
    private CallableTypeSymbol resolveRuntime(String fullName, Token name, String module) {
        CallableTypeSymbol symbol = library.resolve(fullName);

        if (symbol == null) {
            String help = library.resolve("UNSAFE_" + fullName) != null
                ? "it can fail, so it is called `UNSAFE_" + fullName + "` or `FATAL_" + fullName + "`"
                : helpForMissing(fullName);
            error(name, "the function `" + fullName + "` is not defined", help);
            return null;
        }

        String home = symbol.getBinding().moduleName();
        if (module != null && !module.equals(home)) {
            error(name, "the module \"" + module + "\" has no function `" + fullName + "`");
            return null;
        }
        if (module == null && home != null && !isRequired(home)) {
            error(name, "`" + fullName + "` is defined in \"" + home + "\", which this file does not require",
                "add `require: \"" + home + "\";` at the top");
        }
        return symbol;
    }

    private boolean isRequired(String module) {
        for (CompilationUnit.Import imported : unit.getImports()) {
            if (module.equals(imported.runtimeModule()) && imported.alias() == null) return true;
        }
        return false;
    }

    /** A call on a value, such as `call: items::push(1)` or `call: name::trim()`. */
    private TypePiece checkMethodCall(Call call) {
        Token name = call.getIdentifier();
        TypePiece target = checkExpression(call.getCallee(), null);

        if (target.isUnknown()) return checkArgumentsOnly(call);
        if (target.is(Kind.ARRAY)) return checkArrayCall(call, target);
        if (target.is(Kind.STRING) || target.is(Kind.ERROR)) {
            String fullName = (target.is(Kind.STRING) ? "str::" : "Err::") + name.getImage();
            if (library.resolve(fullName) != null) {
                boolean aliased = library.resolve(fullName).getBinding().moduleName() != null
                    && unit.getImports().stream().anyMatch(imported ->
                        library.resolve(fullName).getBinding().moduleName().equals(imported.runtimeModule()));
                return checkArguments(call, aliased ? library.resolve(fullName) : resolveRuntime(fullName, name, null));
            }
        }

        error(name, "`" + target + "` has no function `" + name.getImage() + "`");
        return checkArgumentsOnly(call);
    }

    /**
     * @HINT: These are built into the compiler, because their types depend on
     * the type of the elements.
     */
    private TypePiece checkArrayCall(Call call, TypePiece array) {
        TypePiece element = array.getElementType();
        TypePiece result;
        List<TypePiece> parameters;

        switch (call.getIdentifier().getImage()) {
            case "push" -> { parameters = List.of(element); result = TypePiece.VOID; }
            case "pop" -> { parameters = List.of(); result = element; }
            case "length" -> { parameters = List.of(); result = TypePiece.INT; }
            case "get" -> { parameters = List.of(TypePiece.INT); result = element; }
            case "set" -> { parameters = List.of(TypePiece.INT, element); result = TypePiece.VOID; }
            case "slice" -> { parameters = List.of(TypePiece.INT, TypePiece.INT); result = array; }
            case "contains" -> { parameters = List.of(element); result = TypePiece.BOOLEAN; }
            case "reverse" -> { parameters = List.of(); result = TypePiece.VOID; }
            case "sort" -> {
                parameters = List.of();
                result = TypePiece.VOID;
                if (!element.isNumeric() && !element.is(Kind.STRING) && !element.isDynamic()) {
                    error(call.getIdentifier(), "an array of `" + element + "` cannot be sorted",
                        "only numbers and strings have an order");
                }
            }
            case "join" -> { parameters = List.of(TypePiece.STRING); result = TypePiece.STRING; }
            default -> {
                error(call.getIdentifier(), "an array has no function `" + call.getIdentifier().getImage() + "`",
                    "it has push, pop, length, get, set, slice, contains, reverse, sort and join");
                return checkArgumentsOnly(call);
            }
        }

        checkArguments(call, new CallableTypeSymbol(
            call.getIdentifier().getImage(), parameters, result, false, null, null,
            new CallableTypeSymbol.RuntimeBinding(null, "array", false, true, false)
        ));
        return result;
    }

    private TypePiece checkTrial(Trial trial) {
        Call call = trial.getCallExpression();
        if (trial.getPrefix() != null) checkExpression(trial.getPrefix(), TypePiece.STRING);

        TypePiece type = checkCall(call);
        model.setType(call, type);

        CallableTypeSymbol symbol = model.getCall(call);
        if (symbol != null && !symbol.canEject()) {
            error(trial.getArrow(), "`" + symbol.getName() + "` never ejects an error, so there is nothing to handle",
                "remove `-> eject_on`, or add `->> .Err` to its signature");
        }
        checkErrorVariable(trial.getEjectVariable());

        if (trial.getUseBlock() == null) {
            checkCanEject(trial.getArrow());
            return type;
        }

        /* @HINT: A `use` block deals with the error here, so nothing has to leave this function */
        TypePiece outer = useBlockType;
        useBlockType = type;
        useDepth++;
        checkBlock(trial.getUseBlock());
        useDepth--;
        useBlockType = outer;
        return type;
    }

    /* =========================
       COMPOUND VALUES
       ========================= */

    private TypePiece checkArrayLiteral(ArrayLiteral literal, TypePiece expected) {
        TypePiece element = expected != null && expected.is(Kind.ARRAY) ? expected.getElementType() : null;

        for (Expr value : literal.getElements()) {
            TypePiece actual = checkExpression(value, element);
            if (element == null) {
                element = actual;
                if (actual.is(Kind.NIL) || actual.is(Kind.VOID)) {
                    error(value.getAnchor(), "the type of this array cannot be told from its first element");
                    return TypePiece.UNKNOWN;
                }
            } else {
                requireAssignable(value, actual, element, "an element of this array");
            }
        }

        if (element == null) {
            if (expected != null && (expected.isUnknown() || expected.isDynamic())) return TypePiece.array(TypePiece.ANY, -1);
            error(literal.getToken(), "the type of this empty array is not known",
                "add the type where it is declared, as in `items .int[] = @{};`");
            return TypePiece.UNKNOWN;
        }
        if (element.isUnknown()) return TypePiece.UNKNOWN;

        long maximum = expected != null && expected.is(Kind.ARRAY) ? expected.getMaximumSize() : -1;
        if (maximum >= 0 && literal.getElements().size() > maximum) {
            error(literal.getToken(), "this array has " + literal.getElements().size() + " elements, but `" + expected
                + "` can hold " + maximum);
        }
        return TypePiece.array(element, maximum);
    }

    private TypePiece checkStructLiteral(StructLiteral literal, TypePiece expected) {
        TypePiece type;

        if (literal.getTypeName() == null) {
            if (expected == null || !expected.is(Kind.STRUCT)) {
                if (expected == null || !expected.isUnknown()) {
                    error(literal.getBracket(), "the type of this value is not known",
                        "put the name of the struct in front, as in `Student[name = \"Efosa\"]`");
                }
                for (FieldInit field : literal.getFields()) checkExpression(field.value(), null);
                return TypePiece.UNKNOWN;
            }
            type = expected.getDeclaration().getType();
        } else {
            EnumVariant variant = namedVariant(literal.getTypeName());
            if (variant != null) return checkPayload(literal, literal.getFields(), literal.getBracket(), variant);

            ComplexTypeSymbol struct = namedType(literal.getTypeName(), Symbol.Kind.STRUCT);
            if (struct == null) {
                boolean reported = literal.getTypeName() instanceof Variable variable
                    && resolveName("." + variable.getIdentifier().getImage(), variable.getIdentifier()) instanceof InvalidSymbol;
                if (!reported && !(literal.getTypeName() instanceof FieldAccess access
                        && namedType(access.getTarget(), Symbol.Kind.ENUM) != null)) {
                    error(literal.getTypeName().getAnchor(), "`" + literal.getTypeName().getAnchor().getImage() + "` is not a struct");
                }
                for (FieldInit field : literal.getFields()) checkExpression(field.value(), null);
                return TypePiece.UNKNOWN;
            }
            type = struct.getType();
        }

        Map<String, TypePiece> members = type.getDeclaration().getMembers();
        checkFields(literal.getFields(), literal.getBracket(), new ArrayList<>(members.keySet()),
            new ArrayList<>(members.values()), "`" + type + "`");
        return type;
    }

    private TypePiece checkPayload(Expr node, List<FieldInit> fields, Token at, EnumVariant variant) {
        checkFields(fields, at, variant.fieldNames(), variant.types(), "the enum item `" + variant.name() + "`");
        model.setVariant(node, variant);
        model.setType(node, variant.owner().getType());
        return variant.owner().getType();
    }

    private void checkFields(List<FieldInit> fields, Token at, List<String> names, List<TypePiece> types, String owner) {
        Set<Integer> given = new HashSet<>();

        for (int index = 0; index < fields.size(); index++) {
            FieldInit field = fields.get(index);
            int position = field.name() == null
                ? (names.isEmpty() ? index : -1)
                : names.indexOf(field.name().getImage());

            if (position < 0 || position >= types.size()) {
                Token where = field.name() == null ? field.value().getAnchor() : field.name();
                error(where, field.name() != null ? owner + " has no field `" + field.name().getImage() + "`"
                        : names.isEmpty() ? owner + " takes " + types.size() + " value(s)"
                        : "the values of " + owner + " need their names",
                    names.isEmpty() ? null : "its fields are " + String.join(", ", names));
                checkExpression(field.value(), null);
                continue;
            }
            if (!given.add(position)) error(field.name(), "the field `" + field.name().getImage() + "` is given twice");

            TypePiece actual = checkExpression(field.value(), types.get(position));
            requireAssignable(field.value(), actual, types.get(position),
                names.isEmpty() ? "value " + (position + 1) : "the field `" + names.get(position) + "`");
        }

        List<String> missing = new ArrayList<>();
        for (int position = 0; position < types.size(); position++) {
            if (!given.contains(position) && !types.get(position).canBeNull() && !types.get(position).isUnknown()) {
                missing.add(names.isEmpty() ? "value " + (position + 1) : "`" + names.get(position) + "`");
            }
        }
        if (!missing.isEmpty()) {
            error(at, owner + " is missing " + String.join(", ", missing));
        }
    }

    /* =========================
       MATCH
       ========================= */

    private TypePiece checkMatch(Match match, TypePiece expected) {
        TypePiece actual = checkExpression(match.getSubject(), null);
        TypePiece subject = resolveType(match.getSubjectType());
        requireAssignable(match.getSubject(), actual, subject, "the type of this `match`");
        if (match.getVariant() != null) resolveVariant(subject, match.getVariant());

        boolean valueUsed = model.isValueUsed(match);
        MatchResult outer = matchResult;
        matchResult = new MatchResult(expected == null || expected.isUnknown() ? null : expected, valueUsed);

        Set<String> covered = new HashSet<>();
        boolean complete = false;

        for (MatchArm arm : match.getArms()) {
            if (complete) {
                error(arm.token(), "this item is never reached, because the one before it matches everything");
                break;
            }
            beginScope();
            BasicTypeSymbol known = checkPattern(match, arm, subject, covered);
            complete = arm.catchAll() || (arm.type() != null && known == null && arm.variant() == null
                && subject.equals(model.getWrittenType(arm.type())));

            if (known != null) {
                known.markUsed();
                currentScope.define(known);
                model.setDeclaration(arm, known);
            }

            if (arm.body() != null) {
                checkBlock(arm.body());
            } else {
                if (!valueUsed && (arm.value() instanceof Call || arm.value() instanceof Trial || arm.value() instanceof Match)) {
                    model.markValueUnused(arm.value());
                }
                TypePiece value = checkExpression(arm.value(), matchResult.type);
                if (valueUsed) settleMatch(arm.value(), value);
            }
            endScope();
        }

        if (subject.is(Kind.ENUM) && covered.containsAll(subject.getDeclaration().getVariants().keySet())) complete = true;
        if (subject.is(Kind.BOOLEAN) && covered.contains("true") && covered.contains("false")) complete = true;

        if (valueUsed && !complete && !subject.isUnknown()) {
            String missing = "";
            if (subject.is(Kind.ENUM)) {
                List<String> names = new ArrayList<>(subject.getDeclaration().getVariants().keySet());
                names.removeAll(covered);
                missing = "; it leaves out " + String.join(", ", names);
            }
            error(match.getToken(), "this `match` does not cover every value" + missing, "add a `_ => ...` item for the rest");
        }

        TypePiece result = matchResult.type;
        matchResult = outer;
        if (!valueUsed) return TypePiece.VOID;
        return result == null ? TypePiece.UNKNOWN : result;
    }

    private void settleMatch(Expr value, TypePiece type) {
        if (!matchResult.valueUsed) return;
        if (matchResult.type != null) {
            requireAssignable(value, type, matchResult.type, "the value of this `match`");
        } else if (type.is(Kind.NIL) || type.is(Kind.VOID)) {
            error(value.getAnchor(), "the type of this `match` cannot be told from its first item");
        } else {
            matchResult.type = type;
        }
    }

    /**
     * Check the left side of `=>`.
     *
     * @return the subject as it is known inside the arm, or null when the 
     * pattern tells nothing new about it.
     */
    private BasicTypeSymbol checkPattern(Match match, MatchArm arm, TypePiece subject, Set<String> covered) {
        if (arm.literal() != null) {
            TypePiece type = checkExpression(arm.literal(), subject);
            checkComparable(arm.token(), match.getSubject(), subject, arm.literal(), type);
            if (model.getConstant(arm.literal()) != null) covered.add(String.valueOf(model.getConstant(arm.literal())));
            return null;
        }
        if (arm.type() == null) return null;

        TypePiece type = resolveType(arm.type());
        if (type.isUnknown() || subject.isUnknown()) {
            if (arm.variant() == null || type.isUnknown()) return null;
        }

        BasicTypeSymbol symbol = new BasicTypeSymbol(match.getSubject().getIdentifier(), type, false, true, currentFunction);

        if (arm.variant() != null) {
            EnumVariant variant = resolveVariant(type, arm.variant());
            if (variant == null) return null;
            if (!subject.isDynamic() && !subject.isUnknown() && !subject.isSameApartFromNull(type)) {
                error(arm.token(), "`" + type + "` can never match a value of type `" + subject + "`");
                return null;
            }
            if (!covered.add(variant.name())) {
                error(arm.variant(), "the item `" + variant.name() + "` is matched twice");
            }
            model.setArmVariant(arm, variant);
            symbol.setVariant(variant);
            return symbol;
        }

        if (subject.isDynamic() && !type.isDynamic()) return symbol;
        if (!subject.isSameApartFromNull(type)) {
            error(arm.token(), "`" + type + "` can never match a value of type `" + subject + "`");
        }
        return null;
    }
}
