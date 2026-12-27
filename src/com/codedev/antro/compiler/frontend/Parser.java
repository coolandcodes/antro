package com.codedev.antro.compiler.frontend;

import java.util.ArrayList;
import java.util.List;

import com.codedev.antro.complier.frontend.ast.ExpressionSubTreePrinter;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Stmt;
import com.codedev.antro.compiler.frontend.ast.rules.*;

import com.codedev.antro.compiler.frontend.lexer.LexemeQueue;
import static com.codedev.antro.compiler.frontend.lexer.TokenType.*;

import com.codedev.antro.compiler.frontend.contracts.concerns.ParseException;
import com.codedev.antro.compiler.frontend.contracts.concerns.UnexpectedEndOfInputException;

import com.codedev.antro.compiler.frontend.helpers.NoticeConsoleLogger;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The core logic to turn a stream of tokens into an abstract syntax tree
 */
public class Parser {

    public Parser(LexemeQueue tokenQueue) {
        this.tokenQueue = tokenQueue;
    }

    /* =========================
        COMPOUND EXPRESSIONS
        ======================== */
    private Call parseCallExpression() throws Exception {
        setExpectationForTokenType(COLON, "Expected ':' after `call`");
        advance(); // @HINT: consume the `COLON` token and discard it
        setExpectationForTokenType(IDENTIFIER, "Expected [function name]");
        Token functionNameToken = advance(); // @HINT: consume the `IDENTIFIER token and keep it

        if (functionNameToken == null) {
            error(
                new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                "unrecoverable parser state encountered",
                new NullPointerException("Expected <function name> token where 'nullish' value is found")
            );
        }

        setExpectationForTokenType(LPAREN, "Expected '(' after [function name]");
        advance(); // @HINT: consume the `LPAREN` token and discard it

        List<Expr> args = new ArrayList<>();

        if (!matchAny(RPAREN)) {
            do {
                if (args.size() > 0) {
                    advance(); // @HINT: consume the `COMMA` token and discard it
                }

                args.add(parseExpression(false));
            } while (matchAny(COMMA));
        }

        setExpectationForTokenType(RPAREN, "Expected ')' after last [function argument]");
        Token paren = advance(); // @HINT: consume the `RPAREN` token and keep it (for error handling purposes)

        return new Call(name, null, paren, args);
    }

    private Expr parseTrialSubExpression(Call prefix, Expr call) throws Exception {

        List<Trial.Chain> chains = new ArrayList<>();

        boolean foundEjectOn_Keyword = false;
        boolean foundUse_Keyword = false;

        /* 
            @FIXME:
        
            Right now there's a bug here that allows continous chaining 
            of `-> eject_on error -> use { ... } -> eject_on -> use { ... }`
            and so on and so forth.

            Take care to investigate and provision the right set of invariants
        */
        while (matchAny(ARROW)) {
            advance(); // @HINT: consume the `ARROW` token and discard it

            if (!foundUse_Keyword && (!foundEjectOn_Keyword && matchAny(EJECT_ON))) {
                Token type = advance(); // @HINT: consume the `EJECT_ON` token and keep it

                Expr value = null;

                if (matchAny(IDENTIFIER)) {
                    value = new Variable(advance(), "const"); // @HINT: consume the `IDENTIFIER` token and keep it
                }
                
                if (value == null) {
                    if (!check(ARROW)) {
                        /* @FIXME: I'm lost here... 😅🤣  I will check this out later */
                    }

                    setExpectationForLookAhead("Expected [error-identifier] after `eject_on`");
                }

                foundEjectOn_Keyword = true;
                chains.add(new Trial.Chain(type, value));
                continue;
            }

            if (foundEjectOn_Keyword && (!foundUse_Keyword && matchAny(USE))) {
                Token type = advance(); // @HINT: consume the `USE` token and keep it
                Stmt block = parseBlock('`use`');

                foundUse_Keyword = true;
                chains.add(new Trial.Chain(type, block));
                continue;
            }

            break;
        }

        // @HINT: Check probable error states:

        // @INFO:
        // e.g. a eject_on expression followed by an arrow and then another eject_on
        if (foundEjectOn_Keyword && !foundUse_Keyword && matchAny(EJECT_ON)) {
            setExpectationForLookAhead("Expected 'use' after `->`");
        }

        return new Trial(prefix, call, chains);
    }

    /* =========================
        STATEMENTS
       ========================= */
    
    private Stmt parseStatement() throws Exception {
        if (matchAny(IF)) {
            advance(); // @HINT: consume the `IF` token and discard it
            return parseIf();
        }

        if (matchAny(WHILE)) {
            advance(); // @HINT: consume the `WHILE` token and discard it
            return parseWhile();
        }

        if (matchAny(DO)) {
            advance(); // @HINT: consume the `DO` token and discard it
            return parseDoWhile();
        }

        if (matchAny(FOR)) {
            advance(); // @HINT: consume the `FOR` token and discard it
            return parseFor();
        }

        if (matchAny(SWITCH)) {
            advance(); // @HINT: consume the `SWITCH` token and discard it
            return parseSwitch();
        }

        if (matchAny(DEF)) {
            advance(); // @HINT: consume the `DEF` token and discard it

            setExpectationForTokenType(COLON, "Expected ':' after `def`");
            advance(); // @HINT: consume the `COLON` token and discard it

            setExpectationForTokenType(IDENTIFIER, "Expected [function name] after ':'");
            Token identifier = advance(); // @HINT: consume the `IDENTIFIER` token
            
            if (identifier == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <function-name> token where 'nullish' value is found"
                    )
                );
            }

            return parseFunction(false, identifier);
        }

        if (matchAny(VAR)) {
            advance(); // @HINT: consume the `VAR` token and discard it

            Token nextToken = advance(); // @HINT: consume the `IDENTIFIER` token and keep it
            
            if (nextToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <identifier> token where 'nullish' value is found"
                    )
                );
            }
        

            if (check(ASSIGN)) {
                backtrackOnToken(nextToken); // @INFO: after token is pushed back here
                return parseVarDeclaration(); // @INFO: it subsequently gets consumed here 👈🏼
            }
            
            if (nextToken.getType() != IDENTIFIER) {
                if (nextToken.getType() == ASSIGN) {
                    error(
                        nextToken,
                        "Expected [variable name] after `var` where '"+nextToken.getImage()+"' is found"
                    );
                } else {
                    error(
                        nextToken,
                        "Expected [function name] after `var` where '"+nextToken.getImage()+"' is found"
                    );
                }
            }

            return parseFunction(false, nextToken);
        }

        ExpressionSet set;
        List<Expr> expressions = new ArrayList<>();

        while (true) {
            Expr expr = parseExpression(false);
            expressions.add(expr);
            
            if (matchAny(COMMA)) {
                advance(); // @HINT: consume the `COMMA` token and discard it
                continue;
            }

            if (matchAny(SEMICOLON)) {
                advance(); // @HINT: consume the `SEMICOLON` token and discard it
            }

            break;
        }

        set = new ExpressionSet(expressions);
        return set;
    }

    private Stmt parseStatementWithSync() {

        try {
            return parseStatement();

        } catch (Exception error) {

            /* @TODO: Use `_exceptions` field member o this `Parser` class to collect `error` */

            synchronizeStatement();

            return null; /* @SMELL:  */
        }
    }

    private Stmt parseExport() throws Exception {

        setExpectationForTokenType(COLON, "Expected ':' after `export`");
        advance(); // @HINT: consume the `COLON` token and discard it

        List<Token> _exports = new ArrayList<>();

        if (matchAny(STAR)) {
            _exports.add(
                advance() // @HINT: consume the `STAR` token and keep it
            );
        } else {
            do {
                if (_exports.size() > 0) {
                    advance(); // @HINT: consume the `COMMA` token and discard it
                }

                String errorSuffix = _exports.size() > 0 ? "','" : "`export`";
                setExpectationForTokenType(IDENTIFIER, "Expected <identifier> after " + errorSuffix);

                _exports.add(
                    advance() // @HINT: consume the `IDENTIFIER` token and keep it
                );
            } while (matchAny(COMMA));
        }

    
        setExpectationForTokenType(SEMICOLON, "Expected ';' after [export identifier list]");
        advance(); // @HINT: consume the `SEMICOLON` token and discard it
        
        return new Export(_exports);
    }

    private Stmt parseInvariants() throws Exception {
        setExpectationForTokenType(LBRACE, "Expected '{' after `invariants`");
        advance(); // @HINT: consume the `LBRACE` token an discard it

        List<Expr> expressions = new ArrayList<>();

        while (!check(RBRACE) && !tokenQueue.isAtEnd()) {
            expressions.add(parseExpression(false));

            if (matchAny(SEMICOLON)) {
                advance(); // @HINT: consume the `SEMICOLON` token and discard it
            }
        }

        setExpectationForTokenType(RBRACE, "Expected '}'");
        advance(); // @HINT: consume the `RBRACE` token and discard it

        return new Invariants(expressions);
    }

    private Stmt parseDefer() throws Exception {

        if (matchAny(ARROW)) {
            advance(); // @HINT: consume the `ARROW` token and discard it

            if (matchAny(INVARIANTS)) {
                advance(); // @HINT: consume the `INVARIANTS` token and discard it

                return new Defer(parseInvariants());
            } else {
                setExpectationForLookAhead(INVARIANTS, "Expected `invariants` after '->'");
            }
        }

        ExpressionSet set;
        List<Expr> expressions = new ArrayList<>();

        while (true) {
            Expr expr = parseExpression(false);
            expressions.add(expr);
            
            if (matchAny(COMMA)) {
                advance(); // @HINT: consume the `COMMA` token and discard it
                continue;
            }

            if (matchAny(SEMICOLON)) {
                advance(); // @HINT: consume the `SEMICOLON` token and discard it
            }

            break;
        }

        set = new ExpressionSet(expressions);

        return new Defer(set);
    }

    private Stmt parseReturn() throws Exception {
        Expr value = null;

        if (!matchAny(SEMICOLON)) {
            value = parseExpression(false);
        } else {
            advance(); // @HINT: consume the `SEMICOLON` token and discard it
        }

        return new Return(value);
    }

    private Stmt parsePanic () throws Exception {
        setExpectationForTokenType(IDENTIFIER, "Expected <identifier> after `panic_on`");
        Token errorVariable = advance(); // @HINT: cosume the `IDENTIFIER` token and keep it

        return new PanicOn(errorVariable);
    }

    private Stmt parseContinue(boolean checkForLabel) {
        Token label = null;

        if (checkForLabel) {
            if (matchAny(IDENTIFIER)) {
                label = advance(); // @HINT: consume the `IDENTIFIER` token
            }
        }

        if (matchAny(SEMICOLON)) {
            advance(); // @HINT: consume the `SEMICOLON` token and discard it
        }

        return new Continue(label);
    }

    private Stmt parseBreak(boolean checkForLabel) {
        Token label = null;

        if (checkForLabel) {
            if (matchAny(IDENTIFIER)) {
                label = advance(); // @HINT: consume the `IDENTIFIER` token
            }
        }

        if (matchAny(SEMICOLON)) {
            advance(); // @HINT: consume the `SEMICOLON` token and discard it
        }

        return new Break(label);
    }

    private Stmt parseRequire() {
        
        setExpectationForTokenType(COLON, "Expected ':' after `require`");
        advance(); // @HINT: consume the `COLON` token and discard it

        Token namespaceToken = null;
        Token modulePath = null;

        setExpectationForTokenType(STRING, "Expected string representing module path");
        modulePath = advance(); // @HINT: consume the `STRING` token and keep it

        setExpectationForTokenType(SEMICOLON, "Expected ';'");
        advance(); // @HINT: consume the `SEMICOLON` token and discard it

        if (matchAny(ALIASER)) {
            advance(); // @HINT: consume the `ALIASER` token and discard it

            setExpectationForTokenType(IDENTIFIER, "Expected <identifier> after `as`");
            namespaceToken = advance(); // @HINT: consume the `IDENTIFIER` token and keep it

            setExpectationForTokenType(SEMICOLON, "Expected ';' after [alias export identifier]");
            advance(); // @HINT: consume the `SEMICOLON` token and discard it
        } else {
            setExpectationForTokenType(SEMICOLON, "Expected ';' after [export identifier list]");
            advance(); // @HINT: consume the `SEMICOLON` token and discard it
        }

        return new Require(modulePath, namespaceToken);
    }

    private Stmt parseModule() {

        setExpectationForTokenType(COLON, "Expected ':'");
        advance(); // @HINT: consume the `COLON` token and discard it

        setExpectationForTokenType(STRING, "Expected module path");
        Token path = advance(); // @HINT: consume the `STRING` token and keep it

        setExpectationForTokenType(SEMICOLON, "Expected ';'");
        advance(); // @HINT: consume the `SEMICOLON` token and discard it

        return new Module(path);
    }

    private boolean isStatementStart(TokenType type) {

        switch (type) {

            case VAR:
            case DEF:

            case IF:
            case ELIF:
            case ELSE:

            case FOR:
            case WHILE:
            case DO:
            case SWITCH:

            case RETN:
            case BREAK:
            case CONTINUE:

            case DEFER:

            case REQUIRE:
            case MODULE:
            case EXPORT:

            case BEGIN:

                return true;

            default:
                return false;
        }
    }

    private void synchronizeBlock() {

        while (!tokenQueue.isAtEnd()) {

            TokenType type = peek().getType();

            /*
            * @HINT:
            *
            * The current block ends here.
            *
            * Leave '}' for parseBlock().
            */
            if (type == RBRACE) {
                return;
            }

            /*
            * @HINT:
            *
            * These can indicate that we've crossed a malformed
            * block boundary.
            *
            * Leave them untouched so the appropriate outer parser
            * can handle them.
            */
            if (type == END) {
                return;
            }

            /*
            * @HINT:
            *
            * Switch case/default labels can terminate the current
            * case body.
            */
            if (type == CASE ||
                type == DEFAULT) {
                return;
            }

            /*
            * @HINT:
            *
            * EOF is naturally handled by the loop condition.
            */
            advance();
        }
    }

    private void synchronizeStatement() throws Exception {

        while (!tokenQueue.isAtEnd()) {

            TokenType type = peek().getType();

            /*
            * @HINT:
            *
            * A semicolon marks the end of a statement.
            *
            * Consume it because this method is recovering from
            * an error in the current statement.
            */
            if (type == SEMICOLON) {
                advance();
                return;
            }

            /*
            * @HINT:
            *
            * We have reached the end of the enclosing block.
            *
            * DO NOT consume '}'.
            */
            if (type == RBRACE) {
                return;
            }

            /*
            * @HINT:
            *
            * Switch labels are statement/block boundaries.
            *
            * DO NOT consume them.
            */
            if (type == CASE ||
                type == DEFAULT) {
                return;
            }

            /*
            * @HINT:
            *
            * Main-block termination.
            */
            if (type == END) {
                return;
            }

            /*
            * @HINT:
            *
            * If this looks like the beginning of another statement,
            * stop before consuming it.
            */
            if (isStatementStart(type)) {
                return;
            }

            advance();
        }
    }

    private void synchronizeExpression() {

        int parentheses = 0;
        int brackets = 0;
        int braces = 0;

        while (!tokenQueue.isAtEnd()) {

            TokenType type = peek().getType();

            switch (type) {

                case LPAREN:
                    parentheses++;
                    advance();
                    continue;

                case RPAREN:

                    if (parentheses > 0) {
                        parentheses--;
                        advance();
                        continue;
                    }

                    /*
                    * @HINT:
                    *
                    * We reached the ')' belonging to the caller.
                    */
                    if (brackets == 0 && braces == 0) {
                        return;
                    }

                    break;


                case LBRACKET:
                    brackets++;
                    advance();
                    continue;

                case RBRACKET:

                    if (brackets > 0) {
                        brackets--;
                        advance();
                        continue;
                    }

                    if (parentheses == 0 && braces == 0) {
                        return;
                    }

                    break;


                case LBRACE:
                    braces++;
                    advance();
                    continue;

                case RBRACE:

                    if (braces > 0) {
                        braces--;
                        advance();
                        continue;
                    }

                    if (parentheses == 0 && brackets == 0) {
                        return;
                    }

                    break;


                /*
                * @HINT:
                *
                * Expression terminators.
                */
                case COMMA:

                    if (parentheses == 0 &&
                        brackets == 0 &&
                        braces == 0) {
                        return;
                    }

                    break;


                case SEMICOLON:

                    if (parentheses == 0 &&
                        brackets == 0 &&
                        braces == 0) {
                        return;
                    }

                    break;


                /*
                * @HINT:
                *
                * These are boundaries belonging to an outer
                * grammar production.
                */
                case CASE:
                case DEFAULT:
                case ELSE:
                case ELIF:
                case END:

                    if (parentheses == 0 &&
                        brackets == 0 &&
                        braces == 0) {
                        return;
                    }

                    break;

                default:
                    break;
            }

            /*
            * @HINT:
            *
            * Don't swallow the beginning of another statement when
            * we're already at the outermost nesting level.
            */
            if (parentheses == 0 &&
                brackets == 0 &&
                braces == 0 &&
                isStatementStart(type)) {

                return;
            }

            /* @HINT: discard token */
            advance();
        }
    }

    private void synchronize() throws Exception {

        Token currentToken = advance();
    
        while (!tokenQueue.isAtEnd()) {

            /* @FIXME: Fix #TODO and uncomment later

            if (currentToken == null) {
                // @TODO: Throw exception here...
            }
            */
    
            if (currentToken.getType() == SEMICOLON) {
                return;
            }
    
            switch (peek().getType()) {
    
                // @HINT: declarations
                case DEF:
                case VAR:
            
                // @HINT: control statements
                case IF:
                case ELIF:
                case ELSE:
                case FOR:
                case WHILE:
                case DO:
                case SWITCH:
            
                // @HINT: flow
                case BREAK:
                case CONTINUE:
                case RETN:
            
                // @HINT: module
                case MODULE:
                case REQUIRE:
                case EXPORT:
            
                // @HINT: main
                case BEGIN:
                case END:
            
                // @HINT: switch labels
                case CASE:
                case DEFAULT:
            
                // @HINT: block boundaries
                case LBRACE:
                case RBRACE:
            
                // @HINT: end-of-file
                case EOF:
                    return;
            }
    
            currentToken = advance();
        }
    }

    private Block recoverBlock() throws Exception {

        List<Stmt> statements = new ArrayList<>();

        while (!tokenQueue.isAtEnd() && !check(RBRACE)) {

            int startPosition = current;

            try {

                Stmt statement = parseStatement();

                if (statement != null) {
                    statements.add(statement);
                }

            } catch (Exception error) {

                /* @TODO: Use `_exceptions` field member o this `Parser` class to collect `error` */

                synchronizeStatement();

            }

            /*
            * @HINT:
            *
            * Progress guarantee:
            *
            * A recovery routine must never leave the parser
            * permanently positioned at the same token.
            */
            if (current == startPosition && !tokenQueue.isAtEnd()
                    && !check(RBRACE)) {

                advance();
            }
        }

        /*
        * @HINT:
        *
        * Consume the closing brace if it exists.
        * Otherwise report an unterminated block.
        */
        if (check(RBRACE)) {

            advance();

        } else {

            error(
                peek(),
                "Expected '}' before end of source."
            );
        }

        return new Block(statements);
    }

    private Stmt parseBlock(String owner) throws Exception {
        setExpectationForTokenType(LBRACE, "Expected '{' after "+owner);
        advance(); // consume the `LBRACE` token and discard it

        List<Stmt> statements = new ArrayList<>();

        while (!matchAny(RBRACE)) {
            if (matchAny(CONTINUE)) {
                advance(); // @HINT: consume the `CONTINUE` token and discard it
                statements.add(parseContinue(true));
            }

            else if (matchAny(BREAK)) {
                advance(); // @HINT: consume the `BREAK` token and discard it
                statements.add(parseBreak(true));
            }

            else {

                if (owner.equals("`function`")) {
                    if (matchAny(RETURN)) {
                        advance(); // @HINT: consume the `RETURN` token and discard it

                        statements.add(parseReturn());
                    }

                    if (matchAny(PANIC_ON)) {
                        advance(); // @HINT: consume the `PANIC_ON` token and discard it

                        statements.add(parsePanic());
                    }

                    if (matchAny(DEFER)) {
                        advance(); // @HINT: consume the `DEFER` token and discard it

                        statements.add(parseDefer());
                    }
                }

                statements.add(parseStatement());
            }
        }

        String tag = owner.equals("`function`") ? " declaration body" : " statement body";
        setExpectationForTokenType(RBRACE, "Expected '}' after ["+owner+tag+"]");
        advance(); // @HINT: consume the `RBRACE` token and discard it

        return new Block(statements);
    }

    private Stmt parseBlockWithSync (String owner) throws Exception {

        try {
            return parseBlock(owner);

        } catch (ParseError error) {

            /* @TODO: Use `_exceptions` field member o this `Parser` class to collect `error` */

            synchronizeBlock();

            return recoverBlock();
        }
    }

    private void synchronizeProgram() {

        while (!tokenQueue.isAtEnd()) {

            TokenType type = peek().getType();

            /*
            * @HINT:
            *
            * Top-level synchronization points.
            *
            * Leave these tokens untouched so `parseProgram()`
            * can process them.
            */
            switch (type) {

                case MODULE:
                case REQUIRE:
                case DEF:
                case BEGIN:
                case EXPORT:
                case EOF:
                    return;

                default:
                    break;
            }

            /*
            * @HINT:
            *
            * A top-level declaration may also be preceded
            * by a statement terminator.
            */
            if (type == TERMINATOR) {
                advance();
                continue;
            }

            /*
            * @HINT:
            *
            * Skip malformed top-level content.
            */
            advance();
        }
    }

    private MainBlock parseEntryRoot() throws Exception {

        setExpectationForTokenType(COLON, "Expected ':' after `main`");
        advance(); // @HINT: consume the `COLON` token and discard it

        setExpectationForTokenType(LPAREN, "Expected '(' after `:`");
        advance(); // @HINT: consume the `LPAREN` token and discard it

        List<Token> params = new ArrayList<>();

        if (matchAny(VOID)) {
            advance(); // @HINT: consume the `VOID` token and discard it
        } else {

            do {
                if (params.size() > 0) {
                    advance(); // consume the `COMMA` token and discard it
                }

                String errorSuffix = params.size() > 0 ? "','" : "'('";
                setExpectationForTokenType(IDENTIFIER, "Expected <parameter> after " + errorSuffix);

                params.add(
                    advance() // @HINT: consume the `IDENTIFIER` token and keep it
                );
            } while (matchAny(COMMA));
        }

        setExpectationForTokenType(RPAREN, "Expected ')' after [parameter list]");
        advance(); // @HINT: consume the `RPAREN` token and discard it

        List<Stmt> body = new ArrayList<>();

        while (!check(END) && !tokenQueue.isAtEnd()) {
            body.add(parseStatement());
        }

        setExpectationForTokenType(END, "Expected 'end'");
        advance(); // @HINT: consume the `END` token and discard it

        if (matchAny(SEMICOLON)) {
            advance(); // @HINT: consume the `SEMICOLON` token and discard it
        }

        return new MainBlock(params, body);
    }

    public Program parseProgram() throws ParseException {

        List<Exception> _exceptions = new ArrayList<>(); /* @TODO: Make this a field member on this `Parser` class */

        List<Require> _requires = new ArrayList<>();
        List<Stmt> _definitions = new ArrayList<>();

        Module _module = null;
        Export _export = null;
        MainBlock _main = null;

        ParseException parseError = new ParseException("Syntax error encountered");

        boolean found_ModuleLead = false;
        boolean found_ExportPoint = false;
        boolean found_EntryPoint = false;

        while (!tokenQueue.isAtEnd()) {
            try {
                if (found_ModuleLead && matchAny(MODULE)) {
                    setExpectationForLookAhead(
                        "Unexpected top-level construct - duplicate occurence found;"
                    );
                }
                
                if (!found_ModuleLead && matchAny(MODULE)) {
                    found_ModuleLead = true;
                    advance(); // @HINT: consume the `MODULE` token and discard it
        
                    _module = parseModule();
                    continue;
                }
                
                if (matchAny(REQUIRE)) {
                    advance(); // @HINT: consume the `REQUIRE` token and discard it
                    
                    requires.add(parseRequire());
                    continue;
                }
            } catch (Exception err) {
                _exceptions.add(err);

                // @TODO: Replace `synchronize()` with `synchronizeProgram()` later on
                synchronize();
            }
            break;
        }

        if (!found_ModuleLead) {
            _exceptions.add(
                error(
                    peek(),
                    "No `package` statement found"
                )
            );
        }

        while (!tokenQueue.isAtEnd()) {

            try {

                if (found_EntryPoint && matchAny(BEGIN)) {
                    setExpectationForLookAhead(
                        "Unexpected top-level construct - duplicate occurence found;"
                    );
                }

                if (!found_EntryPoint && matchAny(BEGIN)) {
                    found_EntryPoint = true;
                    advance(); // @HINT: consume the `BEGIN` token and discard it
        
                    _main = parseEntryRoot();
                    
                    continue;
                }

                if (matchAny(DEF)) {
                    advance(); // @HINT: consume the `DEF` token and discard it

                    setExpectationForTokenType(COLON, "Expected ':' after `def`");
                    advance(); // @HINT: consume the `COLON` token and discard it

                    setExpectationForTokenType(IDENTIFIER, "Expected [function name] after ':'");
                    Token identifier = advance(); // @HINT: consume the `IDENTIFIER` token
                    
                    if (identifier == null) {
                        error(
                            new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                            "unrecoverable parser state encountered",
                            new NullPointerException(
                                "Expected <identifier>/<function-name> token where 'nullish' value is found"
                            )
                        );
                    }

                    if (peek().getType() == LBRACE) {
                        _definitions.add(parseFunction(true, identifier));
                    } else {
                        ExpressionSet set;
                        List<Expr> expressions = new ArrayList<>();
                
                        Expr expr = parsePrimary();
                        expressions.add(expr);
            
                        if (matchAny(SEMICOLON)) {
                            advance(); // @HINT: consume the `SEMICOLON` token and discard it
                        }

                        set = new ExpressionSet(expressions);
                        _definitions.add(set);
                    }

                    continue;
                }
            } catch (Exception e) {
                _exceptions.add(e);

                // @TODO: Replace `synchronize()` with `synchronizeProgram()` later on
                synchronize();
            }
            break;
        }

        
        // if (!found_EntryPoint) {
        //     // @NOTE: Need more thought around this since every (.antro) source file doesn't require an entry point
        //     // @INFO: The code generator itself is required to check for the existence of at least one entry point
        //     _exceptions.add(
        //         error(
        //             peek(),
        //             "No `begin` block found"
        //         )
        //     );
        // }

        while (!tokenQueue.isAtEnd()) {
            try  {
                if (!matchAny(EXPORT)) {
                    setExpectationForLookAhead(
                        "Unexpected top-level construct - invalid invocation found;"
                    );
                }

                if (found_ExportPoint && matchAny(EXPORT)) {
                    setExpectationForLookAhead(
                        "Unexpected top-level construct - duplicate occurence found;"
                    );
                }
                
                if (!found_ExportPoint && matchAny(EXPORT)) {
                    found_ExportPoint = true;
                    advance(); // @HINT: consume the `EXPORT` token and discard it
        
                    _export = parseExport();
                    continue;
                }
            } catch (Exception ex) {
                _exceptions.add(ex);

                // @TODO: Replace `synchronize()` with `synchronizeProgram()` later on
                synchronize();
            }
            break;
        }

        if (!found_ExportPoint) {
            _exceptions.add(
                error(
                    peek(),
                    "No `export` statement found for module"
                )
            );
        }

        if (_exceptions.size() > 0) {
            parseError.setExceptions(_exceptions);
            throw parseError;
        }

        return new Program(
            _module,
            _requires,
            _definitions,
            _main,
            _export
        );
    }

    public ParseTree parse () throws ParseException {
         Program prog = parseProgram();

         return new ParseTree(prog);
    }

    private Stmt parseVarDeclaration() throws Exception {

        List<Expr> declarations = new ArrayList<>();

        do {
            if (declarations.size() > 0) {
                advance(); // @HINT: consume the `COMMA` token and discard it
            }

            setExpectationForTokenType(IDENTIFIER, "Expected [variable name] after `var`");
            Token name = advance(); // @HINT: consume the `IDENTIFIER` token and keep it

            Expr initializer = null;
            Token operator = null;

            if (matchAny(ASSIGN)) {
                operator = advance(); // @HINT: consume the `ASSIGN` token and keep it
            }

            if (operator == null) {
                if (matchAny(COMMA)) {
                    declarations.add(new Variable(name, "var"));
                    continue;
                }

                setExpectationForLookAhead("Expected [assignment operator] after [variable name]");
            }

            initializer = parseExpression(false);

            declarations.add(new Assignment(new Variable(name, "var"), operator, initializer));

        } while (matchAny(COMMA));

        if (matchAny(SEMICOLON)) {
            advance(); // @HINT: consume the `SEMICOLON` token and discard it
        }

        return new ExpressionSet(declarations);
    }
    
    private Stmt parseIf() throws Exception {
        setExpectationForTokenType(LPAREN, "Expected '(' after `if`");
        advance(); // @HINT: consume the `LPAREN` token and discard it

        Expr IfCondition = parseExpression(false);

        setExpectationForTokenType(RPAREN, "Expected ')' after `if` [condition expression]");
        advance(); // @HINT: consume the `RPAREN` token and discard it

        Stmt thenBranch = parseBlock('`if`');

        List<Stmt> elifs = new ArrayList<>();

        while (matchAny(ELIF)) {
            advance(); // @HINT: consume the `ELIF` token and discard it

            setExpectationForTokenType(LPAREN, "Expected '(' after `elif`");
            advance(); // @HINT: consume the `LPAREN` token and discard it

            Expr elIfCondition = parseExpression(false);

            setExpectationForTokenType(RPAREN, "Expected ')' after `elif` [condition expression]");
            advance(); // @HINT: consume the `RPAREN` token and discard it

            Stmt block = parseBlock('`else if`');

            elifs.add(new If(elIfCondition, block, List.of(), null));
        }

        Stmt elseBranch = null;

        if (matchAny(ELSE)) {
            advance(); // @HINT: consume the `ELSE` token and discard it

            elseBranch = parseBlock('`else`');
        }

        return new If(ifCondition, thenBranch, elifs, elseBranch);
    }
    
    private Stmt parseWhile() throws Exception {
        setExpectationForTokenType(LPAREN, "Expected '(' after `while`");
        advance(); // @HINT: consume the `LPAREN` token and discard it

        Expr condition = parseExpression(false);

        setExpectationForTokenType(RPAREN, "Expected ')' after [condition]");
        advance(); // @HINT: consume the `RPAREN` token and discard it

        Stmt body = parseBlock('`while`');

        return new While(condition, body);
    }
    
    private Stmt parseDoWhile() throws Exception {
        Stmt body = parseBlock('`do while`');

        setExpectationForTokenType(WHILE, "Expected 'while' after [do block]");
        advance(); // @HINT: consume the `WHILE` token and discard it

        setExpectationForTokenType(LPAREN, "Expected '(' after `while`");
        advance(); // @HINT: consume the `LPAREN` token and discard it

        Expr condition = parseExpression(false);

        setExpectationForTokenType(RPAREN, "Expected ')' after [condition]");
        advance(); // @HINT: consume the `RPAREN` token and discard it

        return new DoWhile(body, condition);
    }

    private Stmt parseFor() throws Exception {
        setExpectationForTokenType(LPAREN, "Expected '(' (after `for`)");
        advance(); // @HINT: consume the `LPAREN` token and discard it

        // @HINT: initializer part (can be empty)
        Stmt initializer = null;

        if (!matchAny(SEMICOLON)) {
            initializer = parseExpression(true);
        }

        setExpectationForTokenType(SEMICOLON, "Expected ';'");
        advance(); // @HINT: consume the `SEMICOLON` token and discard it

        // @HINT: condition part (can be empty too)
        Expr condition = null;

        if (!matchAny(SEMICOLON)) {
            condition = parseExpression(true);
        }

        setExpectationForTokenType(SEMICOLON, "Expected ';'");
        advance(); // @HINT: consume the `SEMICOLON` token and discard it

        // @HINT: increment part (also possibly empty)
        Expr increment = null;

        if (!matchAny(RPAREN)) {
            increment = parseExpression(false);
        }

        setExpectationForTokenType(RPAREN, "Expected ')'");
        advance(); // @HINT: consume the `RPAREN` token and discard it

        Stmt body = parseBlock('`for`');

        return new For(initializer, condition, increment, body);
    }

    private Stmt parseSwitch() throws Exception {
        setExpectationForTokenType(LPAREN, "Expected '(' after `switch`");
        advance(); // @HINT: consume the `LPAREN` token and discard it

        Expr expr = parseExpression(false);

        setExpectationForTokenType(RPAREN, "Expected ')' after [switch expression/value]");
        advance(); // @HINT: consume the `RPAREN` token and discard it

        setExpectationForTokenType(LBRACE, "Expected '{' after '('");
        advance(); // @HINT: consume the `LBRACE` token and discard it

        List<Case> cases = new ArrayList<>();
        Stmt defaultBranch = null;

        boolean foundCase_Keyword = false;
        boolean foundDefault_Keyword = false;

        while (!matchAny(RBRACE)) {

            /* @HINT: Cannot have a `default` statement before a `case` statement */
            if (!foundDefault_Keyword && matchAny(CASE)) {
                advance(); // @HINT: consume the `CASE` token and discard it
                Expr value = parseExpression(false);

                setExpectationForTokenType(COLON, "Expected ':' after [case expression/value]");
                advance(); // @HINT: consume the `COLON` token and discard it

                List<Stmt> body = new ArrayList<>();
                
                while (!check(CASE) && !check(RBRACE)) {
                    if (matchAny(CONTINUE)) {
                        advance(); // @HINT: consume the `CONTINUE` token and discard it
                        statements.add(parseContinue(false));
                    } else {
                        body.add(parseStatement());
                    }
                }

                foundCase_Keyword = true;
                cases.add(new Switch.Case(value, body));
            }

            /* @HINT: Cannot have more than one `default` statement */
            else if (!foundDefault_Keyword && matchAny(DEFAULT)) {
                advance(); // @HINT: consume the `DEFAULT` token and discard it

                setExpectationForTokenType(COLON, "Expected ':' after `default`");
                advance(); // @HINT: consume the `COLON` token and discard it

                List<Stmt> body = new ArrayList<>();

                while (!check(RBRACE)) {
                    if (matchAny(CONTINUE)) {
                        advance(); // @HINT: consume the `CONTINUE` token and discard it
                        statements.add(parseContinue(false));
                    } else {
                        body.add(parseStatement());
                    }
                }

                foundDefault_Keyword = true;
                defaultBranch = new Block(body);
            }

            // @HINT: Check for probable error states:

            // @INFO
            // e.g. having a case after a default block
            if (foundDefault_Keyword && matchAny(CASE)) {
                setExpectationForLookAhead("Expected 'break' after `default`");
            }

            // @INFO
            // e.g. having a default block after a default block
            if (foundDefault_Keyword && matchAny(DEFAULT)) {
                setExpectationForLookAhead("Expected 'break' after `default`");
            }

            /* @HINT: Deal with non-fall-through cases and a single default */
            if ((foundCase_Keyword && !matchAny(CASE)) || foundDefault_Keyword) {
                String type = foundDefault_Keyword ? "default" : "case";
                setExpectationForTokenType(BREAK, "Expected `break` after ["+type+" block body]");
                advance(); // @HINT: consume the `BREAK` token and discard it

                parseBreak(false); // @HINT: discard break statement details
            }

            /* @HINT: Deal with fall-through cases */
            continue;
        }

        setExpectationForTokenType(RBRACE, "Expected '}' after [switch statement body]");
        advance(); // @HINT: consume the `RBRACE` token and discard it

        return new Switch(expr, cases, defaultBranch);
    }

    private Stmt parseFunction(boolean isGlobalDefinition, Token functionName) throws Exception {
        setExpectationForTokenType(LPAREN, "Expected '(' after [function name]");
        advance(); // @HINT: consume the `LPAREN` token and discard it

        List<Token> params = new ArrayList<>();
        if (!matchAny(RPAREN)) {
            boolean startFlag = true;
            do {
                if (params.size() > 0) {
                    advance(); // @HINT: consume the `COMMA` token and discard it
                }

                String message = startFlag
                ? "Expected [function parameter] after '('"
                : "Expected [function parameter] after ','";

                setExpectationForTokenType(IDENTIFIER, message);
                params.add(advance()); // @HINT: consume each `IDENTIFIER` token and keep it
                startFlag = false;
            } while (matchAny(COMMA));
        }

        setExpectationForTokenType(RPAREN, "Expected ')' or ',' after [function parameter]");
        advance(); // @HINT: consume the `RPAREN` token and discard it

        Stmt body = parseBlock('`function`');
        
        if (isGlobalDefinition) {
            setExpectationForTokenType(SEMICOLON, "Expected ';' after [`function` declaration body]");
            advance(); // @HINT: consume the `SEMICOLON` token and discard it
        } else {
            if (matchAny(SEMICOLON)) {
                advance(); // @HINT: consume the `SEMICOLON` token and discard it
            }
        }

        return new Function(functionName, params, body, isGlobalDefinition);
    }


    /* ===========================
       RIGHT-RECURSIVE EXTRACTION
       ========================== */

    public Expr parseExpression(boolean isDelimited) throws Exception {
        Expr expr = return parseAssignment();

        if (isDelimited) {
            setExpectationForTokenType(SEMICOLON, "Expected ';' after [expression]");
            advance(); // @HINT: consume the `SEMICOLON` token and discard it
        }

        return expr;
    }

    private Expr parseExpressionWithSync(boolean isDelimited) {

        try {
            return parseExpression(isDelimited);

        } catch (Exception error) {

            /* @TODO: Use `_exceptions` field member o this `Parser` class to collect `error` */

            synchronizeExpression();

            return null; /* @SMELL: */
        }
    }

    /* ====================================
       EXPRESSIONS (with lowest precedence)
       ==================================== */

    private Expr parseAssignment() throws Exception {
        Expr expr = parseLogicalOr();

        if (matchAny(ASSIGN, PLUS_ASSIGN, MINUS_ASSIGN, STAR_ASSIGN, SLASH_ASSIGN, MOD_ASSIGN)) {
            Token operatorToken = advance(); // @HINT: consume the `*_ASSIGN` token and keep it
            Expr value = parseAssignment();

            if (operatorToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <assignment-operator> token where 'nullish' value is found"
                    )
                );
            }

            if (expr instanceof Variable) {
                Variable v = (Variable) expr;
                Token variableToken = v.getIdentifier();
                if (variableToken.getType() != IDENTIFIER) {
                    error(
                        variableToken,
                        "reserved keywords cannot be used for <identifier> where '"+variableToken.getImage()+"' is found"
                    );
                }
                return new Assignment(expr, operatorToken, value);
            }

            ExpressionSubTreePrinter printer = new ExpressionSubTreePrinter();
            error(operatorToken, "Invalid assignment for target expression: '" + printer.print(expr) + "'");
        }

        return expr;
    }

    private Expr parseLogicalOr() throws Exception {
        Expr expr = parseLogicalAnd();

        while (matchAny(LOGICAL_OR)) {
            Token operatorToken = advance(); // @HINT: consume the `LOGICAL_OR` token and keep it 
            Expr right = parseLogicalAnd();
            if (operatorToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <logical-operator> token where 'nullish' value is found"
                    )
                );
            }
            return new Binary(expr, operatorToken, right);
        }

        return expr;
    }

    private Expr parseLogicalAnd() throws Exception {
        Expr expr = parseEquality();

        while (matchAny(LOGICAL_AND)) {
            Token operatorToken = advance(); // @HINT: consume the `LOGICAL_AND` token and keep it 
            Expr right = parseEquality();
            if (operatorToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <logical-operator> token where 'nullish' value is found"
                    )
                );
            }
            expr = new Binary(expr, operatorToken, right);
        }

        return expr;
    }

    private Expr parseEquality() throws Exception {
        Expr expr = parseRelational();

        while (matchAny(EQUAL, NOT_EQUAL)) {
            Token operatorToken = advance();
            Expr right = parseRelational();
            if (operatorToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <relational-operator> token where 'nullish' value is found"
                    )
                );
            }
            expr = new Binary(expr, operatorToken, right);
        }

        return expr;
    }

    private Expr parseRelational() throws Exception {
        Expr expr = parseBitwise();

        while (matchAny(LESS, LESS_EQUAL, GREATER, GREATER_EQUAL)) {
            Token operatorToken = advance(); // @HINT: consume any of the relational operator token(s) and keep it 
            Expr right = parseBitwise();
            if (operatorToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <operator> token where 'nullish' value is found"
                    )
                );
            }
            expr = new Binary(expr, operatorToken, right);
        }

        return expr;
    }

    private Expr parseBitwise() throws Exception {
        Expr expr = parseArithmetic();

        while (matchAny(BIT_AND, BIT_OR, SHIFT_LEFT, SHIFT_RIGHT)) {
            Token operatorToken = advance(); // @HINT: consume any of the bitwise operator token(s) and keep it
            Expr right = parseArithmetic();
            if (operatorToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <bitwise-operator> token where 'nullish' value is found"
                    )
                );
            }
            expr = new Binary(expr, operatorToken, right);
        }

        return expr;
    }

    private Expr parseArithmetic() throws Exception {
        Expr expr = parseUnary();

        while (matchAny(PLUS, MINUS, STAR, SLASH, MODULO)) {
            Token operatorToken = advance(); // @HINT: consume any of the binary arithmetic operator token(s) and keep it
            Expr right = parseUnary();
            if (operatorToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <arithmetic-operator> token where 'nullish' value is found"
                    )
                );
            }
            expr = new Binary(expr, operatorToken, right);
        }

        return expr;
    }

    private Expr parseUnary() throws Exception {
        if (isTrialStart()) {
            CallExpr call = null;
            Expr prefix = null;

            if (matchAny(STRING, FORMATTED_STRING)) {
                Token literalToken = advance(); // @HINT: consume the `*_STRING` token and keep it

                if (literalToken == null) {
                    error(
                        new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                        "unrecoverable parser state encountered",
                        new NullPointerException(
                            "Expected <literal> token where 'nullish' value is found"
                        )
                    );
                }
                
                prefix = new Literal(literalToken.getImage(), ".str");
                
                if (matchAny(COMMA)) {
                    advance(); // @HINT: consume the `COMMA` token an discard it

                    if (!check(CALL)) {
                        return prefix;
                    }
                } else {
                    ; /* @TODO: Figure out the state of the parser at this point and derive an invariant */
                }

                return prefix;
            }

            if (matchAny(CALL)) {
                advance(); // @HINT: consume the `CALL` token and discard it
                call = parseCallExpression();

                if (check(ARROW)) {
                    return parseTrialSubExpression(prefix, call);
                }

                return call;
            }
        }

        if (matchAny(LOGICAL_NOT, PLUS, MINUS, INCREMENT, DECREMENT)) {
            Token operatorToken = advance(); // @HINT: consume any of the unary arithmetic operator token(s) and keep it
            Expr right = parseUnary();
            if (operatorToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <unary-operator> token where 'nullish' value is found"
                    )
                );
            }
            return new Unary(operatorToken, right);
        }
        
        return parsePrimary();
    }

    private Expr parsePrimary() throws Exception {
        if (matchAny(INT_LITERAL, FLOAT_LITERAL, STRING, FORMATTED_STRING, BOOLEAN, NULL)) {
            Token literalToken = advance(); // comsume any of the literal type token(s) andd keep it
            if (literalToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException(
                        "Expected <literal> token where 'nullish' value is found"
                    )
                );
            }
            Object value = null;
            String format = ".any";

            try {
                switch (literalToken.getType()) {
                    case INT_LITERAL:
                        value = Integer.parseInt(literalToken.getImage());
                        format = ".int";
                    break;
                    case DOUBLE_LITERAL:
                        value = Double.parseDouble(literalToken.getImage());
                        format = ".double";
                    break;
                    case FLOAT_LITERAL:
                        value = Float.parseFloat(literalToken.getImage());
                        format = ".float";
                    break;
                    case LONG_LITERAL:
                        value = Long.parseLong(literalToken.getImage());
                        format = ".long";
                    case STRING:
                    case FORMATTED_STRING:
                        value = literalToken.getImage();
                        format = ".str";
                    break;
                    case BOOLEAN:
                        value = Boolean.parseBoolean(literalToken.getImage());
                        format = ".bool";
                    break;
                    default:
                        value = literalToken.getImage();
                        if (value === 'null') {
                            format = ".nil";
                            value = null;
                        }
                    break;
                }
            } catch (NumberFormatException ex) {
                value = null;
                format = ".nil";
            }

            return new Literal(value, format);
        }

        if (matchAny(IDENTIFIER)) {
            Token identifierToken = advance(); // @HINT: consume the `IDENTIFIER` token and keep it
            if (identifierToken == null) {
                error(
                    new Token(EOF, '\0', tokenQueue.getLastSeenLineNumber() + 1, 1),
                    "unrecoverable parser state encountered",
                    new NullPointerException("Expected <identifier> token where 'nullish' value is found")
                );
            }
            return new Variable(identifierToken, "var");
        }

        if (matchAny(LPAREN)) {
            Expr expr = parseExpression(false);
            setExpectationForTokenType(RPAREN, "Expected token ')'");
            advance(); // @HINT: consume the `RPAREN` token and discard it
            
            return expr;
        }

        setExpectationForLookAhead("Expected a <literal> or a <parentesized-expression>");
    }





    



    /* =========================
       PARSER HELPERS
       ========================= */

    /**
     * 
     */
    private boolean matchAny(TokenType... types) {
        for (TokenType t : types) {
            if (check(t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 
     */
    private boolean check(TokenType type) {
        try {
            return !tokenQueue.isAtEnd() && peek().getType() == type;
        } catch (InterruptedException ex) {
            // @INFO: Restore interrupted status
            Thread.currentThread().interrupt(); 
            return false;
        }
    }

    /**
     * Consume a token from the token queue
     */
    private Token advance() {
        try {
            Token nextToken = tokenQueue.pullNextToken(true);
            int MAX_WAIT_CYCLE = 2;
            int CURR_WAIT_CYCLE = 0;

            while (nextToken == null || tokenQueue.isAtCapacity()) {
                Thread.sleep(100);
                if (CURR_WAIT_CYCLE >= MAX_WAIT_CYCLE) {
                    NoticeConsoleLogger.logMessage(
                        "PARSER",
                        "advance(...) queue seems to be empty or tokenizer has halted"
                    );
                    break;
                }
                nextToken = tokenQueue.pullNextToken();
                CURR_WAIT_CYCLE++;
            }

            return nextToken;
        } catch (InterruptedException ex) {
            /* 
                @INFO:
                
                Restore the interrupted status so the thread pool / runtime 
                knows this thread was told to shut down.
            */
            Thread.currentThread().interrupt();
        } finally {
            return null; /* @SMELL: Ignore!! */
        }
    }

    /**
     * Backtrack on a single token.
     * Push the token back into the token queue.
     */
    private void backtrackOnToken (Token token) {
        if (token != null) {
            tokenQueue.pushBackToken(token);
        }
    }

    /**
     * Lookahead and peek the next token still in the token queue.
     */
    private Token peek() {
        try {
            if (!tokenQueue.isAtEnd()) {
                return tokenQueue.peekLookAheadToken();
            }
        } catch (InterruptedException ex) {
            /* 
                @INFO:
                
                Restore the interrupted status so the thread pool / runtime 
                knows this thread was told to shut down.
            */
            Thread.currentThread().interrupt();
        } finally {
          return new Token(EOF, String.valueOf('\0'), tokenQueue.getLastSeenLineNumber() + 1, 1);
        }
    }

    /**
     * Check if a trail compound expression is up ahead in the stream of tokens
     */
    private boolean isTrialStart() {
        return check(STRING) || check(FORMATTED_STRING) || check(CALL);
    }

    /**
     * Enforce grammar rules where a lookahead token-type match fails.
     */
    private void setExpectationForLookAhead(String messageInfix) throws Exception {
        Token nextToken = peek();
        error(nextToken, messageInfix + " where '"+nextToken.getImage()+"' is found");
    }

    /**
     * Enforce grammar rules where an expected token-type check fails.
     */
    private void setExpectationForTokenType(TokenType type, String messageInfix) throws Exception {
        if (!check(type)) {
            setExpectationForLookAhead(messageInfix);
        }
    }

    /**
     * Report syntax errors using the token at the point of offending sequence
     */
    private void error(Token token, String messageSuffix) throws Exception {
        String messagePrefix = "[line: " + token.getLineNumber() + ", column: " + token.getColumnNumber() + "]; ";

        if (tokenQueue.hasMoreTokens() && tokenQueue.isEOFToken(token)) {
            UnexpectedEndOfInputException eofEx = throw new UnexpectedEndOfInputException(
                "parser token queue not exhausted yet EOF token encountered"
            );
            throw new Exception(
                messagePrefix + messageSuffix,
                eofEx
            );
        }

        throw new Exception(
            messagePrefix + messageSuffix
        );
    }

    /**
     * Report null reference and runtime issues
     */
    private void error(Token token, String messageSuffix, RuntimeException ex) throws Exception {
        String messagePrefix = "[line: " + token.getLineNumber() + ", column: " + token.getColumnNumber() + "]; ";

        if (tokenQueue.hasMoreTokens() && tokenQueue.isEOFToken(token)) {
            UnexpectedEndOfInputException eofEx = new UnexpectedEndOfInputException(
                "parser token queue not exhausted yet EOF token encountered",
                ex
            );
            throw new Exception(
                messagePrefix + messageSuffix,
                eofEx
            );
        }

        throw new Exception(
            messagePrefix + messageSuffix,
            ex
        );
    }
}
