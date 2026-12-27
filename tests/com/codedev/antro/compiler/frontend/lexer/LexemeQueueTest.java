package com.codedev.antro.compiler.frontend.lexer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assertions;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

class LexemeQueueTest {

    private static final int CAPACITY = 2;
    private static final Duration LIMIT = Duration.ofSeconds(10);

    private LexemeQueue queue;

    @BeforeEach
    void createQueue() {
        queue = new LexemeQueue(CAPACITY);
    }

    private Token token(int number) {
        return new Token(TokenType.IDENTIFIER, "t" + number, 1, number);
    }

    @Test
    void losesNoTokenWhenTheLexerIsFasterThanTheParser() {
        int count = 5_000;

        Assertions.assertTimeoutPreemptively(LIMIT, () -> {
            Thread lexer = new Thread(() -> {
                try {
                    for (int number = 0; number < count; number++) queue.pushNextToken(token(number));
                    queue.signalEndOfStream();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            });
            lexer.start();

            for (int number = 0; number < count; number++) {
                assertEquals(token(number), queue.pullNextToken(true));
            }
            assertTrue(queue.isAtEnd());
            lexer.join();
        });
    }

    @Test
    void looksAheadWithoutConsuming() throws InterruptedException {
        Token first = token(1), second = token(2);
        queue.pushNextToken(first);
        queue.pushNextToken(second);

        assertEquals(second, queue.peekLookAheadToken(2));
        assertEquals(first, queue.peekLookAheadToken());
        assertEquals(first, queue.pullNextToken(true));
    }

    @Test
    void givesBackAPushedBackTokenFirst() throws InterruptedException {
        Token first = token(1), second = token(2);
        queue.pushNextToken(first);
        queue.pushNextToken(second);

        queue.pushBackToken(queue.pullNextToken(true));
        assertEquals(first, queue.pullNextToken(true));
        assertEquals(second, queue.pullNextToken(true));
    }

    @Test
    void keepsReturningTheEndOfTheFile() throws InterruptedException {
        queue.signalEndOfStream();
        queue.signalEndOfStream();
        assertEquals(TokenType.EOF, queue.pullNextToken(true).getType());
        assertEquals(TokenType.EOF, queue.pullNextToken(true).getType());
    }
}
