package com.codedev.antro.compiler.frontend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.codedev.antro.compiler.frontend.ast.ExpressionSubTreePrinter;
import com.codedev.antro.compiler.frontend.ast.contracts.concerns.ParseException;
import com.codedev.antro.compiler.frontend.ast.rules.Program;
import com.codedev.antro.compiler.frontend.ast.rules.Switch;
import com.codedev.antro.compiler.frontend.ast.vocabulary.Expr;
import com.codedev.antro.compiler.frontend.lexer.LexemeQueue;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

class ParserTest {

    private Parser parserFor(String source) {
        LexemeQueue queue = new LexemeQueue(source.length() + 1);
        new Tokenizer(source, queue).FATAL_tokenize();
        return new Parser(queue);
    }

    private String group(String source) {
        return new ExpressionSubTreePrinter().print(parserFor(source).parseExpression());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '~', quoteCharacter = '`', value = {
        "1 + 2 * 3          ~ (+ 1 (* 2 3))",
        "1 - 2 - 3          ~ (- (- 1 2) 3)",
        "a = b = 1          ~ (= a (= b 1))",
        "x += 1 << 2        ~ (+= x (<< 1 2))",
        "a || b && !c       ~ (|| a (&& b (! c)))",
        "x == null          ~ (== x null)",
        "-x * 2             ~ (* (- x) 2)",
        "error:context:cause ~ error:context:cause",
        "a[0]:b             ~ a[0]:b",
        "c ? a : b          ~ (? c a b)",
        "c?a:b              ~ (? c a b)",
        "c ? x:y : z        ~ (? c x:y z)",
        "c ? a : b:d        ~ (? c a b:d)",
        "i++                ~ (postfix++ i)",
        "S[a = 1]           ~ S[a=1]",
        "call: f()          ~ (call f)",
        "call: x::push(1, 2) ~ (call x::push 1 2)"
    })
    void groupsExpressions(String source, String expected) {
        assertEquals(expected, group(source));
    }

    @Test
    void tellsACaseLabelFromAFieldAccess() {
        Program program = parserFor(
            "begin: (void) switch (x) { case A: y = 1; break; case A:B: y = 2; break; } end;"
        ).parseProgram();
        Switch statement = (Switch) program.getMainBlock().getBody().getStatements().get(0);
        ExpressionSubTreePrinter printer = new ExpressionSubTreePrinter();

        String plainLabel = "A", fieldLabel = "A:B";
        assertEquals(plainLabel, printer.print(statement.getCaseBranches().get(0).labels().get(0)));
        assertEquals(fieldLabel, printer.print(statement.getCaseBranches().get(1).labels().get(0)));
    }

    @Test
    void givesEveryNodeItsOwnId() {
        Expr first = parserFor("a").parseExpression();
        Expr second = parserFor("a").parseExpression();
        assertNotEquals(first.getNodeId(), second.getNodeId());
    }

    @Test
    void reportsEverySyntaxErrorInOneRun() {
        String source = "def: f() void { var = 1; x + ; }; def: g( void { }; begin: (void) end;";
        int expected = 3;
        ParseException failure = assertThrows(ParseException.class, () -> parserFor(source).parseProgram());
        assertEquals(expected, failure.getExceptions().size());
    }

    @Test
    void rejectsCodeThatIsNestedTooDeeply() {
        String source = "(".repeat(100_000);
        assertThrows(ParseException.class, () -> parserFor(source).parseExpression());
    }
}
