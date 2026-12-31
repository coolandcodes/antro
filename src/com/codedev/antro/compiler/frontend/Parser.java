package com.codedev.antro.compiler.frontend;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.Supplier;

import com.codedev.antro.compiler.frontend.ast.ExpressionSubTreePrinter;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;
import com.codedev.antro.compiler.frontend.ast.rules.*;
import com.codedev.antro.compiler.frontend.ast.rules.Module;
import com.codedev.antro.compiler.frontend.ast.support.ParseTree;

import com.codedev.antro.compiler.frontend.lexer.LexemeQueue;
import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;
import static com.codedev.antro.compiler.frontend.lexer.TokenType.*;

import com.codedev.antro.compiler.frontend.ast.contracts.concerns.LexisException;
import com.codedev.antro.compiler.frontend.ast.contracts.concerns.ParseException;
import com.codedev.antro.compiler.frontend.ast.contracts.concerns.UnexpectedEndOfInputException;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The core logic to turn a stream of tokens into an abstract syntax tree.
 *
 * @INFO: This is a predictive recursive descent parser. It has one method per 
 * production in PARSER_ALGOS_AND_GRAMMAR.md, looks at most two tokens ahead to 
 * choose between alternatives, and backtracks (see `attempt`) where two tokens 
 * are not enough.
 */
public class Parser {

    private static final TokenType[] ASSIGNMENT_OPERATORS = {
        ASSIGN, PLUS_ASSIGN, MINUS_ASSIGN, STAR_ASSIGN, SLASH_ASSIGN, MOD_ASSIGN
    };

    private static final TokenType[] TYPE_NAMES = {
        TYPE_INT, TYPE_FLT, TYPE_STR, TYPE_ARR, TYPE_BOOL, TYPE_NIL, TYPE_BYTE, TYPE_CHAR,
        TYPE_DBL, TYPE_CUSTOM, TYPE_ANY, TYPE_ANYPOINTER, TYPE_ANYNUMBER, TYPE_ANYSTRUCT,
        TYPE_UINT, TYPE_ANYARRAY, TYPE_LONG, TYPE_ULONG, TYPE_ERR, TYPE_FILE, TYPE_FN
    };

    /* @HINT: Past this depth a source file is more likely to be hostile than useful */
    private static final int MAX_NESTING = 200;

    private final LexemeQueue tokenQueue;

    // @INFO: Every syntax error found so far; reported together at the end
    private final List<Exception> _exceptions = new ArrayList<>();

    // @INFO: Tokens consumed since the oldest active `attempt`, so they can be pushed back
    private final Deque<Token> consumedTokens = new ArrayDeque<>();
    private int activeAttempts = 0;

    private Token previousToken = null;
    private int nesting = 0;

    // @INFO: Whether `a:b` may be read as a field access right now
    private boolean fieldAccessAllowed = true;

    private ReturnOwner returnOwner = ReturnOwner.FUNCTION;
    private boolean insideDefer = false;
    private boolean insideInit = false;

    public Parser(LexemeQueue tokenQueue) {
        this.tokenQueue = tokenQueue;
    }

    /* =========================
       PROGRAM
       ========================= */

    public ParseTree parse() throws ParseException {
        return new ParseTree(parseProgram());
    }

    /**
     * programblock := [ modulestatement ], { reqrstatement }, { topleveldefn },
     *                 [ mainblock ], { topleveldefn }, [ exportstatement ], EOF ;
     */
    public Program parseProgram() throws ParseException {
        Token start = peek();

        List<Require> _requires = new ArrayList<>();
        List<Stmt> _definitions = new ArrayList<>();

        Module _module = null;
        Export _export = null;
        MainBlock _main = null;

        while (!isAtEnd()) {
            try {
                Token next = peek();

                if (_export != null) {
                    error(next, "Expected nothing after the `export` statement");
                }

                switch (next.getType()) {
                    case MODULE -> {
                        if (_module != null) {
                            error(next, "Unexpected top-level construct - duplicate `package` statement");
                        }
                        if (!_requires.isEmpty() || !_definitions.isEmpty() || _main != null) {
                            error(next, "Expected `package` to be the first statement");
                        }
                        _module = parseModule();
                    }
                    case REQUIRE -> {
                        if (!_definitions.isEmpty() || _main != null) {
                            error(next, "Expected `require` statements to come before every definition");
                        }
                        _requires.add(parseRequire());
                    }
                    case BEGIN -> {
                        if (_main != null) {
                            error(next, "Unexpected top-level construct - duplicate `begin` block");
                        }
                        _main = parseEntryRoot();
                    }
                    case EXPORT -> _export = parseExport();
                    default -> _definitions.add(parseTopLevelDefinition());
                }
            } catch (ParseException err) {
                _exceptions.add(err);
                nesting = 0;
                synchronizeProgram();
            }
        }

        if (!_exceptions.isEmpty()) {
            ParseException parseError = new ParseException("Syntax error encountered");
            parseError.setExceptions(_exceptions);
            throw parseError;
        }

        return new Program(start, _module, _requires, _definitions, _main, _export);
    }

    /**
     * topleveldefn := globaldefnstatement | implementation | constant 
     *               | ( structure | enumeration | traitform ), [ terminator ] ;
     */
    private Stmt parseTopLevelDefinition() {
        Token next = peek();

        return switch (next.getType()) {
            case DEF -> parseGlobalDefinition();
            case STRUCT -> parseStruct();
            case ENUM -> parseEnumeration();
            case TRAIT -> parseTrait();
            case IMPLEMENTATION -> parseImplementation();
            case CONST -> parseVarDeclaration();
            case STATIC -> {
                if (peekSecond().getType() == VAR) {
                    error(peekSecond(), "`var` cannot be used in the global scope; use `def` or `const`");
                }
                yield parseVarDeclaration();
            }
            case VAR -> throw fail(next, "`var` cannot be used in the global scope; use `def` or `const`");
            default -> throw fail(next, "Unexpected top-level construct - '" + next.getImage() + "'");
        };
    }

    private Module parseModule() {
        advance(); // @HINT: consume the `MODULE` token and discard it
        expect(COLON, "Expected ':' after `package`");
        Token path = expect(STRING, "Expected [module name] after ':'");
        expect(SEMICOLON, "Expected ';' after [module name]");
        return new Module(path);
    }

    private Require parseRequire() {
        advance(); // @HINT: consume the `REQUIRE` token and discard it
        expect(COLON, "Expected ':' after `require`");
        Token path = expect(STRING, "Expected string representing module path");

        Token alias = null;
        if (consumeIf(ALIASER)) {
            alias = expect(IDENTIFIER, "Expected <identifier> after `as`");
        }

        expect(SEMICOLON, "Expected ';' after [module path]");
        return new Require(path, alias);
    }

    /**
     * exportstatement := export, openbrace, exportitem, { comma, exportitem }, closebrace, terminator ;
     */
    private Export parseExport() {
        Token token = advance(); // @HINT: consume the `EXPORT` token and keep it
        expect(LBRACE, "Expected '{' after `export`");

        List<Token> items = new ArrayList<>();
        do {
            if (!matchAny(STAR, TYPE_CUSTOM, IDENTIFIER)) {
                setExpectationForLookAhead("Expected '*', [type name] or [identifier] in `export` list");
            }
            items.add(advance());
        } while (consumeIf(COMMA));

        expect(RBRACE, "Expected '}' after `export` list");
        expect(SEMICOLON, "Expected ';' after `export` list");
        return new Export(token, items);
    }

    /**
     * mainblock := begin, cursor, parameters, returnsignature, { blockstatement }, end, [ terminator ] ;
     */
    private MainBlock parseEntryRoot() {
        Token token = advance(); // @HINT: consume the `BEGIN` token and keep it
        expect(COLON, "Expected ':' after `begin`");
        List<Parameter> params = parseParameters();
        ReturnSignature signature = parseReturnSignature();

        List<Stmt> body = parseStatementsUntil(END);
        expect(END, "Expected `end` after [`begin` block body]");
        consumeIf(SEMICOLON);

        return new MainBlock(token, params, signature, new Block(token, body));
    }

    /* =========================
       DEFINITIONS
       ========================= */

    /**
     * globaldefnstatement := def, cursor, [ effectmarker ], identifier, ( fdefnbody | expression ), terminator ;
     */
    private Stmt parseGlobalDefinition() {
        Token keyword = advance(); // @HINT: consume the `DEF` token and keep it
        expect(COLON, "Expected ':' after `def`");
        boolean marked = parseEffectMarker();
        Token name = expect(IDENTIFIER, "Expected [function name] or [constant name] after ':'");

        if (matchAny(LPAREN, LESS)) {
            Function function = parseFunctionRest(name, true, marked);
            expect(SEMICOLON, "Expected ';' after [function body]");
            return function;
        }

        if (marked) {
            setExpectationForLookAhead("Expected '(' because only functions can be marked with `<%IO>`");
        }

        TypeRef type = isTypeStart() ? parseType() : null;
        Expr value = parseTernary();
        expect(SEMICOLON, "Expected ';' after [constant value]");
        return new VariableDeclaration(
            keyword, false, List.of(new Declarator(name, type, null, keyword, value))
        );
    }

    /**
     * effectmarker := lt, modulo, "IO", gt ;
     */
    private boolean parseEffectMarker() {
        if (!consumeIf(LESS)) return false;

        expect(MODULO, "Expected '%' after '<'");
        Token effect = expect(IDENTIFIER, "Expected [effect name] after '%'");
        if (!effect.getImage().equals("IO")) {
            error(effect, "Unknown effect; the only effect is `IO`");
        }
        expect(GREATER, "Expected '>' after `IO`");
        return true;
    }

    private Function parseFunctionRest(Token name, boolean isGlobal, boolean marked) {
        List<TypeParameter> typeParameters = parseTypeParameters();
        List<Parameter> params = parseParameters();
        ReturnSignature signature = parseReturnSignature();
        Block body = parseBlock("`function`", ReturnOwner.FUNCTION);
        return new Function(name, typeParameters, params, signature, body, isGlobal, marked);
    }

    /**
     * parameters := openbracket, [ void | identifier, [ typename ], { comma, identifier, [ typename ] } ], closebracket ;
     */
    private List<Parameter> parseParameters() {
        expect(LPAREN, "Expected '('");
        List<Parameter> params = new ArrayList<>();

        if (!consumeIf(VOID) && !check(RPAREN)) {
            do {
                Token name = expect(IDENTIFIER, "Expected [parameter name], with its type after it");
                params.add(new Parameter(name, isTypeStart() ? parseType() : null));
            } while (consumeIf(COMMA));
        }

        expect(RPAREN, "Expected ')' or ',' after [parameter list]");
        return params;
    }

    /**
     * returnsignature := [ typename | void ], [ signlink, ".Err" ] ;
     */
    private ReturnSignature parseReturnSignature() {
        boolean isVoid = consumeIf(VOID);
        TypeRef type = !isVoid && isTypeStart() ? parseType() : null;
        boolean ejects = false;

        if (consumeIf(DOUBLE_ARROW)) {
            expect(TYPE_ERR, "Expected `.Err` after '->>'");
            ejects = true;
        }
        return new ReturnSignature(type, isVoid, ejects);
    }

    /**
     * typename     := [ "&" ], ( functiontype | openbracket, typename, closebracket, dimensions
     *                 | ( type | usertype | identifier ), [ lt, typename, { comma, typename }, gt ], dimensions ) ;
     * dimensions   := { opencue, [ assignmentoperator, int ], closecue } ;
     */
    private TypeRef parseType() {
        boolean reference = consumeIf(BIT_AND);

        if (matchAny(TYPE_FN, LESS)) return parseFunctionType(reference);
        if (check(LPAREN)) {
            Token paren = advance();
            enterNesting();
            TypeRef inner = parseType();
            nesting--;
            expect(RPAREN, "Expected ')' after [type]");
            List<Long> dimensions = parseDimensions();
            return dimensions.isEmpty() && !reference ? inner : new TypeRef(paren, List.of(), dimensions, reference, null, inner);
        }

        if (!isTypeStart()) {
            setExpectationForLookAhead("Expected [type]");
        }
        Token name = advance();

        List<TypeRef> arguments = new ArrayList<>();
        if (consumeIf(LESS)) {
            do {
                arguments.add(parseType());
            } while (consumeIf(COMMA));
            closeTypeArguments();
        }

        return new TypeRef(name, arguments, parseDimensions(), reference);
    }

    private List<Long> parseDimensions() {
        List<Long> dimensions = new ArrayList<>();
        while (consumeIf(LBRACKET)) {
            long maximum = -1;
            if (consumeIf(ASSIGN)) {
                maximum = toWholeNumber(expect(INT_LITERAL, "Expected [maximum size] after '='"));
            }
            expect(RBRACKET, "Expected ']' after '['");
            dimensions.add(maximum);
        }
        return dimensions;
    }

    /**
     * functiontype := [ effectmarker ], ".fn", openbracket, ( void | typename, { comma, typename } ), closebracket, 
     *                 ( typename | void ), [ signlink, ".Err" ] ;
     */
    private TypeRef parseFunctionType(boolean reference) {
        boolean marked = parseEffectMarker();
        Token name = expect(TYPE_FN, "Expected `.fn` after `<%IO>`");
        expect(LPAREN, "Expected '(' after `.fn`");
        enterNesting();
        List<TypeRef> parameters = new ArrayList<>();
        if (!consumeIf(VOID) && !check(RPAREN)) {
            do {
                parameters.add(parseType());
            } while (consumeIf(COMMA));
        }
        expect(RPAREN, "Expected ')' or ',' after [type]");

        TypeRef result = consumeIf(VOID) ? null : parseType();
        nesting--;
        boolean ejects = consumeIf(DOUBLE_ARROW);
        if (ejects) expect(TYPE_ERR, "Expected `.Err` after '->>'");
        return new TypeRef(name, List.of(), List.of(), reference, new TypeRef.Signature(parameters, result, ejects, marked), null);
    }

    /**
     * @HINT: In `.arr<.arr<.int>>` the tokenizer reads the end as one `>>`. 
     * Give the second half back so that the outer type can close too.
     */
    private void closeTypeArguments() {
        if (check(SHIFT_RIGHT)) {
            Token both = advance();
            if (activeAttempts > 0) {
                consumedTokens.removeLast();
                consumedTokens.addLast(new Token(GREATER, ">", both.getLineNumber(), both.getColumnNumber()));
            }
            backtrackOnToken(new Token(GREATER, ">", both.getLineNumber(), both.getColumnNumber() + 1));
            return;
        }
        expect(GREATER, "Expected '>' after [type arguments]");
    }

    private boolean isTypeStart() {
        if (check(LESS)) return peekSecond().getType() == MODULO; // @HINT: `<%IO> .fn(...)`
        if (check(LPAREN)) {
            TokenType next = peekSecond().getType();
            return next == TYPE_FN || next == LESS || next == BIT_AND;
        }
        return matchAny(TYPE_NAMES) || check(BIT_AND) || check(IDENTIFIER);
    }

    private List<TypeParameter> parseTypeParameters() {
        List<TypeParameter> parameters = new ArrayList<>();
        if (consumeIf(LESS)) {
            do {
                Token name = expect(IDENTIFIER, "Expected [type parameter]");
                parameters.add(new TypeParameter(name, consumeIf(ASSIGN) ? parseType() : null));
            } while (consumeIf(COMMA));
            expect(GREATER, "Expected '>' after [type parameters]");
        }
        return parameters;
    }

    private Struct parseStruct() {
        advance(); // @HINT: consume the `STRUCT` token and discard it
        Token name = expect(IDENTIFIER, "Expected [struct name] after `struct`");
        List<TypeParameter> typeParameters = parseTypeParameters();
        expect(LBRACE, "Expected '{' after [struct name]");

        List<FieldDeclaration> fields = new ArrayList<>();
        do {
            if (check(RBRACE)) break; // @HINT: a trailing comma is allowed
            fields.add(parseField());
        } while (consumeIf(COMMA));

        expect(RBRACE, "Expected '}' or ',' after [struct field]");
        consumeIf(SEMICOLON);
        return new Struct(name, typeParameters, fields);
    }

    private FieldDeclaration parseField() {
        Token name = expect(IDENTIFIER, "Expected [field name]");
        return new FieldDeclaration(name, parseType());
    }

    private Enumeration parseEnumeration() {
        advance(); // @HINT: consume the `ENUM` token and discard it
        Token name = expect(IDENTIFIER, "Expected [enum name] after `enum`");
        List<TypeParameter> typeParameters = parseTypeParameters();
        expect(LBRACE, "Expected '{' after [enum name]");

        List<EnumItem> items = new ArrayList<>();
        do {
            if (check(RBRACE)) break; // @HINT: a trailing comma is allowed
            items.add(parseEnumItem());
        } while (consumeIf(COMMA));

        expect(RBRACE, "Expected '}' or ',' after [enum item]");
        consumeIf(SEMICOLON);
        return new Enumeration(name, typeParameters, items);
    }

    /**
     * enumitem := [ visibility ], identifier, [ enumitemtuple | enumitemstruct ], [ assignmentoperator, expression ] ;
     */
    private EnumItem parseEnumItem() {
        boolean isPublic = !(isVisibility(peek()) && peek().getImage().equals("priv"));
        if (isVisibility(peek()) && peekSecond().getType() == IDENTIFIER) advance();

        Token name = expect(IDENTIFIER, "Expected [enum item name]");
        List<TypeRef> types = new ArrayList<>();
        List<FieldDeclaration> fields = new ArrayList<>();

        if (consumeIf(LPAREN)) {
            if (consumeIf(LBRACE)) {
                do {
                    if (check(RBRACE)) break;
                    fields.add(parseField());
                } while (consumeIf(COMMA));
                expect(RBRACE, "Expected '}' or ',' after [enum item field]");
            } else {
                do {
                    types.add(parseType());
                } while (consumeIf(COMMA));
            }
            expect(RPAREN, "Expected ')' after [enum item payload]");
        }

        Expr value = consumeIf(ASSIGN) ? parseTernary() : null;
        return new EnumItem(name, isPublic, List.copyOf(types), List.copyOf(fields), value);
    }

    private Trait parseTrait() {
        advance(); // @HINT: consume the `TRAIT` token and discard it
        Token name = expect(IDENTIFIER, "Expected [trait name] after `trait`");
        expect(LBRACE, "Expected '{' after [trait name]");

        Token inheritedName = null;
        List<Token> inheritedFields = new ArrayList<>();
        if (consumeIf(INHERITS)) {
            inheritedName = expect(IDENTIFIER, "Expected [struct name] after `inherits`");
            expect(LBRACE, "Expected '{' after [struct name]");
            do {
                if (!matchAny(STAR, IDENTIFIER)) {
                    setExpectationForLookAhead("Expected '*' or [field name]");
                }
                inheritedFields.add(advance());
            } while (consumeIf(COMMA));
            expect(RBRACE, "Expected '}' after [inherited fields]");
            expect(SEMICOLON, "Expected ';' after `inherits` block");
        }

        List<FieldDeclaration> fields = new ArrayList<>();
        List<Function> functions = new ArrayList<>();
        do {
            if (check(RBRACE)) break;
            Token member = expect(IDENTIFIER, "Expected [field name] or [function name]");
            if (check(LPAREN)) {
                List<Parameter> params = parseParameters();
                functions.add(new Function(member, List.of(), params, parseReturnSignature(), null, false, false));
            } else {
                fields.add(new FieldDeclaration(member, parseType()));
            }
        } while (consumeIf(COMMA));

        expect(RBRACE, "Expected '}' or ',' after [trait member]");
        consumeIf(SEMICOLON);
        return new Trait(name, inheritedName, inheritedFields, fields, functions);
    }

    /**
     * implementation := impl, [ abstract ], identifier, [ binder, identifier, { comma, identifier } ], 
     *                   openbrace, [ implinherits ], { implinit | implentry | implfunction }, closebrace, terminator ;
     * implinherits   := inherits, openbrace, ( multiply | identifier, { comma, identifier } ), closebrace, terminator ;
     */
    private Implementation parseImplementation() {
        advance(); // @HINT: consume the `IMPLEMENTATION` token and discard it
        boolean isAbstract = consumeIf(QUALIFIER);
        Token name = expect(IDENTIFIER, "Expected [implementation name] after `impl`");
        List<Token> parentNames = new ArrayList<>();
        if (consumeIf(MODIFIER)) {
            do {
                parentNames.add(expect(IDENTIFIER, "Expected [trait name] or [abstract implementation name] after `on`"));
            } while (consumeIf(COMMA));
        }
        expect(LBRACE, "Expected '{' after [implementation name]");

        List<Token> inheritedNames = new ArrayList<>();
        if (consumeIf(INHERITS)) {
            if (check(IDENTIFIER)) {
                error(peek(), "Expected '{' after `inherits`; the names of the parents already stand after `on`");
            }
            expect(LBRACE, "Expected '{' after `inherits`");
            if (check(STAR)) {
                inheritedNames.add(advance());
            } else {
                do {
                    inheritedNames.add(expect(IDENTIFIER, "Expected '*' or [inherited name]"));
                } while (consumeIf(COMMA));
            }
            expect(RBRACE, "Expected '}' or ',' after [inherited name]");
            expect(SEMICOLON, "Expected ';' after `inherits` block");
        }

        List<ImplementationItem> items = new ArrayList<>();
        while (!check(RBRACE)) {
            Token next = peek();

            if (next.getImage().equals("init") && next.getType() == IDENTIFIER) {
                advance();
                insideInit = true;
                try {
                    items.add(new ImplementationItem(null, parseFunctionRest(next, false, false), null));
                } finally {
                    insideInit = false;
                }
                continue;
            }

            if (next.getImage().equals("entry") && next.getType() == IDENTIFIER) {
                advance();
                expect(LPAREN, "Expected '(' after `entry`");
                expect(SELF, "Expected `self&` after '('");
                expect(RPAREN, "Expected ')' after `self&`");
                Block body = parseBlock("`entry`", ReturnOwner.FUNCTION);
                items.add(new ImplementationItem(null, new Function(
                    next, List.of(), List.of(), new ReturnSignature(null, true, false), body, false, false
                ), null));
                continue;
            }

            Token visibility = isVisibility(next) ? advance() : null;
            expect(CONS, "Expected `init`, `entry` or '|>' inside `impl`");
            expect(SELF, "Expected `self&` after '|>'");
            expect(COLON, "Expected ':' after `self&`");
            Token function = expect(IDENTIFIER, "Expected [function name] after ':'");
            items.add(new ImplementationItem(visibility, parseFunctionRest(function, false, false), null));
            consumeIf(SEMICOLON);
        }

        expect(RBRACE, "Expected '}' after [`impl` body]");
        expect(SEMICOLON, "Expected ';' after [`impl` body]");
        return new Implementation(name, isAbstract, parentNames, inheritedNames, items);
    }

    /** @HINT: `var name (` or `var name <T` starts a function, but `var name (.fn` and `var name <%IO>` start a type. */
    private boolean isLocalFunctionAhead() {
        if (peekSecond().getType() != IDENTIFIER) return false;
        TokenType third = lookAhead(3).getType(), fourth = third == LPAREN || third == LESS ? lookAhead(4).getType() : null;
        return third == LPAREN ? fourth != TYPE_FN && fourth != LESS && fourth != BIT_AND : third == LESS && fourth != MODULO;
    }

    private boolean isVisibility(Token token) {
        return token.getType() == IDENTIFIER
            && (token.getImage().equals("publ") || token.getImage().equals("priv"));
    }

    /* =========================
       STATEMENTS
       ========================= */

    private Stmt parseStatement() {
        return switch (peek().getType()) {
            case IF -> parseIf();
            case WHILE -> parseWhile();
            case DO -> parseDowhile();
            case FOR -> parseFor();
            case SWITCH -> parseSwitch();
            case VAR, CONST, STATIC -> {
                /* @HINT: `var name (` or `var name <` starts a local function; everything else is a variable */
                if (check(VAR) && (peekSecond().getType() == LESS || isLocalFunctionAhead())) {
                    advance();
                    boolean marked = parseEffectMarker();
                    Token name = expect(IDENTIFIER, "Expected [function name] after `<%IO>`");
                    Function function = parseFunctionRest(name, false, marked);
                    consumeIf(SEMICOLON);
                    yield function;
                }
                if (matchAny(VAR, CONST) && (peekSecond().getType() == LBRACE || peekSecond().getType() == LBRACKET)) {
                    yield parseDestructuring();
                }
                yield parseVarDeclaration();
            }
            case STRUCT -> parseStruct();
            case ENUM -> parseEnumeration();
            case TRAIT -> parseTrait();
            case RETURN -> parseReturn();
            case BREAK -> {
                Token token = advance();
                expect(SEMICOLON, "Expected ';' after `break`");
                yield new Break(token);
            }
            case CONTINUE -> {
                Token token = advance();
                expect(SEMICOLON, "Expected ';' after `continue`");
                yield new Continue(token);
            }
            case PANIC_ON -> {
                Token token = advance();
                Variable error = new Variable(expect(IDENTIFIER, "Expected <identifier> after `panic_on`"));
                expect(SEMICOLON, "Expected ';' after [error-identifier]");
                yield new PanicOn(token, error);
            }
            case EJECT_ON -> {
                Token token = advance();
                Variable error = new Variable(expect(IDENTIFIER, "Expected <identifier> after `eject_on`"));
                expect(SEMICOLON, "Expected ';' after [error-identifier]");
                yield new EjectOn(token, error);
            }
            case DEFER -> parseDefer();
            case INVARIANTS -> parseInvariants();
            case ARROW -> {
                advance(); // @HINT: consume the `ARROW` token and discard it
                yield parseInvariants();
            }
            case PAUSE -> parsePause();
            case SYNC, RELEASE -> {
                Token token = advance();
                expect(COLON, "Expected ':' after `" + token.getImage() + "`");
                Expr target = parsePostfix();
                requireAssignable(target, token);
                expect(SEMICOLON, "Expected ';' after [variable]");
                yield new Synchronize(token, target);
            }
            case YIELD -> {
                Token token = advance();
                expect(SEMICOLON, "Expected ';' after `yield_if_needed`");
                yield new Synchronize(token, null);
            }
            case MATCH -> {
                Token token = peek();
                Expr match = parseMatch();
                consumeIf(SEMICOLON);
                yield new ExpressionSet(token, List.of(match));
            }
            case DEF -> throw fail(peek(), "`def` can only be used in the global scope");
            default -> parseExpressionStatement();
        };
    }

    /**
     * expressionstatement := ( assignment | postfix | increment_prefix | decrement_prefix ), terminator ;
     * callstatement       := [ stringliteral, comma ], trialexpression, terminator ;
     */
    private Stmt parseExpressionStatement() {
        Token token = peek();

        /* @HINT: `priv |> age = $age;` is only meaningful inside `init` */
        if (insideInit && isVisibility(token) && peekSecond().getType() == CONS) {
            Token visibility = advance();
            advance(); // @HINT: consume the `CONS` token and discard it
            Token name = expect(IDENTIFIER, "Expected [field name] after '|>'");
            TypeRef type = isTypeStart() ? parseType() : null;
            expect(ASSIGN, "Expected '=' after [field name]");
            Expr value = parseExpression();
            expect(SEMICOLON, "Expected ';' after [field value]");
            return new FieldDefinition(visibility, name, type, value);
        }

        Expr prefix = null;
        if (matchAny(STRING, FORMATTED_STRING) && peekSecond().getType() == COMMA) {
            prefix = parsePrimary();
            advance(); // @HINT: consume the `COMMA` token and discard it
            setExpectationForTokenType(CALL, "Expected `call` after ','");
        }

        Expr expr = prefix == null ? parseExpression() : parseTrial(prefix);

        boolean hasEffect = expr instanceof Assignment || expr instanceof Call || expr instanceof Trial
            || (expr instanceof Unary unary && (unary.getOperator().getType() == INCREMENT
                || unary.getOperator().getType() == DECREMENT));
        if (!hasEffect) {
            error(token, "Expected [statement] where the expression '"
                + new ExpressionSubTreePrinter().print(expr) + "' is found; its value is not used");
        }

        expect(SEMICOLON, "Expected ';' after [statement]");
        return new ExpressionSet(token, List.of(expr));
    }

    /**
     * simpledeclunit := [ static ], ( var | const ), declexpression, { comma, declexpression }, terminator ;
     */
    private VariableDeclaration parseVarDeclaration() {
        boolean isStatic = consumeIf(STATIC);
        if (!matchAny(VAR, CONST)) {
            setExpectationForLookAhead("Expected `var` or `const` after `static`");
        }
        Token keyword = advance();

        List<Declarator> declarators = new ArrayList<>();
        do {
            Token name = expect(IDENTIFIER, "Expected [variable name]");
            TypeRef type = isTypeStart() ? parseType() : null;
            Token variant = null;
            if (type != null && consumeIf(TERK)) {
                variant = expect(IDENTIFIER, "Expected [enum item name] after `of`");
            }

            Token operator = null;
            Expr value = null;
            if (check(ASSIGN)) {
                operator = advance();
                value = parseExpression();
            }
            declarators.add(new Declarator(name, type, variant, operator, value));
        } while (consumeIf(COMMA));

        expect(SEMICOLON, "Expected ';' or ',' after [variable declaration]");
        return new VariableDeclaration(keyword, isStatic, declarators);
    }

    /**
     * destructuring := ( var | const ), pattern, assignmentoperator, assignment, terminator ;
     */
    private Destructuring parseDestructuring() {
        Token keyword = advance(); // @HINT: consume the `VAR` or `CONST` token and keep it
        Pattern pattern = parsePattern();
        expect(ASSIGN, "Expected '=' after [pattern]");
        Expr value = parseExpression();
        expect(SEMICOLON, "Expected ';' after [value]");
        return takeApart(pattern, keyword, value);
    }

    /** What a pattern says, before it is known where its value comes from. */
    private record Pattern(Token bracket, boolean isArray, List<PatternItem> items, Token rest, Token restName) {}

    /** @param field the field to read; for an array, the first token of the element. */
    private record PatternItem(Token field, Token name, Pattern inner) {}

    /**
     * pattern     := openbrace, patternfield, { comma, patternfield }, [ comma, rest ], closebrace 
     *              | opencue, patternitem, { comma, patternitem }, [ comma, rest, [ identifier ] ], closecue ;
     * patternfield := identifier, [ cursor, patternitem ] ;
     * patternitem  := identifier | pattern ;
     */
    private Pattern parsePattern() {
        Token bracket = advance(); // @HINT: consume the `LBRACE` or `LBRACKET` token and keep it
        boolean isArray = bracket.getType() == LBRACKET;
        TokenType end = isArray ? RBRACKET : RBRACE;
        List<PatternItem> items = new ArrayList<>();
        Token rest = null, restName = null;

        enterNesting();
        while (!check(end)) {
            if (check(REST)) {
                rest = advance();
                if (check(IDENTIFIER)) {
                    if (!isArray) error(peek(), "`...` cannot have a name between '{' and '}'; only the rest of an array is a value of its own");
                    restName = advance();
                }
                break;
            }
            if (!isArray) {
                Token field = expect(IDENTIFIER, "Expected [field name] or `...`");
                items.add(consumeIf(COLON) ? parsePatternItem(field) : new PatternItem(field, field, null));
            } else {
                items.add(parsePatternItem(peek()));
            }
            if (!consumeIf(COMMA)) break;
        }
        nesting--;
        expect(end, rest != null ? "Expected '" + (isArray ? "]" : "}") + "' after `...`"
            : "Expected '" + (isArray ? "]" : "}") + "' or ',' in [pattern]");
        if (items.isEmpty() && restName == null) error(bracket, "A pattern has to take at least one value");
        return new Pattern(bracket, isArray, items, rest, restName);
    }

    private PatternItem parsePatternItem(Token field) {
        if (matchAny(LBRACE, LBRACKET)) return new PatternItem(field, null, parsePattern());
        return new PatternItem(field, expect(IDENTIFIER, "Expected [variable name] or [pattern]"), null);
    }

    /**
     * Turn a pattern into declarations that read from the value one by one.
     *
     * @HINT: The names with a `$` cannot clash, because no program can write them.
     */
    private Destructuring takeApart(Pattern pattern, Token keyword, Expr value) {
        Token at = pattern.bracket();
        Token hidden = new Token(IDENTIFIER, "$pattern:" + at.getLineNumber() + ":" + at.getColumnNumber(), at.getLineNumber(), at.getColumnNumber());
        Token constant = new Token(CONST, "const", at.getLineNumber(), at.getColumnNumber());
        VariableDeclaration source = new VariableDeclaration(constant, false, List.of(new Declarator(hidden, null, null, at, value)));

        List<Stmt> parts = new ArrayList<>();
        List<Token> names = new ArrayList<>();
        for (PatternItem item : pattern.items()) {
            Expr part = pattern.isArray() ? new Index(new Variable(hidden), numberAt(names.size(), item.field()), item.field())
                : new FieldAccess(new Variable(hidden), item.field());
            names.add(item.field());
            if (item.inner() != null) {
                parts.add(takeApart(item.inner(), keyword, part));
            } else if (!item.name().getImage().equals("_")) {
                parts.add(new VariableDeclaration(keyword, false, List.of(new Declarator(item.name(), null, null, item.name(), part))));
            }
        }
        if (pattern.restName() != null) {
            Token dots = pattern.rest();
            Call length = new Call(new Token(IDENTIFIER, "length", dots.getLineNumber(), dots.getColumnNumber()),
                new Variable(hidden), List.of(), dots, List.of());
            Call slice = new Call(new Token(IDENTIFIER, "slice", dots.getLineNumber(), dots.getColumnNumber()),
                new Variable(hidden), List.of(), dots, List.of(numberAt(names.size(), dots), length));
            parts.add(new VariableDeclaration(keyword, false,
                List.of(new Declarator(pattern.restName(), null, null, dots, slice))));
        }
        return new Destructuring(at, pattern.isArray(), source, names, pattern.rest(), parts);
    }

    private Literal numberAt(long number, Token at) {
        return new Literal(new Token(INT_LITERAL, String.valueOf(number), at.getLineNumber(), at.getColumnNumber()), number, ".int");
    }

    private If parseIf() {
        Token token = advance(); // @HINT: consume the `IF`/`ELIF` token and keep it
        Expr condition = parseCondition(token.getImage());
        Block thenBranch = parseBlock("`" + token.getImage() + "`", returnOwner);

        List<If> elifs = new ArrayList<>();
        Block elseBranch = null;

        if (token.getType() == IF) {
            while (check(ELIF)) {
                elifs.add(parseIf());
            }
            if (consumeIf(ELSE)) {
                elseBranch = parseBlock("`else`", returnOwner);
            }
        }
        return new If(token, condition, thenBranch, elifs, elseBranch);
    }

    private Expr parseCondition(String owner) {
        expect(LPAREN, "Expected '(' after `" + owner + "`");
        Expr condition = parseExpression();
        expect(RPAREN, "Expected ')' after `" + owner + "` [condition expression]");
        return condition;
    }

    private Stmt parseWhile() {
        Token token = advance(); // @HINT: consume the `WHILE` token and keep it
        Expr condition = parseCondition("while");
        return new While(token, condition, parseBlock("`while`", returnOwner));
    }

    private Stmt parseDowhile() {
        Token token = advance(); // @HINT: consume the `DO` token and keep it
        Block body = parseBlock("`do`", returnOwner);
        expect(WHILE, "Expected `while` after [do block]");
        Expr condition = parseCondition("while");
        consumeIf(SEMICOLON);
        return new Dowhile(token, body, condition);
    }

    /**
     * basicforstatement    := for, openbracket, ( simpledeclunit | [ expression ], terminator ), [ expression ], 
     *                         terminator, [ expression ], closebracket, scopeblock ;
     * abridgedforstatement := for, openbracket, identifier, in, expression, [ "..", expression ], closebracket, scopeblock ;
     */
    private Stmt parseFor() {
        Token token = advance(); // @HINT: consume the `FOR` token and keep it
        expect(LPAREN, "Expected '(' after `for`");

        if (check(IDENTIFIER) && peekSecond().getType() == SINK) {
            Token name = advance();
            advance(); // @HINT: consume the `SINK` token and discard it
            Expr iterable = parseTernary();
            Expr rangeEnd = consumeIf(RANGE) ? parseTernary() : null;
            expect(RPAREN, "Expected ')' after [range] or [array]");
            return new ForIn(token, name, iterable, rangeEnd, parseBlock("`for`", returnOwner));
        }

        // @HINT: initializer part (can be empty)
        Stmt initializer = null;
        if (matchAny(VAR, CONST, STATIC)) {
            initializer = parseVarDeclaration();
        } else if (!consumeIf(SEMICOLON)) {
            initializer = parseExpressionStatement();
        }

        // @HINT: condition part (can be empty too)
        Expr condition = check(SEMICOLON) ? null : parseExpression();
        expect(SEMICOLON, "Expected ';' after `for` [condition expression]");

        // @HINT: increment part (also possibly empty)
        Expr increment = check(RPAREN) ? null : parseExpression();
        expect(RPAREN, "Expected ')' after `for` header");

        return new For(token, initializer, condition, increment, parseBlock("`for`", returnOwner));
    }

    private Stmt parseSwitch() {
        Token token = advance(); // @HINT: consume the `SWITCH` token and keep it
        Expr expr = parseCondition("switch");
        expect(LBRACE, "Expected '{' after ')'");

        List<SwitchCase> cases = new ArrayList<>();
        Block defaultBranch = null;

        while (check(CASE)) {
            List<Expr> labels = new ArrayList<>();
            Token first = peek();

            /* @HINT: Labels with nothing between them share one body */
            while (consumeIf(CASE)) {
                labels.add(parseBeforeColon("Expected ':' after [case expression/value]"));
                expect(COLON, "Expected ':' after [case expression/value]");
            }
            cases.add(new SwitchCase(List.copyOf(labels), parseCaseBody(first)));
        }

        if (check(DEFAULT)) {
            Token first = advance();
            expect(COLON, "Expected ':' after `default`");
            defaultBranch = parseCaseBody(first);
            if (check(CASE)) {
                setExpectationForLookAhead("Expected `default` to be the last branch of `switch`");
            }
        }

        expect(RBRACE, "Expected `case`, `default` or '}' in `switch`");
        return new Switch(token, expr, cases, defaultBranch);
    }

    private Block parseCaseBody(Token owner) {
        List<Stmt> body = parseStatementsUntil(CASE, DEFAULT, RBRACE);
        Stmt last = body.isEmpty() ? null : body.get(body.size() - 1);

        /* @HINT: Falling through into the next case is only possible with an empty body */
        if (!(last instanceof Break || last instanceof Return || last instanceof Continue
                || last instanceof PanicOn || last instanceof EjectOn)) {
            setExpectationForLookAhead("Expected `break` after [`" + owner.getImage() + "` body]");
        }
        return new Block(owner, body);
    }

    private Stmt parseReturn() {
        Token token = advance(); // @HINT: consume the `RETURN` token and keep it
        Expr value = matchAny(SEMICOLON, RBRACE, END) ? null : parseExpression();
        if (check(COMMA)) {
            error(peek(), "A function returns one value only; Antro does not support multiple return values");
        }
        if (!matchAny(RBRACE, END)) {
            expect(SEMICOLON, "Expected ';' after `retn` [value]");
        }
        return new Return(token, value, returnOwner);
    }

    /**
     * deferstatement := defer, ( [ link ], openbrace, { blockstatement | pausestatement }, closebrace, [ terminator ]
     *                 | link, invariants, scopeblock, [ terminator ] ) ;
     */
    private Stmt parseDefer() {
        Token token = advance(); // @HINT: consume the `DEFER` token and keep it
        boolean linked = consumeIf(ARROW);
        boolean outerDefer = insideDefer;
        insideDefer = true;

        try {
            if (linked && check(INVARIANTS)) {
                Token guard = peek();
                return new Defer(token, new Block(guard, List.of(parseInvariants())));
            }
            Block body = parseBlock("`defer`", ReturnOwner.FUNCTION);
            consumeIf(SEMICOLON);
            return new Defer(token, body);
        } finally {
            insideDefer = outerDefer;
        }
    }

    private Stmt parseInvariants() {
        Token token = expect(INVARIANTS, "Expected `guard` after '->'");
        Block body = parseBlock("`guard`", returnOwner);
        consumeIf(SEMICOLON);
        return new Invariants(token, body);
    }

    private Stmt parsePause() {
        Token token = advance(); // @HINT: consume the `PAUSE` token and keep it
        if (!insideDefer) {
            error(token, "`pause` can only be used inside a `defer` block");
        }
        expect(LPAREN, "Expected '(' after `pause`");
        Token name = expect(IDENTIFIER, "Expected [error-identifier] after '('");
        consumeIf(TYPE_ERR);
        expect(RPAREN, "Expected ')' after [error-identifier]");
        Block body = parseBlock("`pause`", ReturnOwner.FUNCTION);
        consumeIf(SEMICOLON);
        return new Pause(token, name, body);
    }

    private Block parseBlock(String ownerName, ReturnOwner owner) {
        Token token = expect(LBRACE, "Expected '{' after " + ownerName);

        ReturnOwner outerOwner = returnOwner;
        boolean outerFieldAccess = fieldAccessAllowed;
        returnOwner = owner;
        fieldAccessAllowed = true;

        try {
            List<Stmt> statements = parseStatementsUntil(RBRACE);
            expect(RBRACE, "Expected '}' after [" + ownerName + " body]");
            return new Block(token, statements);
        } finally {
            returnOwner = outerOwner;
            fieldAccessAllowed = outerFieldAccess;
        }
    }

    private List<Stmt> parseStatementsUntil(TokenType... ends) {
        List<Stmt> statements = new ArrayList<>();
        enterNesting();
        int depth = nesting;

        while (!matchAny(ends) && !isAtEnd()) {
            Token start = peek();
            try {
                statements.add(parseStatement());
            } catch (UnexpectedEndOfInputException err) {
                throw err;
            } catch (ParseException err) {
                /* @HINT: An attempt that fails must be undone, not repaired */
                if (activeAttempts > 0) throw err;

                _exceptions.add(err);
                nesting = depth;
                synchronizeStatement();

                /**
                 * @HINT:
                 *
                 * Progress guarantee: a recovery routine must never leave
                 * the parser permanently positioned at the same token.
                 */
                if (peek().equals(start) && !matchAny(ends) && !isAtEnd()) {
                    advance();
                }
            }
        }

        nesting--;
        return statements;
    }

    /* =========================
       EXPRESSIONS (lowest precedence first)
       ========================= */

    public Expr parseExpression() {
        enterNesting();
        Expr expr = parseAssignment();
        nesting--;
        return expr;
    }

    /**
     * assignment := fieldaccess, loadedassignmentoperator, assignment | ternary ;
     */
    private Expr parseAssignment() {
        Expr expr = parseTernary();

        if (matchAny(ASSIGNMENT_OPERATORS)) {
            Token operator = advance(); // @HINT: consume the `*_ASSIGN` token and keep it
            requireAssignable(expr, operator);
            return new Assignment(expr, operator, parseAssignment());
        }
        return expr;
    }

    private void requireAssignable(Expr target, Token at) {
        if (!(target instanceof Variable || target instanceof FieldAccess || target instanceof Index)) {
            error(at, "Expected [variable], [field] or [array element] where '"
                + new ExpressionSubTreePrinter().print(target) + "' is found");
        }
    }

    /**
     * ternary := logical_or, [ "?", assignment, cursor, ternary ] ;
     */
    private Expr parseTernary() {
        Expr condition = parseLogicalOr();

        if (check(QUESTION)) {
            Token operator = advance();
            Expr thenValue = parseBeforeColon("Expected ':' after '?' [value]");
            expect(COLON, "Expected ':' after '?' [value]");
            return new Ternary(condition, thenValue, parseTernary(), operator);
        }
        return condition;
    }

    /**
     * Parse an expression that a ':' has to follow.
     *
     * @HINT: In `c ?a:b` and `case a:b` the ':' could belong to either side.
     * Try the field access first, and backtrack when no ':' is left after it.
     */
    private Expr parseBeforeColon(String message) {
        Expr value = attempt(() -> {
            Expr longest = parseExpression();
            setExpectationForTokenType(COLON, message);
            return longest;
        });
        if (value != null) return value;

        boolean outer = fieldAccessAllowed;
        fieldAccessAllowed = false;
        try {
            return parseExpression();
        } finally {
            fieldAccessAllowed = outer;
        }
    }

    private Expr parseLogicalOr() {
        Expr expr = parseLogicalAnd();
        while (check(LOGICAL_OR)) {
            Token operator = advance();
            expr = new Binary(expr, operator, parseLogicalAnd());
        }
        return expr;
    }

    private Expr parseLogicalAnd() {
        Expr expr = parseEquality();
        while (check(LOGICAL_AND)) {
            Token operator = advance();
            expr = new Binary(expr, operator, parseEquality());
        }
        return expr;
    }

    private Expr parseEquality() {
        Expr expr = parseRelational();
        while (matchAny(EQUAL, NOT_EQUAL, STRICT_EQUAL, STRICT_NOT_EQUAL)) {
            Token operator = advance();
            expr = new Binary(expr, operator, parseRelational());
        }
        return expr;
    }

    private Expr parseRelational() {
        Expr expr = parseBitwise();
        while (matchAny(LESS, LESS_EQUAL, GREATER, GREATER_EQUAL)) {
            Token operator = advance();
            expr = new Binary(expr, operator, parseBitwise());
        }
        return expr;
    }

    private Expr parseBitwise() {
        Expr expr = parseAdditive();
        while (matchAny(BIT_AND, BIT_OR, SHIFT_LEFT, SHIFT_RIGHT)) {
            Token operator = advance();
            expr = new Binary(expr, operator, parseAdditive());
        }
        return expr;
    }

    private Expr parseAdditive() {
        Expr expr = parseMultiplicative();
        while (matchAny(PLUS, MINUS)) {
            Token operator = advance();
            expr = new Binary(expr, operator, parseMultiplicative());
        }
        return expr;
    }

    private Expr parseMultiplicative() {
        Expr expr = parseUnary();
        while (matchAny(STAR, SLASH, MODULO)) {
            Token operator = advance();
            expr = new Binary(expr, operator, parseUnary());
        }
        return expr;
    }

    /**
     * unary := ( logicalunaryoperator | minus | plus ), unary 
     *        | ( "++" | "--" ), fieldaccess | postfix ;
     */
    private Expr parseUnary() {
        if (matchAny(LOGICAL_NOT, PLUS, MINUS)) {
            Token operator = advance();
            enterNesting();
            Expr right = parseUnary();
            nesting--;
            return new Unary(operator, right, false);
        }

        if (matchAny(INCREMENT, DECREMENT)) {
            Token operator = advance();
            Expr target = parsePostfix();
            requireAssignable(target, operator);
            return new Unary(operator, target, false);
        }

        Expr expr = parsePostfix();

        if (matchAny(INCREMENT, DECREMENT)) {
            Token operator = advance();
            requireAssignable(expr, operator);
            return new Unary(operator, expr, true);
        }
        return expr;
    }

    /**
     * postfix := primary, { cursor, identifier | opencue, assignment, closecue | structliteral } ;
     */
    private Expr parsePostfix() {
        Expr expr = parsePrimary();

        while (true) {
            if (isFieldAccessAhead()) {
                advance(); // @HINT: consume the `COLON` token and discard it
                expr = new FieldAccess(expr, advance());
                continue;
            }

            if (check(LBRACKET)) {
                Token bracket = advance();

                if (check(IDENTIFIER) && peekSecond().getType() == ASSIGN) {
                    expr = parseStructLiteral(expr, bracket);
                    continue;
                }

                Expr position = parseInsideBrackets();
                if (check(COMMA)) {
                    /* @HINT: More than one value can only be the payload of an enum item */
                    List<FieldInit> values = new ArrayList<>();
                    values.add(new FieldInit(null, position));
                    while (consumeIf(COMMA)) {
                        values.add(new FieldInit(null, parseInsideBrackets()));
                    }
                    expect(RBRACKET, "Expected ']' after [values]");
                    expr = new StructLiteral(expr, values, bracket);
                    continue;
                }
                expect(RBRACKET, "Expected ']' after [position]");
                expr = new Index(expr, position, bracket);
                continue;
            }
            return expr;
        }
    }

    /**
     * @HINT: A field access has no space around its ':'. That is what tells
     * `shape:radius` from the ':' in `case shape: radius = 1;` and `c ? a : b`.
     */
    private boolean isFieldAccessAhead() {
        if (!fieldAccessAllowed || !check(COLON) || previousToken == null) return false;

        Token colon = peek();
        Token name = peekSecond();
        int previousEnd = previousToken.getColumnNumber() + previousToken.getImage().length();

        return name.getType() == IDENTIFIER
            && previousToken.getLineNumber() == colon.getLineNumber()
            && previousEnd == colon.getColumnNumber()
            && name.getLineNumber() == colon.getLineNumber()
            && name.getColumnNumber() == colon.getColumnNumber() + 1;
    }

    private Expr parseInsideBrackets() {
        boolean outer = fieldAccessAllowed;
        fieldAccessAllowed = true;
        try {
            return parseExpression();
        } finally {
            fieldAccessAllowed = outer;
        }
    }

    /**
     * structliteral := opencue, identifier, assignmentoperator, assignment, 
     *                  { comma, identifier, assignmentoperator, assignment }, closecue ;
     */
    private Expr parseStructLiteral(Expr typeName, Token bracket) {
        List<FieldInit> fields = new ArrayList<>();
        do {
            if (check(RBRACKET)) break;
            Token name = expect(IDENTIFIER, "Expected [field name]");
            expect(ASSIGN, "Expected '=' after [field name]");
            fields.add(new FieldInit(name, parseInsideBrackets()));
        } while (consumeIf(COMMA));

        expect(RBRACKET, "Expected ']' or ',' after [field value]");
        return new StructLiteral(typeName, fields, bracket);
    }

    private Expr parsePrimary() {
        Token next = peek();

        switch (next.getType()) {
            case INT_LITERAL, FLOAT_LITERAL, DOUBLE_LITERAL, LONG_LITERAL, STRING, BOOLEAN, NULL -> {
                return parseLiteral(advance());
            }
            case FORMATTED_STRING -> {
                return parseFormattedString(advance());
            }
            case CALL -> {
                return parseTrial(null);
            }
            case MATCH -> {
                return parseMatch();
            }
            case DEF -> {
                /* anonymousfunction := def, [ effectmarker ], parameters, returnsignature, block ; */
                Token keyword = advance();
                boolean marked = parseEffectMarker();
                return new AnonymousFunction(parseAnonymousFunction(keyword, marked));
            }
            case IDENTIFIER -> {
                return new Variable(advance());
            }
            case LPAREN -> {
                advance(); // @HINT: consume the `LPAREN` token and discard it
                Expr expr = parseInsideBrackets();
                expect(RPAREN, "Expected ')' after [expression]");
                return expr;
            }
            case AT -> {
                Token token = advance();
                expect(LBRACE, "Expected '{' after '@'");
                List<Expr> elements = new ArrayList<>();
                while (!check(RBRACE)) {
                    elements.add(parseInsideBrackets());
                    if (!consumeIf(COMMA)) break;
                }
                expect(RBRACE, "Expected '}' or ',' after [array element]");
                return new ArrayLiteral(token, elements);
            }
            case LBRACKET -> {
                Token bracket = advance();
                if (consumeIf(RBRACKET)) {
                    return new ArrayLiteral(bracket, List.of());
                }
                if (!check(IDENTIFIER) || peekSecond().getType() != ASSIGN) {
                    error(bracket, "Expected [field name] and '=' after '['; an array is written as `@{...}`");
                }
                return parseStructLiteral(null, bracket);
            }
            default -> {
                setExpectationForLookAhead("Expected [expression]");
                return null;
            }
        }
    }

    /** A function inside an expression starts afresh: it is in no `defer` block, and `a:b` can be read as a field again. */
    private Function parseAnonymousFunction(Token keyword, boolean marked) {
        boolean outerAccess = fieldAccessAllowed, outerDefer = insideDefer, outerInit = insideInit;
        fieldAccessAllowed = true;
        insideDefer = insideInit = false;
        enterNesting();
        try {
            if (!check(LPAREN)) setExpectationForLookAhead("Expected '(' after `def`, because a function inside an expression has no name");
            return parseFunctionRest(keyword, false, marked);
        } finally {
            nesting--;
            fieldAccessAllowed = outerAccess;
            insideDefer = outerDefer;
            insideInit = outerInit;
        }
    }

    private Expr parseLiteral(Token token) {
        String image = token.getImage();

        return switch (token.getType()) {
            case STRING -> new Literal(token, image, ".str");
            case BOOLEAN -> new Literal(token, Boolean.parseBoolean(image), ".bool");
            case NULL -> new Literal(token, null, ".nil");
            case FLOAT_LITERAL, DOUBLE_LITERAL -> new Literal(token, Double.parseDouble(image), ".double");
            default -> {
                long value = toWholeNumber(token);
                boolean fits = value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE;
                yield new Literal(token, value, fits ? ".int" : ".long");
            }
        };
    }

    private long toWholeNumber(Token token) {
        try {
            return Long.decode(token.getImage().startsWith("0x") || token.getImage().startsWith("0X")
                ? token.getImage()
                : token.getImage().replaceFirst("^0+(?=.)", ""));
        } catch (NumberFormatException ex) {
            throw fail(token, "The number " + token.getImage() + " is too large");
        }
    }

    /**
     * Split a formatted string into its text and its embedded expressions.
     */
    private Expr parseFormattedString(Token token) {
        String raw = token.getImage();
        List<Expr> parts = new ArrayList<>();
        StringBuilder text = new StringBuilder();

        for (int index = 0; index < raw.length(); index++) {
            char c = raw.charAt(index);

            if (c == '\\' && index + 1 < raw.length()) {
                text.append(c).append(raw.charAt(++index));
                continue;
            }
            if (c != '{') {
                text.append(c);
                continue;
            }

            int end = findClosingBrace(raw, index + 1);
            if (end < 0) error(token, "Expected '}' to close '{' in formatted string");
            addText(token, text, parts);
            parts.add(parseEmbedded(token, raw.substring(index + 1, end), index + 1));
            index = end;
        }
        addText(token, text, parts);
        return new FormattedString(token, parts);
    }

    private int findClosingBrace(String raw, int from) {
        int depth = 1;
        for (int index = from; index < raw.length(); index++) {
            char c = raw.charAt(index);
            if (c == '{') depth++;
            if (c == '}' && --depth == 0) return index;
        }
        return -1;
    }

    private void addText(Token token, StringBuilder text, List<Expr> parts) {
        if (text.length() == 0) return;
        try {
            parts.add(new Literal(token, Tokenizer.unescape(text.toString()), ".str"));
        } catch (IllegalArgumentException ex) {
            error(token, ex.getMessage());
        }
        text.setLength(0);
    }

    private Expr parseEmbedded(Token token, String source, int offset) {
        LexemeQueue queue = new LexemeQueue(source.length() + 2);
        try {
            /* @INFO: `f` and the quote come before the text, hence the 2 */
            new Tokenizer(source, queue, token.getLineNumber(), token.getColumnNumber() + 2 + offset).FATAL_tokenize();
        } catch (LexisException ex) {
            error(token, "Invalid expression in formatted string: '" + source + "'");
        }

        Parser inner = new Parser(queue);
        Expr expr = inner.parseExpression();
        if (!inner.isAtEnd()) {
            inner.setExpectationForLookAhead("Expected '}' after [expression] in formatted string");
        }
        return expr;
    }

    /* =========================
       COMPOUND EXPRESSIONS
       ========================= */

    /**
     * supercallee    := super, [ cursor, identifier ], joiner, ( "init" | "entry" ) ;
     * callexpression := call, cursor, ( supercallee | place | [ place, joiner ], ( identifier | new ), [ typearguments ] ),
     *                   openbracket, [ assignment, { comma, assignment } ], closebracket ;
     */
    private Call parseCallExpression() {
        expect(CALL, "Expected `call`");
        expect(COLON, "Expected ':' after `call`");
        if (!check(SUPER)) setExpectationForTokenType(IDENTIFIER, "Expected [function name]");

        Token name = advance();
        Expr callee = null;
        boolean isSuper = name.getType() == SUPER, onValue = false;
        if (isSuper && !matchAny(COLON, JOINER)) {
            setExpectationForLookAhead("Expected '::' after `super`");
        }

        if (matchAny(COLON, LBRACKET, JOINER)) {
            callee = new Variable(name);
            while (!check(JOINER) && !(check(LPAREN) && !isSuper && !(callee instanceof Variable))) {
                if (isFieldAccessAhead()) {
                    advance();
                    callee = new FieldAccess(callee, advance());
                } else if (check(LBRACKET)) {
                    Token bracket = advance();
                    Expr position = parseInsideBrackets();
                    expect(RBRACKET, "Expected ']' after [position]");
                    callee = new Index(callee, position, bracket);
                } else {
                    setExpectationForLookAhead(callee instanceof Variable ? "Expected '::' before [function name]" : "Expected '::' or '('");
                }
            }
            onValue = !consumeIf(JOINER);
            if (onValue) {
                name = callee.getAnchor();
            } else {
                if (!matchAny(IDENTIFIER, NEW)) {
                    setExpectationForLookAhead("Expected [function name] or `new` after '::'");
                }
                name = advance();
            }
            if (isSuper && !name.getImage().equals("init") && !name.getImage().equals("entry")) {
                error(name, "Expected `init` or `entry` after `super::`; call other functions of a parent with `self::`");
            }
        }

        List<TypeRef> typeArguments = new ArrayList<>();
        if (!isSuper && consumeIf(LESS)) {
            do {
                typeArguments.add(parseType());
            } while (consumeIf(COMMA));
            closeTypeArguments();
        }

        expect(LPAREN, "Expected '(' after [function name]");
        List<Expr> args = new ArrayList<>();
        if (!check(RPAREN)) {
            do {
                args.add(parseInsideBrackets());
            } while (consumeIf(COMMA));
        }
        Token paren = expect(RPAREN, "Expected ')' or ',' after [function argument]");

        return new Call(name, callee, typeArguments, paren, args, onValue);
    }

    /**
     * trialexpression := callexpression, [ link, oeject, identifier, [ link, hook, limitedscopeblock ] ] ;
     */
    private Expr parseTrial(Expr prefix) {
        Call call = parseCallExpression();

        if (!check(ARROW)) {
            if (prefix != null) {
                error(prefix.getAnchor(), "Expected `-> eject_on` after a call with a message in front of it");
            }
            return call;
        }

        Token arrow = advance(); // @HINT: consume the `ARROW` token and keep it
        expect(EJECT_ON, "Expected `eject_on` after '->'");
        Variable error = new Variable(expect(IDENTIFIER, "Expected [error-identifier] after `eject_on`"));

        Block useBlock = null;
        if (consumeIf(ARROW)) {
            expect(USE, "Expected `use` after '->'");
            useBlock = parseBlock("`use`", ReturnOwner.USE_BLOCK);
        }

        /* @HINT: One `eject_on` and one `use` per call; anything after that is a mistake */
        if (check(ARROW)) {
            setExpectationForLookAhead("Expected the end of the call after " + (useBlock == null ? "`eject_on`" : "`use`"));
        }
        return new Trial(prefix, call, error, useBlock, arrow);
    }

    /**
     * matchexpression := match, openbracket, identifier, typename, [ of, identifier ], closebracket, 
     *                    openbrace, matchitem, { comma, matchitem }, closebrace ;
     */
    private Expr parseMatch() {
        Token token = advance(); // @HINT: consume the `MATCH` token and keep it
        expect(LPAREN, "Expected '(' after `match`");
        Variable subject = new Variable(expect(IDENTIFIER, "Expected [variable] after '('"));
        TypeRef type = parseType();
        Token variant = consumeIf(TERK) ? expect(IDENTIFIER, "Expected [enum item name] after `of`") : null;
        expect(RPAREN, "Expected ')' after [type]");
        expect(LBRACE, "Expected '{' after ')'");

        List<MatchArm> arms = new ArrayList<>();
        do {
            if (check(RBRACE)) break;
            arms.add(parseMatchArm(subject));
        } while (consumeIf(COMMA));

        expect(RBRACE, "Expected '}' or ',' after [match item]");
        return new Match(token, subject, type, variant, arms);
    }

    private MatchArm parseMatchArm(Variable subject) {
        Token first = peek();
        TypeRef type = null;
        Token variant = null;
        Expr literal = null;
        Destructuring pattern = null;
        boolean catchAll = false;

        if (matchAny(TYPE_NAMES)) {
            type = parseType();
            if (consumeIf(TERK)) {
                variant = expect(IDENTIFIER, "Expected [enum item name] after `of`");
            }
            if (matchAny(LBRACE, LBRACKET)) {
                Pattern parsed = parsePattern();
                Token at = parsed.bracket();
                pattern = takeApart(parsed, new Token(CONST, "const", at.getLineNumber(), at.getColumnNumber()),
                    new Variable(subject.getIdentifier()));
            }
        } else if (check(IDENTIFIER) && first.getImage().equals("_")) {
            advance();
            catchAll = true;
        } else {
            literal = parseUnary();
        }
        expect(DIRECTED, "Expected '=>' after [match pattern]");

        if (!check(LBRACE)) {
            return new MatchArm(first, type, variant, pattern, literal, catchAll, parseInsideBrackets(), null);
        }

        /* @HINT: `{ x * 2 }` is a value while `{ x = 2; }` is a block; only the end tells them apart */
        Expr value = isStatementStart(peekSecond().getType()) && peekSecond().getType() != MATCH && peekSecond().getType() != DEF ? null : attempt(() -> {
            advance();
            Expr inner = parseInsideBrackets();
            expect(RBRACE, "Expected '}'");
            return inner;
        });
        if (value != null) {
            return new MatchArm(first, type, variant, pattern, literal, catchAll, value, null);
        }
        return new MatchArm(first, type, variant, pattern, literal, catchAll, null, parseBlock("`match`", ReturnOwner.MATCH_ARM));
    }

    /* =========================
       ERROR RECOVERY
       ========================= */

    private boolean isStatementStart(TokenType type) {
        return switch (type) {
            case VAR, CONST, STATIC, DEF, IF, FOR, WHILE, DO, SWITCH, MATCH, RETURN, BREAK, CONTINUE,
                DEFER, INVARIANTS, PAUSE, PANIC_ON, SYNC, RELEASE, YIELD, STRUCT, ENUM, TRAIT -> true;
            default -> false;
        };
    }

    /**
     * Skip to where the next statement can start: after a ';', or in
     * front of a '}', a `case` label, `end` or a statement keyword.
     */
    private void synchronizeStatement() {
        int braces = 0;

        while (!isAtEnd()) {
            TokenType type = peek().getType();

            if (braces == 0) {
                if (type == SEMICOLON) {
                    advance();
                    return;
                }
                if (type == RBRACE || type == CASE || type == DEFAULT || type == END || isStatementStart(type)) {
                    return;
                }
            }

            /* @HINT: Skip whole blocks, so that their '}' does not end the enclosing one */
            if (type == LBRACE) braces++;
            if (type == RBRACE) braces--;
            advance();
        }
    }

    /**
     * Skip to the next token that can only start a top-level construct.
     */
    private void synchronizeProgram() {
        int braces = 0;
        boolean moved = false;

        while (!isAtEnd()) {
            TokenType type = peek().getType();
            if (moved && braces <= 0) {
                switch (type) {
                    case MODULE, REQUIRE, DEF, BEGIN, EXPORT, STRUCT, ENUM, TRAIT, IMPLEMENTATION -> {
                        return;
                    }
                    default -> { }
                }
            }
            if (type == LBRACE) braces++;
            if (type == RBRACE) braces--;
            advance();
            moved = true;
        }
    }

    /* =========================
       PARSER HELPERS
       ========================= */

    /**
     * Try a production. When it fails, push every token that it consumed
     * back into the queue and return null.
     */
    private <T> T attempt(Supplier<T> production) {
        int start = consumedTokens.size();
        Token outerPrevious = previousToken;
        int outerNesting = nesting;
        activeAttempts++;

        try {
            T result = production.get();
            return result;
        } catch (ParseException err) {
            while (consumedTokens.size() > start) {
                backtrackOnToken(consumedTokens.removeLast());
            }
            previousToken = outerPrevious;
            nesting = outerNesting;
            return null;
        } finally {
            activeAttempts--;
            if (activeAttempts == 0) consumedTokens.clear();
        }
    }

    /**
     * Check for any of the token types at a choice point or a follow point.
     */
    private boolean matchAny(TokenType... types) {
        TokenType next = peek().getType();
        for (TokenType type : types) {
            if (next == type) return true;
        }
        return false;
    }

    private boolean check(TokenType type) {
        return peek().getType() == type;
    }

    private boolean isAtEnd() {
        return check(EOF);
    }

    private boolean consumeIf(TokenType type) {
        if (!check(type)) return false;
        advance();
        return true;
    }

    /**
     * Validate the grammar: consume the next token when it has the expected
     * type, and fail otherwise.
     */
    private Token expect(TokenType type, String message) {
        setExpectationForTokenType(type, message);
        return advance();
    }

    /**
     * Consume a token from the token queue
     *
     * @throws UnexpectedEndOfInputException
     */
    private Token advance() {
        Token token = peek();
        if (token.getType() == EOF) {
            throw new UnexpectedEndOfInputException("Unexpected end of the source file", token);
        }

        try {
            tokenQueue.pullNextToken(true);
        } catch (InterruptedException ex) {
            throw interrupted();
        }

        if (activeAttempts > 0) consumedTokens.addLast(token);
        previousToken = token;
        return token;
    }

    /**
     * Backtrack on a single token.
     * Push the token back into the token queue.
     */
    private void backtrackOnToken(Token token) {
        tokenQueue.pushBackToken(token);
    }

    /**
     * Lookahead and peek the next token still in the token queue.
     */
    private Token peek() {
        return lookAhead(1);
    }

    private Token peekSecond() {
        return lookAhead(2);
    }

    private Token lookAhead(int distance) {
        try {
            return tokenQueue.peekLookAheadToken(distance);
        } catch (InterruptedException ex) {
            throw interrupted();
        }
    }

    private RuntimeException interrupted() {
        /* @INFO: Restore the interrupted status so the runtime knows this thread was told to shut down */
        Thread.currentThread().interrupt();
        return new IllegalStateException("parser was interrupted while waiting for a token");
    }

    private void enterNesting() {
        if (++nesting > MAX_NESTING) {
            error(peek(), "The code is nested too deeply");
        }
    }

    /**
     * Enforce grammar rules where a lookahead token-type match fails.
     */
    private void setExpectationForLookAhead(String messageInfix) {
        Token next = peek();
        if (next.getType() == EOF) {
            throw new UnexpectedEndOfInputException(messageInfix + " where the file ends", next);
        }
        error(next, messageInfix + " where '" + next.getImage() + "' is found");
    }

    /**
     * Enforce grammar rules where an expected token-type check fails.
     */
    private void setExpectationForTokenType(TokenType type, String messageInfix) {
        if (!check(type)) {
            setExpectationForLookAhead(messageInfix);
        }
    }

    private void error(Token token, String message) {
        throw fail(token, message);
    }

    private ParseException fail(Token token, String message) {
        return new ParseException(message, token);
    }
}
