package com.codedev.antro.compiler.frontend.typing;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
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
import com.codedev.antro.compiler.frontend.ast.support.GenericSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ImplementationSymbol;
import com.codedev.antro.compiler.frontend.ast.support.ImplementationSymbol.Slot;
import com.codedev.antro.compiler.frontend.ast.support.Symbol;
import com.codedev.antro.compiler.frontend.ast.support.TraitSymbol;
import com.codedev.antro.compiler.frontend.ast.support.TypeParameterSymbol;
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
    private DiagnosticBag diagnostics;

    // @INFO: Every copy of a generic or inherited function fills a model of its own
    private final SemanticModel mainModel = new SemanticModel();
    private SemanticModel model = mainModel;

    // @INFO: Copies of generic functions whose body still has to be checked
    private final Deque<Runnable> pendingCopies = new ArrayDeque<>();
    private static final int MAX_COPY_DEPTH = 64;
    private static final int MAX_CALL_DEPTH = 48;
    private static final int LONGEST_TITLE = 100;

    /** The functions of an array that change the array itself. */
    private static final Set<String> ARRAY_CHANGES = Set.of("push", "pop", "set", "reverse", "sort");
    private int copyDepth = 0;
    private String copyOrigin = null;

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
    private final ChangeTracker changes = new ChangeTracker();
    private boolean insidePattern = false;
    private final Set<CallableTypeSymbol> openFunctions = new HashSet<>(); // @INFO: local functions that are being checked
    private final List<InnerUse> innerUses = new ArrayList<>();
    private BasicTypeSymbol beingSettled; // @INFO: gets its type from the assignment that is checked now
    private TypePiece expectedType = null;

    // @INFO: Set inside an `impl`: the type of `self`, and the `impl` whose code this is
    private ImplementationSymbol receiver = null;
    private ImplementationSymbol view = null;
    private boolean registerFunctions = true;
    private ImplementationSymbol discovering = null;
    private final Set<ImplementationSymbol> discovered = new HashSet<>();

    /** The type that the arms of a `match` agree on; null until the first arm settles it. */
    private static final class MatchResult {
        private TypePiece type;
        private final boolean valueUsed;

        private MatchResult(TypePiece type, boolean valueUsed) {
            this.type = type;
            this.valueUsed = valueUsed;
        }
    }

    /** A local function that is used inside itself, before it is known whether it needs an environment. */
    private record InnerUse(CallableTypeSymbol symbol, Token at) {}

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
        error(token, message, null);
    }

    private void error(Token token, String message, String help) {
        String origin = copyOrigin == null ? help : (help == null ? "" : help + "; ") + copyOrigin;
        diagnostics.error(unit.getFileName(), token, message, origin);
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
        List<ImplementationSymbol> implementations = declareImplementations();
        for (CompilationUnit next : units) {
            enter(next);
            for (Stmt definition : unit.getProgram().getDefinitions()) {
                if (definition instanceof Function function) declareFunction(function);
            }
        }
        completeImplementations(implementations);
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
        for (ImplementationSymbol implementation : implementations) checkImplementation(implementation);
        while (!pendingCopies.isEmpty()) pendingCopies.poll().run();
        changes.report(diagnostics, implementations);
        return mainModel;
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
        if (currentFunction != null) {
            String home = currentFunction.getUniqueName() + "/" + at.getLineNumber() + ":" + at.getColumnNumber();
            if (symbol instanceof ComplexTypeSymbol type) type.setHome(home);
            if (symbol instanceof GenericSymbol generic) generic.setHome(home);
        }
        if (!currentScope.define(key, symbol)) {
            error(at, "`" + key + "` is already defined in this scope");
        }
    }

    private void declareType(Stmt definition) {
        switch (definition) {
            case Struct struct -> define("." + struct.getName().getImage(), struct.getTypeParameters().isEmpty()
                ? new ComplexTypeSymbol(struct.getName().getImage(), Symbol.Kind.STRUCT, unit.getFileName())
                : new GenericSymbol(struct.getName().getImage(), struct, struct.getTypeParameters(), unit, currentScope),
                struct.getName());
            case Enumeration enumeration -> define("." + enumeration.getName().getImage(), enumeration.getTypeParameters().isEmpty()
                ? new ComplexTypeSymbol(enumeration.getName().getImage(), Symbol.Kind.ENUM, unit.getFileName())
                : new GenericSymbol(enumeration.getName().getImage(), enumeration, enumeration.getTypeParameters(), unit, currentScope),
                enumeration.getName());
            case Trait trait -> {
                String name = trait.getName().getImage();
                boolean fromActorsModule = unit.getFileName().startsWith("<antro>/actors.module/");
                define("." + name, new TraitSymbol(name, unit.getFileName(), fromActorsModule), trait.getName());
            }
            case Implementation implementation -> define(
                "." + implementation.getName().getImage(), new ImplementationSymbol(implementation, unit), implementation.getName()
            );
            default -> { }
        }
    }

    private void completeType(Stmt definition) {
        if (definition instanceof Struct struct
                && currentScope.resolveLocal("." + struct.getName().getImage()) instanceof ComplexTypeSymbol symbol
                && symbol.getMembers().isEmpty()) {
            fillStruct(symbol, struct);
        }

        if (definition instanceof Enumeration enumeration
                && currentScope.resolveLocal("." + enumeration.getName().getImage()) instanceof ComplexTypeSymbol symbol
                && symbol.getVariants().isEmpty()) {
            fillEnum(symbol, enumeration);
        }

        if (definition instanceof Trait trait
                && currentScope.resolveLocal("." + trait.getName().getImage()) instanceof TraitSymbol symbol
                && symbol.getMemberNames().isEmpty()) {
            fillTrait(symbol, trait);
        }
    }

    private void fillStruct(ComplexTypeSymbol symbol, Struct struct) {
        for (FieldDeclaration field : struct.getFields()) {
            if (!symbol.defineMember(field.name().getImage(), resolveType(field.type()))) {
                error(field.name(), "the field `" + field.name().getImage() + "` is declared twice");
            }
        }
    }

    private void fillTrait(TraitSymbol symbol, Trait trait) {
        if (trait.getInheritedName() != null) {
            Token name = trait.getInheritedName();
            Symbol parent = resolveName("." + name.getImage(), name);
            if (parent instanceof ComplexTypeSymbol struct && struct.getKind() == Symbol.Kind.STRUCT) {
                if (struct.getMembers().isEmpty()) completeLater(struct);
                for (Token field : trait.getInheritedFields()) {
                    if (field.getType() == TokenType.STAR) {
                        struct.getMembers().forEach(symbol::defineMember);
                    } else if (struct.resolveMember(field.getImage()) == null) {
                        error(field, "`" + struct.getName() + "` has no field `" + field.getImage() + "`");
                    } else {
                        symbol.defineMember(field.getImage(), struct.resolveMember(field.getImage()));
                    }
                }
            } else if (!(parent instanceof InvalidSymbol)) {
                error(name, "`" + name.getImage() + "` is not a struct, so a trait cannot inherit its fields");
            }
        }
        for (FieldDeclaration field : trait.getFields()) {
            if (!symbol.defineMember(field.name().getImage(), resolveType(field.type()))) {
                error(field.name(), "the field `" + field.name().getImage() + "` is declared twice");
            }
        }
        for (Function function : trait.getFunctions()) {
            String name = function.getName().getImage();
            CallableTypeSymbol signature = signatureOf(function, name)
                .asMember(CallableTypeSymbol.Role.TRAIT_METHOD, symbol, null);
            if (symbol.getMembers().containsKey(name) || !symbol.defineFunction(signature)) {
                error(function.getName(), "`" + name + "` is declared twice");
            }
        }
    }

    /** Fill in a struct that is declared further down in the same file, or in another one. */
    private void completeLater(ComplexTypeSymbol struct) {
        for (CompilationUnit other : units) {
            if (other.getGlobalScope().resolveLocal("." + struct.getName()) != struct) continue;
            inUnit(other, other.getGlobalScope(), () -> {
                for (Stmt definition : other.getProgram().getDefinitions()) {
                    if (definition instanceof Struct found && found.getName().getImage().equals(struct.getName())) completeType(found);
                }
            });
        }
    }

    private void inUnit(CompilationUnit other, LexicalScopeChain scope, Runnable work) {
        CompilationUnit outerUnit = unit;
        LexicalScopeChain outerScope = currentScope;
        unit = other;
        currentScope = scope;
        try {
            work.run();
        } finally {
            unit = outerUnit;
            currentScope = outerScope;
        }
    }

    private void fillEnum(ComplexTypeSymbol symbol, Enumeration enumeration) {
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

    private Symbol declareFunction(Function function) {
        String name = function.getName().getImage();
        Symbol symbol = function.getTypeParameters().isEmpty() ? signatureOf(function, name)
            : new GenericSymbol(name, function, function.getTypeParameters(), unit, currentScope);
        define(name, symbol, function.getName());
        return symbol;
    }

    private CallableTypeSymbol signatureOf(Function function, String name) {
        List<TypePiece> parameters = new ArrayList<>();
        for (Parameter parameter : function.getParameters()) {
            if (parameter.type() == null && mode.isProduction()) {
                error(parameter.name(), "the parameter `" + parameter.name().getImage() + "` has no type",
                    "`--build-mode=prod` needs a type on every declaration");
            }
            parameters.add(parameter.type() == null ? TypePiece.ANY : resolveType(parameter.type()));
        }
        CallableTypeSymbol symbol = new CallableTypeSymbol(
            name, parameters, resolveReturnType(function.getReturnSignature(), function.getBody(), function.getName()),
            function.getReturnSignature().ejects(), function, unit.getFileName(), null
        );
        if (function.isEffectMarked()) symbol.allowEffects();
        return symbol;
    }

    private TypePiece resolveReturnType(ReturnSignature signature, Block body, Token name) {
        if (signature.isVoid()) return TypePiece.VOID;
        if (signature.type() != null) return resolveType(signature.type());

        /* @HINT: Without a type, a function that returns something returns `.any` */
        if (body == null || !returnsValue(body)) return TypePiece.VOID;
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
                    && !(unit.getGlobalScope().resolveLocal("." + name) instanceof ComplexTypeSymbol)
                    && !(unit.getGlobalScope().resolveLocal("." + name) instanceof GenericSymbol)) {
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

    private TypePiece resolveFunctionType(TypeRef.Signature signature) {
        List<TypePiece> parameters = new ArrayList<>();
        for (TypeRef parameter : signature.parameters()) parameters.add(resolveType(parameter));
        TypePiece result = signature.result() == null ? TypePiece.VOID : resolveType(signature.result());
        if (result.isUnknown() || parameters.stream().anyMatch(TypePiece::isUnknown)) return TypePiece.UNKNOWN;
        return TypePiece.function(parameters, result, signature.ejects(), signature.effectful());
    }

    private TypePiece resolveBaseType(TypeRef annotation) {
        Token name = annotation.name();
        if (annotation.group() != null) return resolveType(annotation.group());
        if (annotation.signature() != null) return resolveFunctionType(annotation.signature());

        if (name.getType() == TokenType.TYPE_ARR) {
            if (annotation.arguments().size() != 1) {
                error(name, "`.arr` needs the type of its elements", "write it as `.arr<.int>` or `.int[]`");
                return TypePiece.UNKNOWN;
            }
            TypePiece element = resolveType(annotation.arguments().get(0));
            return element.isUnknown() ? element : TypePiece.array(element, -1);
        }

        String parameterName = name.getType() == TokenType.IDENTIFIER ? name.getImage() : name.getImage().replaceFirst("^\\.", "");
        if (currentScope.resolve("<" + parameterName + ">") instanceof TypeParameterSymbol parameter) return parameter.getType();

        if (name.getType() == TokenType.TYPE_CUSTOM && resolveName(name.getImage(), name) instanceof GenericSymbol generic) {
            List<TypePiece> arguments = new ArrayList<>();
            for (TypeRef argument : annotation.arguments()) arguments.add(resolveType(argument));
            return copyType(generic, arguments, name);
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
                if (symbol instanceof ImplementationSymbol implementation && implementation.isAbstract()) {
                    error(name, "`" + name.getImage() + "` is abstract, so no value has this type",
                        "use one of its traits as the type");
                    yield TypePiece.UNKNOWN;
                }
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
        /* @HINT: The functions of the standard library check their arguments in their own way */
        if (mode.isProduction() && !unit.isStandard() && !hasGuard(function.getBody())) {
            error(function.getName(), "`" + function.getName().getImage() + "` has no `guard` block",
                "`--build-mode=prod` needs invariants in every function");
        }
        if (registerFunctions) model.addFunction(new SemanticModel.FunctionBody(symbol, function, null, unit, model));
        checkBody(symbol, function.getParameters(), function.getBody());
    }

    /**
     * @HINT: A local function that uses nothing around it is like any other 
     * function. Only one that does is a value, with an environment.
     */
    private void checkLocalFunction(Function function, CallableTypeSymbol symbol) {
        symbol.setEnclosing(currentFunction);
        model.setLocalFunction(function, symbol);
        openFunctions.add(symbol);
        checkFunction(function, symbol);
        openFunctions.remove(symbol);

        if (!symbol.getCaptures().isEmpty()) {
            for (InnerUse use : innerUses) {
                if (use.symbol() != symbol) continue;
                error(use.at(), "`" + symbol.getName() + "` uses variables of the function around it, so it is not there yet for a function inside it",
                    "pass those variables to it as parameters");
            }
            symbol.makeClosure();
            BasicTypeSymbol value = new BasicTypeSymbol(function.getName(), symbol.asValueType(), false, true, currentFunction);
            value.setFunction(symbol);
            value.markUsed();
            currentScope.replace(symbol.getName(), value);
            model.setDeclaration(function, value);
        }
        innerUses.removeIf(use -> use.symbol() == symbol);
    }

    /** A function without a name. What its signature leaves out comes from the type that is expected here. */
    private TypePiece checkAnonymousFunction(AnonymousFunction expression, TypePiece expected) {
        Function function = expression.getFunction();
        ReturnSignature written = function.getReturnSignature();
        TypePiece.Signature wanted = expected != null && expected.is(Kind.FUNCTION)
            && expected.getSignature().parameters().size() == function.getParameters().size() ? expected.getSignature() : null;

        List<TypePiece> parameters = new ArrayList<>();
        for (Parameter parameter : function.getParameters()) {
            if (parameter.type() == null && wanted == null && mode.isProduction()) {
                error(parameter.name(), "the parameter `" + parameter.name().getImage() + "` has no type",
                    "`--build-mode=prod` needs a type here, because nothing around the function tells it");
            }
            parameters.add(parameter.type() != null ? resolveType(parameter.type())
                : wanted != null ? wanted.parameters().get(parameters.size()) : TypePiece.ANY);
        }
        boolean isOpen = written.type() == null && !written.isVoid() && wanted != null;
        CallableTypeSymbol symbol = new CallableTypeSymbol(
            "def", parameters, isOpen ? wanted.result() : resolveReturnType(written, function.getBody(), function.getName()),
            written.ejects() || (isOpen && wanted.ejects()), function, unit.getFileName(), null
        );
        symbol.makeClosure();
        symbol.setEnclosing(currentFunction);
        if (function.isEffectMarked() || (wanted != null && wanted.effectful())) symbol.allowEffects();

        model.setLocalFunction(function, symbol);
        model.setFunctionValue(expression, symbol);
        if (registerFunctions) model.addFunction(new SemanticModel.FunctionBody(symbol, function, null, unit, model));
        checkBody(symbol, function.getParameters(), function.getBody());

        if (symbol.getReturnType().isUnknown() || parameters.stream().anyMatch(TypePiece::isUnknown)) return TypePiece.UNKNOWN;
        changes.addFunctionValue(symbol);
        return symbol.asValueType();
    }

    /**
     * Give a function its own copy of a variable of the function around it. A
     * function in between has to keep one too, so that it can pass it on.
     */
    private BasicTypeSymbol capture(BasicTypeSymbol variable, CallableTypeSymbol function, Token at) {
        if (variable.getOwner() == function) return variable;
        if (function.getEnclosing() == null) return null;
        BasicTypeSymbol near = capture(variable, function.getEnclosing(), at);
        if (near == null || near.getType() == null) return near;
        return function.getCaptures().computeIfAbsent(near, key -> {
            BasicTypeSymbol copy = new BasicTypeSymbol(
                new Token(TokenType.IDENTIFIER, key.getName(), at.getLineNumber(), at.getColumnNumber()), key.getType(), false, true, function);
            copy.markCaptured();
            copy.markUsed();
            copy.setConstantValue(key.getConstantValue());
            copy.setVariant(key.getVariant());
            copy.setFunction(key.getFunction());
            return copy;
        });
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
        model.addFunction(new SemanticModel.FunctionBody(symbol, null, main, unit, model));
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
            changes.addParameter(variable, symbol, index);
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
            case Destructuring pattern -> checkDestructuring(pattern);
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
            case Dowhile loop -> {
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
                if (declareFunction(function) instanceof CallableTypeSymbol symbol) checkLocalFunction(function, symbol);
            }
            case FieldDefinition field -> checkFieldDefinition(field);
            case Struct struct -> {
                declareType(struct);
                completeType(struct);
            }
            case Enumeration enumeration -> {
                declareType(enumeration);
                completeType(enumeration);
            }
            case Trait trait -> {
                declareType(trait);
                completeType(trait);
            }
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
                currentFunction.getRole() == CallableTypeSymbol.Role.ENTRY ? "handle the error in a `use` block"
                    : currentFunction.getReturnType().is(Kind.FUNCTION) && currentFunction.getReturnType().getSignature().ejects()
                    ? "`->> .Err` belongs to the function that it returns here; to have both, put that type between `(` and `)`, as in `(.fn(.int) .int) ->> .Err`"
                    : "add `->> .Err` after its return type, or handle the error in a `use` block");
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
                if (declared == null && !insidePattern && mode.isProduction() && constant == null && !isRuntimeCall(declarator.value())) {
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
            /* @HINT: With a type like `.any`, the value alone doesn't tell which type is inside */
            if (!isMutable && type != null && !type.isDynamic()) symbol.setConstantValue(constant);
            if (!isMutable) symbol.protectContents();
            symbol.setVariant(variant);
            if (!isMutable && declarator.value() instanceof AnonymousFunction) symbol.setFunction(model.getFunctionValue(declarator.value()));
            define(symbol.getName(), symbol, declarator.name());
            model.setDeclaration(declarator, symbol);
            BasicTypeSymbol root = declarator.value() == null ? null : rootOf(declarator.value());
            if (root != null) changes.addAlias(symbol, root);
            /* @HINT: A `var` gets a copy instead */
            if (root != null && !isMutable && root.holdsGlobal()) symbol.shareGlobal();
        }
    }

    /** Check that a pattern fits its value, and declare its names. */
    private void checkDestructuring(Destructuring pattern) {
        Declarator hidden = pattern.getSource().getDeclarators().get(0);
        boolean outer = insidePattern;
        insidePattern = true;
        checkVariableDeclaration(pattern.getSource());

        BasicTypeSymbol symbol = model.getDeclaration(hidden);
        symbol.markUsed();
        /* @HINT: In a `match` item, or after `of X`, it is known which enum item the value is */
        if (hidden.value() instanceof Variable variable && model.getVariable(variable) != null) {
            symbol.setVariant(model.getVariable(variable).getVariant());
        }

        if (checkShape(pattern, symbol)) {
            for (Stmt part : pattern.getParts()) checkStatement(part);
        } else {
            /* @HINT: Declare the names anyway, so that the code after it isn't full of mistakes that aren't there */
            declareUnknown(pattern);
        }
        insidePattern = outer;
    }

    private void declareUnknown(Destructuring pattern) {
        for (Stmt part : pattern.getParts()) {
            if (part instanceof Destructuring inner) {
                declareUnknown(inner);
            } else {
                Declarator declarator = ((VariableDeclaration) part).getDeclarators().get(0);
                BasicTypeSymbol symbol = new BasicTypeSymbol(declarator.name(), TypePiece.UNKNOWN, true, true, currentFunction);
                define(symbol.getName(), symbol, declarator.name());
                model.setDeclaration(declarator, symbol);
            }
        }
    }

    private boolean checkShape(Destructuring pattern, BasicTypeSymbol source) {
        TypePiece type = source.getType();
        if (type == null || type.isUnknown()) return false;
        Token at = pattern.getAnchor();
        EnumVariant variant = source.getVariant();

        if (type.canBeNull()) {
            error(at, "this value is `" + type + "`, so it can be null and cannot be taken apart", "compare it with `null` first");
            return false;
        }
        if (pattern.isArray()) {
            if (type.is(Kind.ARRAY)) {
                int count = pattern.getNames().size();
                Expr value = pattern.getSource().getDeclarators().get(0).value();
                int known = value instanceof ArrayLiteral literal ? literal.getElements().size() : -1;
                if (known >= 0 && (pattern.getRest() == null ? known != count : known < count)) {
                    error(at, "the pattern takes " + count + " value(s), but the array has " + known);
                }
                return true;
            }
            if (type.is(Kind.ENUM) && variant != null) {
                int count = variant.types().size();
                if (pattern.getNames().size() > count || (pattern.getRest() == null && pattern.getNames().size() < count)) {
                    error(at, "`" + variant.name() + "` has " + count + " value(s), but the pattern takes " + pattern.getNames().size(),
                        pattern.getNames().size() < count ? "add `...` to leave out the rest" : null);
                    return false;
                }
                return true;
            }
            error(at, "a value of type `" + type + "` cannot be taken apart with `[` and `]`", type.is(Kind.ENUM)
                ? "only a `match` item such as `" + type + " of ...` tells which enum item it is"
                : type.is(Kind.STRUCT) ? "use `{` and `}`" : null);
            return false;
        }

        Collection<String> fields = null;
        if (type.is(Kind.ENUM)) {
            if (variant == null) {
                error(at, "it is not known here which item of `" + type + "` this value is",
                    "take it apart in a `match` item, e.g. `" + type + " of ... { ... } => ...`");
                return false;
            }
            fields = variant.fieldNames();
            if (fields.isEmpty()) {
                error(at, "the values of `" + variant.name() + "` have no names", "use `[` and `]`");
                return false;
            }
        } else if (type.getDeclaration() instanceof ImplementationSymbol || type.getDeclaration() instanceof TraitSymbol) {
            if (pattern.getRest() == null) {
                error(at, "`" + type + "` is not a plain struct, so the pattern needs a `...`", "add `...` at the end");
            }
            return true;
        } else if (type.is(Kind.STRUCT)) {
            fields = type.getDeclaration().getMembers().keySet();
        }
        if (fields == null) {
            error(at, "a value of type `" + type + "` cannot be taken apart with `{` and `}`",
                type.is(Kind.ARRAY) ? "use `[` and `]`" : null);
            return false;
        }
        List<String> missing = new ArrayList<>(fields);
        pattern.getNames().forEach(name -> missing.remove(name.getImage()));
        if (pattern.getRest() == null && !missing.isEmpty()) {
            error(at, "the pattern leaves out " + String.join(", ", missing), "take them too, or add `...` to leave them out");
        }
        return true;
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
            /* @HINT: When the item holds one struct, the literal can also be the value of that struct */
            TypePiece only = variant.types().size() == 1 && variant.fieldNames().isEmpty() ? variant.types().get(0) : null;
            if (only != null && only.is(Kind.STRUCT) && literal.getFields().stream().allMatch(field -> field.name() != null)) {
                checkExpression(literal, only);
                model.setWrapper(literal, variant);
                return variant.owner().getType();
            }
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

        if (target.isSameApartFromNull(source) || target.canStandFor(source)) {
            if (!source.canBeNull() || target.canBeNull()) return true;
            String message = where + " is `" + target + "`, but this value can be null";
            String advice = "compare it with `null` first, or write the type as `&" + target + "`";
            if (value instanceof Variable variable && model.getVariable(variable) != null && !model.getVariable(variable).isGlobal()) {
                model.setNullCheck(value, new SemanticModel.NullCheck(message, advice));
                return true;
            }
            error(at, message, value instanceof FieldAccess || value instanceof Index
                ? "copy it into a variable and compare that with `null` first, or write the type as `&" + target + "`" : advice);
            return false;
        }

        if (target.getDeclaration() instanceof TraitSymbol trait && source.getDeclaration() instanceof ImplementationSymbol from
                && target.is(Kind.STRUCT)) {
            String missing = from.findMissing(trait);
            if (missing == null) return requireAssignable(value, source.canBeNull() ? target.asNullable() : target, target, where);
            error(at, where + " is `" + target + "`, but this value is `" + source + "`", missing.isEmpty()
                ? "`" + from.getName() + "` does not implement the trait"
                : "`" + from.getName() + "` does not pass on `" + missing + "`; add it to its `inherits { ... };`");
            return false;
        }

        if (source.is(Kind.FUNCTION) || target.is(Kind.FUNCTION)) {
            boolean areBoth = source.is(Kind.FUNCTION) && target.is(Kind.FUNCTION);
            boolean isAboutEffects = areBoth && TypePiece.function(target.getSignature().parameters(), target.getSignature().result(),
                target.getSignature().ejects(), true).canStandFor(source);
            Object called = model.getFunctionValue(value) == null || value instanceof AnonymousFunction ? null : model.getFunctionValue(value).getName();
            error(at, where + " is `" + target + "`, but this value is `" + source + "`",
                isAboutEffects ? "this function can do I/O, so the type has to say so: `<%IO> " + target + "`"
                    : areBoth ? "the types of the parameters and of the result, and `->> .Err`, have to be the same; put the call in a `def (...) { ... }` to change them"
                    : target.isDynamic() ? "a dynamic type cannot hold a function"
                    : called != null ? "call it with `call: " + called + "(...)`" : null);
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
        TypePiece outerExpected = expectedType;
        expectedType = expected;
        TypePiece type = checkExpressionKind(expression, expected);
        expectedType = outerExpected;
        model.setType(expression, type);
        return type;
    }

    private TypePiece checkExpressionKind(Expr expression, TypePiece expected) {
        return switch (expression) {
            case Literal literal -> checkLiteral(literal);
            case FormattedString text -> {
                for (Expr part : text.getParts()) {
                    TypePiece type = checkExpression(part, null);
                    if (type.is(Kind.VOID)) error(part.getAnchor(), "this call returns nothing, so it cannot be part of a string");
                    if (type.is(Kind.FUNCTION)) error(part.getAnchor(), "a function cannot be part of a string");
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
            case AnonymousFunction function -> checkAnonymousFunction(function, expected);
            default -> throw new IllegalStateException("Unexpected expression: " + expression.getClass().getSimpleName());
        };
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
                BasicTypeSymbol copy = capture(found, currentFunction, name);
                if (copy == null) {
                    error(name, "a generic function cannot use `" + name.getImage() + "` from the function around it",
                        "pass it as a parameter");
                    return TypePiece.UNKNOWN;
                }
                if (receiver != null && receiver.isActor() && found.getType() == receiver.getType() && name.getImage().equals("self")) {
                    error(name, "a function that is a value cannot use the `self` of an actor, because another actor could call it",
                        "copy the fields that it needs into variables first");
                }
                found = copy;
            }
            model.setVariable(variable, found);
            model.setConstant(variable, found.getConstantValue());
            if (found.getType() != null) return found.getType();
            /* @HINT: The first assignment gives the variable its type; anything before that has nothing to go by */
            if (found != beingSettled) {
                error(name, "`" + name.getImage() + "` has no type yet", "give it a type or a value where it is declared");
            }
            return TypePiece.UNKNOWN;
        }

        if (symbol instanceof InvalidSymbol) return TypePiece.UNKNOWN;
        if (symbol instanceof CallableTypeSymbol || symbol instanceof GenericSymbol) {
            return checkFunctionName(variable, symbol, name);
        }
        if (symbol == null && library.resolve(name.getImage()) != null) {
            error(name, "`" + name.getImage() + "` belongs to the runtime, so it is not a value by itself",
                "put the call in a function, as in `def (...) { retn call: " + name.getImage() + "(...); }`");
            return TypePiece.UNKNOWN;
        }
        if (resolveName("." + name.getImage(), name) != null) {
            error(name, "`" + name.getImage() + "` is a type, not a value");
            return TypePiece.UNKNOWN;
        }
        error(name, "`" + name.getImage() + "` is not defined", helpForMissing(name.getImage()));
        return TypePiece.UNKNOWN;
    }

    /** The name of a function without a call, which stands for the function itself. */
    private TypePiece checkFunctionName(Expr expression, Symbol symbol, Token name) {
        if (!(symbol instanceof CallableTypeSymbol function)) {
            error(name, "`" + name.getImage() + "` is generic, so it is not known which copy of it this is",
                "put the call in a function, as in `def (x .int) .int { retn call: " + name.getImage() + "(x); }`");
            return TypePiece.UNKNOWN;
        }
        if (openFunctions.contains(function)) innerUses.add(new InnerUse(function, name));
        if (function.getReturnType().isUnknown() || function.getParameterTypes().stream().anyMatch(TypePiece::isUnknown)) return TypePiece.UNKNOWN;
        model.setFunctionValue(expression, function);
        changes.addFunctionValue(function);
        return function.asValueType();
    }

    /**
     * The enum that an expression names (e.g., `ShipState` in
     * `ShipState:SINK`), or null when it is an ordinary value.
     */
    private ComplexTypeSymbol namedType(Expr expression, Symbol.Kind kind) {
        if (!(expression instanceof Variable variable)) return null;
        Token name = variable.getIdentifier();
        if (currentScope.resolve(name.getImage()) != null) return null;

        Symbol found = resolveName("." + name.getImage(), name);
        if (found instanceof GenericSymbol generic) {
            boolean isEnum = generic.getDefinition() instanceof Enumeration;
            if (isEnum != (kind == Symbol.Kind.ENUM)) return null;
            TypePiece type = copyForValue(generic, name);
            return type.isUnknown() ? null : type.getDeclaration();
        }
        return found instanceof ComplexTypeSymbol symbol && symbol.getKind() == kind ? symbol : null;
    }

    private EnumVariant namedVariant(Expr expression) {
        if (!(expression instanceof FieldAccess access)) return null;
        ComplexTypeSymbol owner = namedType(access.getTarget(), Symbol.Kind.ENUM);
        if (owner == null && isGenericName(access.getTarget())) return null;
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
            if (aliased != null && aliased.unit() != null && aliased.unit().exports(field.getImage())
                    && aliased.unit().getGlobalScope().resolveLocal(field.getImage()) instanceof CallableTypeSymbol function) {
                return checkFunctionName(access, function, field);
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

        if (target.getDeclaration() instanceof TraitSymbol || target.getDeclaration() instanceof ImplementationSymbol) {
            return checkMemberAccess(access, target);
        }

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
        given = index.getTarget() instanceof FieldAccess item
            ? new Given(item.getField().getImage(), List.of(new FieldInit(null, index.getPosition()))) : null;
        EnumVariant variant = namedVariant(index.getTarget());
        given = null;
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
            } else if (other.is(Kind.FUNCTION)) {
                error(operator, "a function cannot be part of a string");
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

    private boolean canBeTheSame(TypePiece trait, TypePiece value) {
        return trait.getDeclaration() instanceof TraitSymbol wanted && trait.is(Kind.STRUCT) && value.is(Kind.STRUCT)
            && value.getDeclaration() instanceof ImplementationSymbol implementation && implementation.findMissing(wanted) == null;
    }

    private void checkComparable(Token at, Expr leftExpr, TypePiece left, Expr rightExpr, TypePiece right) {
        if (left.isUnknown() || right.isUnknown()) return;
        if ((left.is(Kind.FUNCTION) && !right.is(Kind.NIL)) || (right.is(Kind.FUNCTION) && !left.is(Kind.NIL))) {
            error(at, "a function can only be compared with `null`");
            return;
        }
        if (left.isDynamic() || right.isDynamic()) return;

        if (left.is(Kind.NIL) || right.is(Kind.NIL)) {
            TypePiece other = left.is(Kind.NIL) ? right : left;
            if (!other.canBeNull()) {
                warning(at, "`" + other + "` is never null, so this comparison always gives the same answer",
                    other.isNumeric() || other.is(Kind.BOOLEAN) ? null : "write the type as `&" + other + "` to allow null");
            }
            return;
        }
        if (left.isSameApartFromNull(right)) return;

        /* @HINT: The value behind a trait can be this very object */
        if (canBeTheSame(left, right) || canBeTheSame(right, left)) return;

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

        beingSettled = unsettled;
        TypePiece target = checkExpression(assignment.getLeft(), null);
        beingSettled = null;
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
            if (symbol.isCaptured()) {
                reportCaptured(symbol, operator);
                return;
            }
            error(operator, "`" + symbol.getName() + "` cannot be changed after it has a value",
                symbol.isGlobal() ? "copy it into a `var` first" : null);
        } else if (model.getVariant(target) != null || model.getVariable(target) != null) {
            error(operator, "this value cannot be changed");
        } else {
            checkContents(target, operator);
        }
    }

    private void reportCaptured(BasicTypeSymbol symbol, Token at) {
        error(at, "`" + symbol.getName() + "` belongs to the function around this one, so it cannot change in here",
            "this function has the value from the moment it was made; copy it into a `var` with another name, or return the new value");
    }

    /** The variable that a value is, or is a part of; null when it comes from somewhere else. */
    private BasicTypeSymbol rootOf(Expr expression) {
        Expr owner = expression;
        while (!(owner instanceof Variable)) {
            if (model.getVariable(owner) != null) return model.getVariable(owner); // @HINT: a constant of another file
            if (owner instanceof FieldAccess access) owner = access.getTarget();
            else if (owner instanceof Index index) owner = index.getTarget();
            else return null;
        }
        return model.getVariable(owner);
    }

    /**
     * Check a change to a field or an element of `target`, or to what is inside.
     *
     * @NOTE: A global can never change, so that is an error. For a local `const`
     * it is a warning for one release, so that programs can be updated; after 
     * that it becomes an error too.
     */
    private void checkContents(Expr target, Token at) {
        BasicTypeSymbol symbol = rootOf(target);
        if (symbol == null) return;
        changes.addChange(symbol);
        if (!symbol.hasProtectedContents()) return;
        if (symbol.isCaptured()) {
            reportCaptured(symbol, at);
            return;
        }
        if (symbol.holdsGlobal()) {
            error(at, "`" + symbol.getName() + "` is " + (symbol.isGlobal() ? "a" : "the value of a") + " global `const`, so what is inside it cannot change",
                "make it a `var` inside a function, and pass it to the functions that need it");
            return;
        }
        warning(at, "`" + symbol.getName() + "` is a `const`, so what is inside it should not change",
            "declare it with `var`; the next release of antroc makes this an error");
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

        if (isSuper(call.getCallee())) return checkSuperCall(call);
        if (call.isOnValue()) return checkValueCall(call, call.getCallee());
        if (call.getCallee() == null) {
            Symbol found = resolveName(name.getImage(), name);
            if (found instanceof GenericSymbol generic && generic.getDefinition() instanceof Function) {
                return checkGenericCall(call, generic);
            }
            if (found instanceof BasicTypeSymbol variable && (variable.getType() == null || variable.getType().is(Kind.FUNCTION))) {
                return checkValueCall(call, new Variable(name));
            }
            if (found instanceof CallableTypeSymbol function) {
                symbol = function;
                if (function != currentFunction && openFunctions.contains(function)) innerUses.add(new InnerUse(function, name));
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
            } else if (prefix != null && resolveName("." + prefix, name) instanceof ImplementationSymbol implementation) {
                return checkCreation(call, implementation);
            } else if (prefix != null && findAlias(prefix) != null
                    && findAlias(prefix).unit() != null && findAlias(prefix).unit().exports(name.getImage())
                    && findAlias(prefix).unit().getGlobalScope().resolveLocal(name.getImage()) instanceof GenericSymbol generic) {
                return checkGenericCall(call, generic);
            } else if (prefix != null && findAlias(prefix) != null) {
                symbol = resolveInModule(findAlias(prefix), name, prefix);
            } else if (prefix != null && resolveName("." + prefix, name) instanceof InvalidSymbol) {
                return checkArgumentsOnly(call);
            } else {
                return checkMethodCall(call);
            }
        }

        if (symbol == null) return checkArgumentsOnly(call);
        if (symbol.getBinding() != null && symbol.getBinding().symbolName().equals("antro_empty_array")) return checkEmptyArray(call, symbol);
        return checkArguments(call, symbol);
    }

    /** `call: emptyArray<T>(limit)`, which no signature can describe. */
    private TypePiece checkEmptyArray(Call call, CallableTypeSymbol symbol) {
        TypePiece element = call.getTypeArguments().size() == 1 ? resolveType(call.getTypeArguments().get(0)) : null;
        if (element == null) {
            error(call.getIdentifier(), "`emptyArray` needs the type of the elements", "write it between `<` and `>`, as in `call: emptyArray<.int>(8)`");
        }
        if (element == null || element.isUnknown()) return checkArgumentsOnly(call);
        return checkArguments(call, new CallableTypeSymbol(
            symbol.getName(), symbol.getParameterTypes(), TypePiece.array(element, -1), false, null, null, symbol.getBinding()));
    }

    /** A call to whatever function a value stands for. */
    private TypePiece checkValueCall(Call call, Expr value) {
        Token name = call.getIdentifier();
        TypePiece type = checkExpression(value, null);
        if (type.isUnknown()) return checkArgumentsOnly(call);
        if (!type.is(Kind.FUNCTION)) {
            error(name, "this is `" + type + "`, which is not a function");
            return checkArgumentsOnly(call);
        }
        BasicTypeSymbol variable = model.getVariable(value);
        if (type.canBeNull()) {
            String message = "this function can be null", advice = "compare it with `null` first";
            if (value instanceof Variable && !variable.isGlobal()) {
                model.setNullCheck(value, new SemanticModel.NullCheck(message, advice));
            } else {
                error(name, message, "copy it into a variable and compare that with `null` first");
            }
        }
        model.setCalledValue(call, value);
        String title = value instanceof Index ? "this function" : name.getImage();
        return checkArguments(call, CallableTypeSymbol.onValue(title, type, value instanceof Variable ? variable.getFunction() : null));
    }

    private TypePiece checkArgumentsOnly(Call call) {
        for (Expr argument : call.getArguments()) checkExpression(argument, null);
        return TypePiece.UNKNOWN;
    }

    private TypePiece checkArguments(Call call, CallableTypeSymbol symbol) {
        List<Expr> arguments = call.getArguments();
        model.setCall(call, symbol);
        if (!call.getTypeArguments().isEmpty() && symbol.getDefinition() != null && symbol.getDefinition().getTypeParameters().isEmpty()) {
            error(call.getIdentifier(), "`" + symbol.getName() + "` is not generic, so it takes no types between `<` and `>`");
        }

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
            if (symbol.getBinding() == null && !sendsMessage(symbol) && rootOf(arguments.get(index)) != null) {
                changes.addArgument(symbol.getTarget() == null ? symbol : symbol.getTarget(), index, rootOf(arguments.get(index)), arguments.get(index).getAnchor(), unit.getFileName());
            }
        }
        boolean isMethod = symbol.getRole() == CallableTypeSymbol.Role.METHOD || symbol.getRole() == CallableTypeSymbol.Role.TRAIT_METHOD;
        if (isMethod && !sendsMessage(symbol) && rootOf(call.getCallee()) != null) {
            changes.addObject(symbol, rootOf(call.getCallee()), call.getIdentifier(), unit.getFileName());
        }
        return symbol.getReturnType();
    }

    /** Whether a call can go to an actor, which works on copies of the arguments. */
    private boolean sendsMessage(CallableTypeSymbol symbol) {
        return symbol.getRole() == CallableTypeSymbol.Role.SPAWN
            || (symbol.getReceiver() instanceof ImplementationSymbol implementation && implementation.isActor());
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
        if (target.getDeclaration() instanceof TraitSymbol || target.getDeclaration() instanceof ImplementationSymbol) {
            return checkMemberCall(call, target);
        }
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

        if (ARRAY_CHANGES.contains(call.getIdentifier().getImage())) checkContents(call.getCallee(), call.getIdentifier());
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
            given = new Given(literal.getTypeName() instanceof FieldAccess item ? item.getField().getImage() : null, literal.getFields());
            EnumVariant variant = namedVariant(literal.getTypeName());
            if (variant != null) return checkPayload(literal, literal.getFields(), literal.getBracket(), variant);

            ComplexTypeSymbol struct = namedType(literal.getTypeName(), Symbol.Kind.STRUCT);
            given = null;
            if (struct == null) {
                boolean reported = literal.getTypeName() instanceof Variable variable
                    && resolveName("." + variable.getIdentifier().getImage(), variable.getIdentifier()) instanceof InvalidSymbol;
                if (!reported && !isGenericName(literal.getTypeName()) && !(literal.getTypeName() instanceof FieldAccess access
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

            if (arm.pattern() != null) {
                checkDestructuring(arm.pattern());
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
        if (type.is(Kind.FUNCTION)) {
            error(arm.token(), "a `match` cannot look for a function");
            return null;
        }

        BasicTypeSymbol symbol = new BasicTypeSymbol(match.getSubject().getIdentifier(), type, false, true, currentFunction);
        /* @HINT: It is still the same variable, only its type is known better */
        BasicTypeSymbol outer = model.getVariable(match.getSubject());
        if (outer != null && outer.hasProtectedContents()) symbol.protectContents();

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

    /* =========================
       GENERICS
       ========================= */

    /** Whether a name belongs to a generic type whose type parameters could not be worked out. */
    private boolean isGenericName(Expr expression) {
        return expression instanceof Variable variable && currentScope.resolve(variable.getIdentifier().getImage()) == null
            && resolveName("." + variable.getIdentifier().getImage(), variable.getIdentifier()) instanceof GenericSymbol;
    }

    /**
     * The copy of a generic type for a set of types. Missing ones take their default.
     */
    private TypePiece copyType(GenericSymbol generic, List<TypePiece> arguments, Token at) {
        List<TypePiece> types = completeArguments(generic, arguments, at);
        if (types == null) return TypePiece.UNKNOWN;
        if (generic.getCopies().get(types) instanceof ComplexTypeSymbol copy) return copy.getType();

        if (copyDepth >= MAX_COPY_DEPTH) {
            error(at, "`" + generic.getName() + "` needs an endless number of copies of itself",
                "a generic type cannot contain itself with a larger type");
            return TypePiece.UNKNOWN;
        }
        boolean isEnum = generic.getDefinition() instanceof Enumeration;
        ComplexTypeSymbol copy = new ComplexTypeSymbol(
            nameOfCopy(generic, types), isEnum ? Symbol.Kind.ENUM : Symbol.Kind.STRUCT, generic.getUnit().getFileName()
        );
        copy.setOrigin(generic, types);
        generic.getCopies().put(types, copy);

        copyDepth++;
        SemanticModel outer = model;
        model = new SemanticModel(mainModel);
        inUnit(generic.getUnit(), scopeOfCopy(generic, types), () -> {
            if (isEnum) fillEnum(copy, (Enumeration) generic.getDefinition()); else fillStruct(copy, (Struct) generic.getDefinition());
        });
        model = outer;
        copyDepth--;
        return copy.getType();
    }

    private List<TypePiece> completeArguments(GenericSymbol generic, List<TypePiece> arguments, Token at) {
        List<TypeParameter> parameters = generic.getParameters();
        if (arguments.size() > parameters.size()) {
            error(at, "`" + generic.getName() + "` takes " + parameters.size() + " type" + (parameters.size() == 1 ? "" : "s")
                + " between `<` and `>`, but this has " + arguments.size());
            return null;
        }
        List<TypePiece> types = new ArrayList<>(arguments);
        for (int index = 0; index < parameters.size(); index++) {
            if (index >= types.size()) types.add(null);
            if (types.get(index) == null) {
                TypeRef fallback = parameters.get(index).defaultType();
                if (fallback == null) {
                    error(at, "the type `" + parameters.get(index).name().getImage() + "` of `" + generic.getName() + "` cannot be told from here",
                        "write it between `<` and `>`" + (generic.getDefinition() instanceof Function ? "" : ", in the type of the variable"));
                    return null;
                }
                List<TypePiece> known = List.copyOf(types.subList(0, index));
                TypePiece[] result = new TypePiece[1];
                inUnit(generic.getUnit(), scopeOfCopy(generic, known), () -> result[0] = resolveType(fallback));
                types.set(index, result[0]);
            }
            TypePiece type = types.get(index);
            if (type.isUnknown()) return null;
            if (type.is(Kind.VOID) || type.is(Kind.NIL)) {
                error(at, "`" + type + "` cannot stand for a type parameter");
                return null;
            }
        }
        return types;
    }

    private LexicalScopeChain scopeOfCopy(GenericSymbol generic, List<TypePiece> types) {
        LexicalScopeChain scope = new LexicalScopeChain(generic.getScope());
        for (int index = 0; index < types.size(); index++) {
            String name = generic.getParameters().get(index).name().getImage();
            scope.define("<" + name + ">", new TypeParameterSymbol(name, types.get(index)));
        }
        return scope;
    }

    private String nameOfCopy(GenericSymbol generic, List<TypePiece> types) {
        String title = generic.getName() + "<" + String.join(", ", types.stream().map(TypePiece::toString).toList()) + ">";
        return title.length() <= LONGEST_TITLE ? title : title.substring(0, LONGEST_TITLE - 3) + "...";
    }

    // @INFO: The values that a generic struct or enum item is being made from, to work its types out
    private record Given(String item, List<FieldInit> fields) {}

    private Given given = null;

    /**
     * The copy of a generic type that a literal makes a value of: the one that
     * the surrounding code expects, or else the one that fits the values.
     */
    private TypePiece copyForValue(GenericSymbol generic, Token at) {
        if (expectedType != null && expectedType.getDeclaration() != null && expectedType.getDeclaration().getOrigin() == generic) {
            return expectedType.getDeclaration().getType();
        }
        TypePiece[] found = new TypePiece[generic.getParameters().size()];
        if (given != null) {
            List<TypeRef> written = new ArrayList<>();
            List<String> names = new ArrayList<>();
            if (generic.getDefinition() instanceof Struct struct) {
                for (FieldDeclaration field : struct.getFields()) { names.add(field.name().getImage()); written.add(field.type()); }
            } else {
                for (EnumItem item : ((Enumeration) generic.getDefinition()).getItems()) {
                    if (!item.name().getImage().equals(given.item())) continue;
                    written.addAll(item.types());
                    for (FieldDeclaration field : item.fields()) { names.add(field.name().getImage()); written.add(field.type()); }
                }
            }
            List<FieldInit> fields = given.fields();
            given = null;
            for (int index = 0; index < fields.size(); index++) {
                Token name = fields.get(index).name();
                int position = name == null ? index : names.indexOf(name.getImage());
                if (position < 0 || position >= written.size()) continue;
                match(generic, written.get(position), checkExpression(fields.get(index).value(), null), found);
            }
        }
        return copyType(generic, java.util.Arrays.asList(found), at);
    }

    /** Compare a type with type parameters to an actual type, and note what the parameters stand for. */
    private void match(GenericSymbol generic, TypeRef written, TypePiece actual, TypePiece[] found) {
        if (actual.isUnknown() || actual.is(Kind.NIL) || actual.is(Kind.VOID)) return;

        if (!written.dimensions().isEmpty()) {
            if (!actual.is(Kind.ARRAY)) return;
            List<Long> rest = written.dimensions().subList(0, written.dimensions().size() - 1);
            match(generic, new TypeRef(written.name(), written.arguments(), rest, false, written.signature(), written.group()), actual.getElementType(), found);
            return;
        }
        if (written.group() != null) {
            match(generic, written.group(), actual, found);
            return;
        }
        if (written.signature() != null) {
            if (!actual.is(Kind.FUNCTION) || actual.getSignature().parameters().size() != written.signature().parameters().size()) return;
            for (int index = 0; index < written.signature().parameters().size(); index++) {
                match(generic, written.signature().parameters().get(index), actual.getSignature().parameters().get(index), found);
            }
            if (written.signature().result() != null) match(generic, written.signature().result(), actual.getSignature().result(), found);
            return;
        }
        if (written.name().getType() == TokenType.TYPE_ARR && written.arguments().size() == 1) {
            if (actual.is(Kind.ARRAY)) match(generic, written.arguments().get(0), actual.getElementType(), found);
            return;
        }
        if (written.arguments().isEmpty()) {
            for (int index = 0; index < found.length; index++) {
                if (!generic.getParameters().get(index).name().getImage().equals(written.name().getImage())) continue;
                TypePiece type = written.reference() ? withoutNull(actual) : actual;
                if (found[index] == null) found[index] = type;
            }
            return;
        }
        if (actual.getDeclaration() == null || actual.getDeclaration().getOrigin() == null) return;
        List<TypePiece> arguments = actual.getDeclaration().getTypeArguments();
        if (!actual.getDeclaration().getOrigin().getName().equals(written.name().getImage().substring(1))) return;
        for (int index = 0; index < Math.min(arguments.size(), written.arguments().size()); index++) {
            match(generic, written.arguments().get(index), arguments.get(index), found);
        }
    }

    /** The same for a function without a name, whose body can only be checked once all types are known. */
    private void matchSignature(GenericSymbol generic, TypeRef written, Function actual, TypePiece[] found) {
        TypeRef.Signature signature = written.signature();
        if (signature == null || !written.dimensions().isEmpty() || signature.parameters().size() != actual.getParameters().size()) return;
        for (int index = 0; index < actual.getParameters().size(); index++) {
            TypeRef type = actual.getParameters().get(index).type();
            if (type != null) match(generic, signature.parameters().get(index), resolveType(type), found);
        }
        if (signature.result() != null && actual.getReturnSignature().type() != null) {
            match(generic, signature.result(), resolveType(actual.getReturnSignature().type()), found);
        }
    }

    private TypePiece withoutNull(TypePiece type) {
        if (!type.canBeNull() || type.isDynamic()) return type;
        return switch (type.getKind()) {
            case ARRAY -> TypePiece.array(type.getElementType(), type.getMaximumSize());
            case STRUCT, ENUM -> type.getDeclaration().getType();
            case STRING -> TypePiece.STRING;
            case ERROR -> TypePiece.ERROR;
            case FUNCTION -> TypePiece.function(type.getSignature().parameters(), type.getSignature().result(),
                type.getSignature().ejects(), type.getSignature().effectful());
            default -> type;
        };
    }

    private TypePiece checkGenericCall(Call call, GenericSymbol generic) {
        Function function = (Function) generic.getDefinition();
        TypePiece[] found = new TypePiece[Math.max(generic.getParameters().size(), call.getTypeArguments().size())];
        for (int index = 0; index < call.getTypeArguments().size(); index++) {
            found[index] = resolveType(call.getTypeArguments().get(index));
        }

        if (java.util.Arrays.asList(found).contains(null)) {
            /* @HINT: A literal fits several types, so the other arguments have the first say */
            int count = Math.min(call.getArguments().size(), function.getParameters().size());
            for (boolean constants : new boolean[] { false, true }) {
                for (int index = 0; index < count; index++) {
                    TypeRef written = function.getParameters().get(index).type();
                    if (call.getArguments().get(index) instanceof AnonymousFunction) continue;
                    TypePiece actual = checkExpression(call.getArguments().get(index), null);
                    boolean isConstant = model.getConstant(call.getArguments().get(index)) != null;
                    if (written != null && isConstant == constants) match(generic, written, actual, found);
                }
            }
        }
        for (int index = 0; index < Math.min(call.getArguments().size(), function.getParameters().size()); index++) {
            if (call.getArguments().get(index) instanceof AnonymousFunction argument && function.getParameters().get(index).type() != null) {
                matchSignature(generic, function.getParameters().get(index).type(), argument.getFunction(), found);
            }
        }
        CallableTypeSymbol symbol = copyFunction(generic, java.util.Arrays.asList(found), call.getIdentifier());
        return symbol == null ? checkArgumentsOnly(call) : checkArguments(call, symbol);
    }

    private CallableTypeSymbol copyFunction(GenericSymbol generic, List<TypePiece> arguments, Token at) {
        List<TypePiece> types = completeArguments(generic, arguments, at);
        if (types == null) return null;
        if (generic.getCopies().get(types) instanceof CallableTypeSymbol copy) return copy;

        if (copyDepth >= MAX_CALL_DEPTH) {
            error(at, "`" + generic.getName() + "` needs an endless number of copies of itself",
                "every call to it uses a larger type than the one before");
            return null;
        }
        Function function = (Function) generic.getDefinition();
        String name = nameOfCopy(generic, types);
        String origin = "this is in `" + name + "`, for the call at " + unit.getFileName() + ":" + at.getLineNumber();
        LexicalScopeChain scope = scopeOfCopy(generic, types);
        CallableTypeSymbol[] result = new CallableTypeSymbol[1];
        SemanticModel own = new SemanticModel(mainModel);
        SemanticModel outer = model;
        String outerOrigin = copyOrigin;
        model = own;
        copyOrigin = origin;
        inUnit(generic.getUnit(), scope, () -> result[0] = signatureOf(function, name));
        model = outer;
        copyOrigin = outerOrigin;

        CallableTypeSymbol symbol = result[0];
        symbol.markCopy(generic.getName() + "<" + String.join(", ", types.stream().map(TypePiece::getUniqueName).toList()) + ">", generic.getHome());
        if (generic.getReceiver() != null) {
            symbol.asMember(CallableTypeSymbol.Role.METHOD, generic.getReceiver(), generic.getOwner());
        }
        generic.getCopies().put(types, symbol);

        int depth = copyDepth + 1;
        boolean register = generic.getReceiver() == null || !generic.getReceiver().isAbstract();
        pendingCopies.add(() -> {
            copyDepth = depth;
            copyOrigin = origin;
            model = own;
            registerFunctions = register;
            inUnit(generic.getUnit(), scope, () -> {
                if (generic.getReceiver() == null) {
                    checkFunction(function, symbol);
                } else {
                    checkMethod(generic.getReceiver(), generic.getOwner(), function, symbol, own);
                }
            });
            registerFunctions = true;
            model = mainModel;
            copyOrigin = null;
            copyDepth = 0;
        });
        return symbol;
    }

    /* =========================
       IMPLEMENTATIONS
       ========================= */

    private List<ImplementationSymbol> declareImplementations() {
        List<ImplementationSymbol> all = new ArrayList<>();
        for (CompilationUnit next : units) {
            enter(next);
            for (Stmt definition : unit.getProgram().getDefinitions()) {
                if (definition instanceof Implementation implementation
                        && currentScope.resolveLocal("." + implementation.getName().getImage()) instanceof ImplementationSymbol symbol
                        && symbol.getDefinition() == implementation) {
                    all.add(symbol);
                    resolveParents(symbol);
                    collectMethods(symbol);
                }
            }
        }
        /* @HINT: A loop in the inheritance would make every later step endless */
        for (ImplementationSymbol symbol : all) {
            if (inheritsFrom(symbol, symbol, new HashSet<>())) {
                diagnostics.error(symbol.getFileName(), symbol.getDefinition().getName(), "`" + symbol.getName() + "` inherits from itself");
                symbol.getParents().clear();
            }
        }
        return all;
    }

    private boolean inheritsFrom(ImplementationSymbol from, ImplementationSymbol target, Set<ImplementationSymbol> seen) {
        for (ImplementationSymbol parent : from.getParents()) {
            if (parent == target || (seen.add(parent) && inheritsFrom(parent, target, seen))) return true;
        }
        return false;
    }

    private void resolveParents(ImplementationSymbol symbol) {
        for (Token name : symbol.getDefinition().getParentNames()) {
            Symbol parent = resolveName("." + name.getImage(), name);
            if (parent instanceof TraitSymbol trait) {
                if (symbol.getTraits().contains(trait)) error(name, "the trait `" + name.getImage() + "` is listed twice");
                else symbol.getTraits().add(trait);
            } else if (parent instanceof ImplementationSymbol implementation) {
                if (!implementation.isAbstract()) {
                    error(name, "`" + name.getImage() + "` is not abstract, so `" + symbol.getName() + "` cannot inherit from it",
                        "only `impl abstract` can be a parent");
                } else {
                    symbol.getParents().add(implementation);
                }
            } else if (parent == null) {
                error(name, "`" + name.getImage() + "` is not defined", name.getImage().equals("Actor")
                    ? "add `require: \"actors.module\";` at the top" : helpForMissing("." + name.getImage()));
            } else {
                error(name, "`" + name.getImage() + "` is neither a trait nor an abstract implementation");
            }
        }
    }

    private void collectMethods(ImplementationSymbol symbol) {
        for (ImplementationItem item : symbol.getDefinition().getItems()) {
            Function function = item.function();
            String name = function.getName().getImage();
            boolean isMethod = item.visibility() != null || !(name.equals("init") || name.equals("entry"));
            if (!isMethod) {
                if ((name.equals("init") ? symbol.getInit() : symbol.getEntry()) != null) {
                    error(function.getName(), "`" + symbol.getName() + "` has more than one `" + name + "`");
                } else if (name.equals("init")) {
                    symbol.setInit(function);
                } else {
                    symbol.setEntry(function);
                }
                continue;
            }
            boolean isPublic = item.visibility() == null || item.visibility().getImage().equals("publ");
            if (symbol.getMethods().putIfAbsent(name, new ImplementationSymbol.Method(function.getName(), function, isPublic)) != null) {
                error(function.getName(), "the function `" + name + "` is defined twice");
            }
        }
    }

    private void completeImplementations(List<ImplementationSymbol> all) {
        for (ImplementationSymbol symbol : all) {
            for (ImplementationSymbol part : symbol.getTree()) {
                inUnit(part.getUnit(), part.getUnit().getGlobalScope(), () -> compileSignatures(symbol, part));
            }
        }
        for (ImplementationSymbol symbol : all) discoverFields(symbol);
        for (ImplementationSymbol symbol : all) {
            new InheritanceRules(diagnostics).check(symbol);
            if (!symbol.isAbstract()) mainModel.addImplementation(symbol);
        }
    }

    /** Give `self` type its own copy of every function that it has or inherits. */
    private void compileSignatures(ImplementationSymbol self, ImplementationSymbol part) {
        for (ImplementationSymbol.Method method : part.getMethods().values()) {
            Function function = method.function();
            String name = function.getName().getImage();
            Symbol symbol = function.getTypeParameters().isEmpty()
                ? signatureOf(function, name).asMember(CallableTypeSymbol.Role.METHOD, self, part)
                : new GenericSymbol(name, function, function.getTypeParameters(), unit, currentScope).asMember(self, part);
            self.getCompiled().put(new Slot(part, name), symbol);
        }
        if (part.getInit() != null) {
            CallableTypeSymbol init = signatureOf(part.getInit(), "init").asMember(CallableTypeSymbol.Role.INIT, self, part);
            if (!init.getReturnType().is(Kind.VOID)) error(part.getInit().getName(), "`init` cannot return a value");
            self.getCompiled().put(new Slot(part, "init()"), init);
        }
        if (part.getEntry() != null) {
            self.getCompiled().put(new Slot(part, "entry()"),
                signatureOf(part.getEntry(), "entry").asMember(CallableTypeSymbol.Role.ENTRY, self, part));
        }
    }

    /**
     * Find the fields that `init` sets, and their types. A type can depend on
     * other statements in `init`, so check it once without reporting anything.
     */
    private void discoverFields(ImplementationSymbol symbol) {
        if (!discovered.add(symbol)) return;
        for (ImplementationSymbol parent : symbol.getParents()) discoverFields(parent);
        if (symbol.getInit() == null) return;

        DiagnosticBag outerBag = diagnostics;
        ImplementationSymbol outerDiscovering = discovering;
        boolean outerRegister = registerFunctions;
        int pending = pendingCopies.size();
        diagnostics = new DiagnosticBag();
        discovering = symbol;
        registerFunctions = false;
        checkMethod(symbol, symbol, symbol.getInit(), initOf(symbol, symbol), new SemanticModel(mainModel));
        diagnostics = outerBag;
        discovering = outerDiscovering;
        registerFunctions = outerRegister;
        if (pendingCopies.size() > pending) forgetCopies(pending);
    }

    /** @HINT: Copies that were only made while looking for fields have to be made again, with their errors. */
    private void forgetCopies(int keep) {
        while (pendingCopies.size() > keep) pendingCopies.removeLast();
        for (CompilationUnit next : units) {
            for (Symbol symbol : next.getGlobalScope().getSymbols().values()) {
                if (symbol instanceof GenericSymbol generic && generic.getDefinition() instanceof Function) generic.getCopies().clear();
                if (!(symbol instanceof ImplementationSymbol implementation)) continue;
                for (Symbol member : implementation.getCompiled().values()) {
                    if (member instanceof GenericSymbol generic) generic.getCopies().clear();
                }
            }
        }
    }

    private CallableTypeSymbol initOf(ImplementationSymbol self, ImplementationSymbol part) {
        return (CallableTypeSymbol) self.getCompiled().get(new Slot(part, "init()"));
    }

    private void checkImplementation(ImplementationSymbol self) {
        boolean outer = registerFunctions;
        registerFunctions = !self.isAbstract();
        for (ImplementationSymbol part : self.getTree()) {
            for (ImplementationSymbol.Method method : part.getMethods().values()) {
                Function function = method.function();
                if (self.getCompiled().get(new Slot(part, function.getName().getImage())) instanceof CallableTypeSymbol symbol) {
                    checkMethod(self, part, function, symbol, new SemanticModel(mainModel));
                }
            }
            if (part.getInit() != null) checkMethod(self, part, part.getInit(), initOf(self, part), new SemanticModel(mainModel));
            if (part.getEntry() != null) {
                checkMethod(self, part, part.getEntry(),
                    (CallableTypeSymbol) self.getCompiled().get(new Slot(part, "entry()")), new SemanticModel(mainModel));
            }
        }
        registerFunctions = outer;
    }

    /** Check a function of an implementation, with `self` in scope. */
    private void checkMethod(
        ImplementationSymbol self, ImplementationSymbol part, Function function, CallableTypeSymbol symbol, SemanticModel own
    ) {
        ImplementationSymbol outerReceiver = receiver, outerView = view;
        SemanticModel outerModel = model;
        receiver = self;
        view = part;
        model = own;
        LexicalScopeChain scope = unit == part.getUnit() && currentScope != part.getUnit().getGlobalScope()
            && copyOrigin != null ? currentScope : part.getUnit().getGlobalScope();

        inUnit(part.getUnit(), new LexicalScopeChain(scope), () -> {
            Token at = function.getName();
            BasicTypeSymbol variable = new BasicTypeSymbol(
                new Token(TokenType.IDENTIFIER, "self", at.getLineNumber(), at.getColumnNumber()), self.getType(), false, true, symbol
            );
            variable.markUsed();
            currentScope.define(variable);
            model.setDeclaration(function, variable);
            if (symbol.getRole() == CallableTypeSymbol.Role.METHOD) {
                changes.addSelf(variable, symbol);
                checkFunction(function, symbol);
            } else {
                if (registerFunctions) model.addFunction(new SemanticModel.FunctionBody(symbol, function, null, unit, model));
                checkBody(symbol, function.getParameters(), function.getBody());
            }
        });
        receiver = outerReceiver;
        view = outerView;
        model = outerModel;
    }

    /** `priv |> name = value;` inside `init`. */
    private void checkFieldDefinition(FieldDefinition field) {
        String name = field.getName().getImage();
        TypePiece wanted = null;
        for (TraitSymbol trait : view.getAllTraits()) {
            if (trait.getMembers().containsKey(name)) wanted = trait.resolveMember(name);
        }
        TypePiece written = field.getType() == null ? null : resolveType(field.getType());
        if (written != null && wanted != null && !written.equals(wanted) && !wanted.isUnknown()) {
            error(field.getName(), "the trait has `" + name + "` as `" + wanted + "`");
        }
        if (wanted == null) wanted = written;
        ImplementationSymbol.Field known = view.getFields().get(name);
        if (wanted == null && known != null) wanted = known.type();

        TypePiece actual = checkExpression(field.getValue(), wanted);
        if (discovering == view && known == null) {
            boolean isKnown = wanted != null || !(actual.is(Kind.NIL) || actual.is(Kind.VOID));
            view.getFields().put(name, new ImplementationSymbol.Field(
                field.getName(), wanted != null ? wanted : isKnown ? actual : TypePiece.UNKNOWN, field.isPublic()
            ));
            return;
        }
        if (known == null) return;
        if (known.isPublic() != field.isPublic()) {
            error(field.getName(), "`" + name + "` is `publ` in one place and `priv` in another");
        }
        if (known.type().isUnknown() && !(actual.isUnknown() && field.getType() != null)) {
            error(field.getName(), "the type of `" + name + "` cannot be told from this value",
                "add it after the name, as in `priv |> " + name + " .int = ...;`");
            return;
        }
        model.setSlot(field, new Slot(view, name));
        requireAssignable(field.getValue(), actual, known.type(), "the field `" + name + "`");
    }

    private boolean isSelf(Expr expression) {
        return expression instanceof Variable variable && variable.getIdentifier().getImage().equals("self")
            && receiver != null && variable.getIdentifier().getType() == TokenType.IDENTIFIER;
    }

    /** `value:name` where the value belongs to a trait or an implementation. */
    private TypePiece checkMemberAccess(FieldAccess access, TypePiece target) {
        Token name = access.getField();
        String field = name.getImage();

        if (target.getDeclaration() instanceof TraitSymbol trait) {
            TypePiece type = trait.resolveMember(field);
            if (type == null) {
                error(name, "`" + target + "` has no field `" + field + "`", trait.getFunctions().containsKey(field)
                    ? "it is a function; call it with `call: value::" + field + "(...)`" : null);
                return TypePiece.UNKNOWN;
            }
            if (mainModel.getImplementations().stream().anyMatch(one -> one.isActor() && one.findMissing(trait) == null)) {
                error(name, "an actor can be a `" + target + "`, and the fields of an actor cannot be read from outside",
                    "add a function to the trait that returns `" + field + "`");
            }
            return type;
        }

        ImplementationSymbol implementation = (ImplementationSymbol) target.getDeclaration();
        discoverFields(implementation);
        boolean isInside = implementation == receiver;
        List<Slot> found = isInside
            ? implementation.findInside(view, field, ImplementationSymbol::hasField, ImplementationSymbol::hasPublicField)
            : implementation.findPublic(field, ImplementationSymbol::hasPublicField);

        if (found.isEmpty()) {
            if (discovering != null) return TypePiece.UNKNOWN;
            /* @HINT: While an abstract `impl` is checked by itself, only its traits know the rest */
            if (isInside && implementation.isAbstract()) {
                for (TraitSymbol trait : implementation.getAllTraits()) {
                    if (trait.getMembers().containsKey(field)) return trait.resolveMember(field);
                }
            }
            boolean exists = implementation.getTree().stream().anyMatch(part -> ImplementationSymbol.hasField(part, field));
            boolean isFunction = implementation.getTree().stream().anyMatch(part -> ImplementationSymbol.hasMethod(part, field));
            error(name, exists ? "the field `" + field + "` of `" + target + "` cannot be used here" : "`" + target + "` has no field `" + field + "`",
                exists ? "it is private, or its `inherits { ... };` does not list it"
                    : isFunction ? "it is a function; call it with `call: value::" + field + "(...)`" : "fields are set in `init`, as in `priv |> " + field + " = ...;`");
            return TypePiece.UNKNOWN;
        }
        if (reportAmbiguous(name, found)) return TypePiece.UNKNOWN;
        if (implementation.isActor() && !isSelf(access.getTarget())) {
            error(name, "the fields of an actor cannot be read or changed from outside",
                "add a function to `" + implementation.getName() + "` for it");
        }
        model.setSlot(access, found.get(0));
        return found.get(0).owner().getFields().get(field).type();
    }

    private boolean reportAmbiguous(Token name, List<Slot> found) {
        if (found.size() < 2) return false;
        error(name, "`" + name.getImage() + "` is in both `" + found.get(0).owner().getName() + "` and `"
            + found.get(1).owner().getName() + "`", "rename it in one of them");
        return true;
    }

    /** `call: value::name(...)` where the value belongs to a trait or an implementation. */
    private TypePiece checkMemberCall(Call call, TypePiece target) {
        Token name = call.getIdentifier();
        String function = name.getImage();

        if (target.getDeclaration() instanceof TraitSymbol trait) {
            CallableTypeSymbol symbol = trait.getFunctions().get(function);
            if (symbol != null) return checkArguments(call, symbol);
            error(name, "`" + target + "` has no function `" + function + "`");
            return checkArgumentsOnly(call);
        }

        ImplementationSymbol implementation = (ImplementationSymbol) target.getDeclaration();
        boolean isInside = implementation == receiver;
        List<Slot> found = isInside
            ? implementation.findInside(view, function, ImplementationSymbol::hasMethod, ImplementationSymbol::hasPublicMethod)
            : implementation.findPublic(function, ImplementationSymbol::hasPublicMethod);

        if (found.isEmpty()) {
            if (isInside && implementation.isAbstract()) {
                for (TraitSymbol trait : implementation.getAllTraits()) {
                    if (trait.getFunctions().containsKey(function)) return checkArguments(call, trait.getFunctions().get(function));
                }
            }
            boolean exists = implementation.getTree().stream().anyMatch(part -> ImplementationSymbol.hasMethod(part, function));
            error(name, exists ? "the function `" + function + "` of `" + target + "` cannot be used here"
                : "`" + target + "` has no function `" + function + "`",
                exists ? "it is private, or its `inherits { ... };` does not list it" : null);
            return checkArgumentsOnly(call);
        }
        if (reportAmbiguous(name, found)) return checkArgumentsOnly(call);
        if (implementation.isActor() && !isSelf(call.getCallee()) && !ImplementationSymbol.hasPublicMethod(found.get(0).owner(), function)) {
            error(name, "`" + function + "` is private, so it can only be called on `self`");
        }

        Symbol symbol = implementation.getCompiled().get(found.get(0));
        if (symbol instanceof GenericSymbol generic) return checkGenericCall(call, generic);
        return checkArguments(call, (CallableTypeSymbol) symbol);
    }

    /** `call: Name::new(...)` and `call: Name::spawn(...)`. */
    private TypePiece checkCreation(Call call, ImplementationSymbol implementation) {
        Token name = call.getIdentifier();
        boolean isSpawn = name.getImage().equals("spawn");

        if (!isSpawn && name.getType() != TokenType.NEW) {
            error(name, "`" + implementation.getName() + "` is a type; only `new`" + (implementation.isActor() ? " and `spawn`" : "")
                + " can be called on it", "call `" + name.getImage() + "` on a value");
            return checkArgumentsOnly(call);
        }
        if (implementation.isAbstract()) {
            error(name, "`" + implementation.getName() + "` is abstract, so `" + name.getImage() + "` cannot make a value of it",
                "inherit from it with `impl Name on " + implementation.getName() + " { ... };`");
            return checkArgumentsOnly(call);
        }
        if (isSpawn && !implementation.isActor()) {
            error(name, "`" + implementation.getName() + "` is not an actor", "add the trait `Actor` from \"actors.module\" after `on`");
            return checkArgumentsOnly(call);
        }

        CallableTypeSymbol init = implementation.getInit() == null ? null : initOf(implementation, implementation);
        String key = isSpawn ? "spawn()" : "new()";
        CallableTypeSymbol symbol = (CallableTypeSymbol) implementation.getCompiled().computeIfAbsent(new Slot(implementation, key), slot ->
            new CallableTypeSymbol(implementation.getName() + "::" + name.getImage(), init == null ? List.of() : init.getParameterTypes(),
                implementation.getType(), init != null && init.canEject(), null, implementation.getFileName(), null)
                .asMember(isSpawn ? CallableTypeSymbol.Role.SPAWN : CallableTypeSymbol.Role.CREATE, implementation, implementation));
        return checkArguments(call, symbol);
    }

    private boolean isSuper(Expr callee) {
        Expr first = callee instanceof FieldAccess access ? access.getTarget() : callee;
        return first instanceof Variable variable && variable.getIdentifier().getType() == TokenType.SUPER;
    }

    /** `call: super::init(...)`, or `call: super:Parent::init(...)` when more than one parent has one. */
    private TypePiece checkSuperCall(Call call) {
        Token name = call.getIdentifier();
        String what = name.getImage();
        CallableTypeSymbol.Role role = what.equals("init") ? CallableTypeSymbol.Role.INIT : CallableTypeSymbol.Role.ENTRY;

        if (view == null || currentFunction == null || currentFunction.getRole() != role) {
            error(name, "`super::" + what + "` can only be called inside `" + what + "`");
            return checkArgumentsOnly(call);
        }

        List<ImplementationSymbol> candidates = new ArrayList<>(view.getParents());
        if (call.getCallee() instanceof FieldAccess access) {
            String wanted = access.getField().getImage();
            candidates.removeIf(parent -> !parent.getName().equals(wanted));
            if (candidates.isEmpty()) {
                error(access.getField(), "`" + wanted + "` is not a parent of `" + view.getName() + "`");
                return checkArgumentsOnly(call);
            }
        }
        candidates.removeIf(parent -> (role == CallableTypeSymbol.Role.INIT ? parent.getInit() : parent.getEntry()) == null);
        if (candidates.isEmpty()) {
            error(name, "no parent of `" + view.getName() + "` has an `" + what + "`");
            return checkArgumentsOnly(call);
        }
        if (candidates.size() > 1) {
            error(name, "more than one parent of `" + view.getName() + "` has an `" + what + "`",
                "say which one, as in `call: super:" + candidates.get(0).getName() + "::" + what + "(...)`");
            return checkArgumentsOnly(call);
        }
        return checkArguments(call, (CallableTypeSymbol) receiver.getCompiled().get(new Slot(candidates.get(0), what + "()")));
    }
}
