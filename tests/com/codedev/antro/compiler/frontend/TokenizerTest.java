package com.codedev.antro.compiler.frontend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.codedev.antro.compiler.frontend.ast.contracts.concerns.LexisException;
import com.codedev.antro.compiler.frontend.lexer.LexemeQueue;
import com.codedev.antro.compiler.frontend.lexer.Token;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

class TokenizerTest {

    private List<Token> tokenize(String source) throws InterruptedException {
        LexemeQueue queue = new LexemeQueue(source.length() + 1);
        new Tokenizer(source, queue).FATAL_tokenize();

        List<Token> tokens = new ArrayList<>();
        while (!queue.isAtEnd()) tokens.add(queue.pullNextToken(true));
        return tokens;
    }

    private String describe(String source) throws InterruptedException {
        List<String> parts = new ArrayList<>();
        for (Token token : tokenize(source)) parts.add(token.getType() + ":" + token.getImage());
        return String.join(" ", parts);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', value = {
        "10.5      | DOUBLE_LITERAL:10.5",
        "1.5-3     | DOUBLE_LITERAL:1.5 MINUS:- INT_LITERAL:3",
        "1.5e-3    | DOUBLE_LITERAL:1.5e-3",
        "0xFF      | INT_LITERAL:0xFF",
        "x -1      | IDENTIFIER:x MINUS:- INT_LITERAL:1",
        "0..8      | INT_LITERAL:0 RANGE:.. INT_LITERAL:8",
        "'a < b > c' | STRING:a < b > c",
        ".anynumber | TYPE_ANYNUMBER:.anynumber",
        ".any      | TYPE_ANY:.any",
        ".string   | TYPE_CUSTOM:.string",
        "&.Node    | BIT_AND:& TYPE_CUSTOM:.Node",
        "->> -> -- | DOUBLE_ARROW:->> ARROW:-> DECREMENT:--",
        "self&:walk | SELF:self& COLON:: IDENTIFIER:walk",
        "self&&x   | IDENTIFIER:self LOGICAL_AND:&& IDENTIFIER:x",
        "yield_if_needed yield | YIELD:yield_if_needed IDENTIFIER:yield",
        "a !== b   | IDENTIFIER:a STRICT_NOT_EQUAL:!== IDENTIFIER:b",
        "/* x */ y | IDENTIFIER:y"
    })
    void readsTheLongestToken(String source, String expected) throws InterruptedException {
        assertEquals(expected, describe(source));
    }

    @Test
    void endsAHashCommentAtTheEndOfTheLine() throws InterruptedException {
        String source = "a # one # two\nb";
        String expected = "IDENTIFIER:a IDENTIFIER:b";
        assertEquals(expected, describe(source));
    }

    @Test
    void reportsWhereATokenStarts() throws InterruptedException {
        Token second = tokenize("one\n  two").get(1);
        int line = 2, column = 3;
        assertEquals(line, second.getLineNumber());
        assertEquals(column, second.getColumnNumber());
    }

    @Test
    void turnsEscapesIntoCharacters() {
        String expected = "a\n\"\u00e9";
        assertEquals(expected, Tokenizer.unescape("a\\n\\\"\\u00e9"));
    }

    @Test
    void failsOnAnUnterminatedString() {
        String reason = "Unterminated string literal found";
        LexisException failure = assertThrows(LexisException.class, () -> tokenize("var x = 'abc"));
        assertTrue(failure.getMessage().contains(reason));
    }
}
