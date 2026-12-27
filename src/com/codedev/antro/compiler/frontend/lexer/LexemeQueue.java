package com.codedev.antro.compiler.frontend.lexer;

import java.util.ArrayList;
import java.util.List;
import java.util.Deque;
import java.util.ArrayDeque;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * An idle-wait blocking queue that coordinates the transfer of tokens
 * from a producer (i.e. Tokenizer) to a consumer (i.e. Parser) in a 
 * thread-safe way while dealing with back-pressure and synchronization.
 */
public class LexemeQueue {
    private volatile boolean ALL_TOKENS_QUEUED;
    // Stores a history of the last 5 tokens processed (optional diagnostic use)
    private final List<Token> tokensHistoryList;
    // The thread-safe conduit between `Tokenizer` and `Parser`
    private final LinkedBlockingQueue<Token> tokenQueue;
    // Used to handle the "pushBack" logic specifically
    private final Deque<Token> lookaheadStack = new ArrayDeque<>();
    // The head index of the history of the last 5 tokens processed
    private final int tokensHistoryList_HeadIndex = 0;

    // How long a non-waiting pull is prepared to wait for the lexer
    private static final long PULL_ATTEMPT_TIMEOUT_MS = 150;

    private volatile int lastSeenLineNumber = 0;

    // @INFO: Default constructor (Arity = 0)
    public LexemeQueue() {
        // pass default value of 15 inline
        this(15);
    }

    // @INFO: Single-argument constructor (Arity = 1)
    public LexemeQueue(int queueCapacity) {
        this.tokensHistoryList = new ArrayList<>();
        this.tokenQueue = new LinkedBlockingQueue<>(queueCapacity);
        this.ALL_TOKENS_QUEUED = false;
    }

    /**
     * Called by the lexer thread after all said and done; guarantees the parser sees EOF.
    */
    public final void signalEndOfStream() throws InterruptedException {
        if (!ALL_TOKENS_QUEUED) {
            tokenQueue.put(new Token(TokenType.EOF, "\0", lastSeenLineNumber + 1, 1));
            ALL_TOKENS_QUEUED = true;
        }
    }

    /**
     * Adds a token to the end of the queue. 
     * Called by the Tokenizer (thread).
     *
     * @NOTE: A full queue is normal back-pressure (the parser is simply busy), 
     * so this waits for room instead of giving up and losing the token. The 
     * wait ends when the thread is interrupted.
     */
    public final boolean pushNextToken(Token token) throws InterruptedException {
        if (token == null || ALL_TOKENS_QUEUED) return false;

        tokenQueue.put(token);

        /**
         * @HINT:
         * 
         * Update shared state only after the token is really in the queue.
         * The line number is written before the EOF flag so that a consumer who
         * sees `ALL_TOKENS_QUEUED == true` also sees the final line number.
         */
        lastSeenLineNumber = token.getLineNumber();
        if (isEOFToken(token)) {
            ALL_TOKENS_QUEUED = true;
        }
        return true;
    }

    /**
     * Checks if there are tokens available in either the 
     * push-back buffer or the main queue.
     */
    public final boolean hasMoreTokens() {
        return !lookaheadStack.isEmpty() || !tokenQueue.isEmpty() || !ALL_TOKENS_QUEUED;
    }

    /**
     * Retrieves the next token without removing it.
     */
    public final Token peekLookAheadToken() throws InterruptedException {
        return peekLookAheadToken(1);
    }

    /**
     * Retrieves the token `distance` places ahead without removing it
     * (1 = the next token, 2 = the additional lookahead token, ...).
     */
    public final Token peekLookAheadToken(int distance) throws InterruptedException {
        while (lookaheadStack.size() < distance) {
            Token last = lookaheadStack.peekLast();
            if (last != null && isEOFToken(last)) {
                return last;
            }
            lookaheadStack.addLast(takeFromLexer());
        }

        int position = 1;
        for (Token token : lookaheadStack) {
            if (position++ == distance) return token;
        }
        return endOfFileToken();
    }

    /**
     * Pulls the next token out entirely. The `EOF` token is never used up:
     * once it is reached every later call returns `EOF` again.
     *
     * @param canIdleWait when `false`, returns `EOF` instead of waiting if
     * nothing is queued within a short grace period.
     */
    public final Token pullNextToken(boolean canIdleWait) throws InterruptedException {
        Token token = lookaheadStack.pollFirst();

        if (token == null) {
            token = canIdleWait
                ? takeFromLexer()
                : tokenQueue.poll(PULL_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        }

        if (token == null) {
            return endOfFileToken();
        }

        if (isEOFToken(token)) {
            lookaheadStack.addFirst(token);
        }

        tokensHistoryList.add(token.clone());
        if (tokensHistoryList.size() > 5) {
            tokensHistoryList.remove(tokensHistoryList_HeadIndex);
        }
        return token;
    }

    /**
     * Overload version of `pullNextToken(boolean canIdleWait)`
     */
    public final Token pullNextToken() throws InterruptedException {
        return pullNextToken(false);
    }

    /**
     * Wait for the lexer thread to hand over a token.
     */
    private Token takeFromLexer() throws InterruptedException {
        if (ALL_TOKENS_QUEUED && tokenQueue.isEmpty()) {
            return endOfFileToken();
        }
        return tokenQueue.take();
    }

    private Token endOfFileToken() {
        return new Token(TokenType.EOF, "\0", lastSeenLineNumber + 1, 1);
    }

    /**
     * Check if the last token is about to be consumed by the
     * consumer (i.e. Parser)
     */
    public final boolean isAtEnd() throws InterruptedException {
        return peekLookAheadToken().getType() == TokenType.EOF;
    }

    /**
     * Check if the end of token transfer into the queue has 
     * been reached.
     */
    public final boolean isEOFToken(Token token) {
        if (token == null) return true; /* @HINT: Might be hiding a bug; investigate later */
        return token.getType() == TokenType.EOF;
    }

    /**
     * Check if the token queue is full.
     */
    public final boolean isAtCapacity () {
        int currentSize = tokenQueue.size();
        int totalCapacity = currentSize + tokenQueue.remainingCapacity();
        return currentSize == totalCapacity;
    }

    /**
     * Retrieve the last seen line number from the recently 
     * queued token.
     */
    public final int getLastSeenLineNumber () {
        return lastSeenLineNumber;
    }

    /**
     * Pushes a token back to the front of the queue.
     * Useful when `Parser` needs to "un-read" a token.
     */
    public final int pushBackToken(Token token) {
        if (token != null) {
            lookaheadStack.push(token);
        }
        return lookaheadStack.size() + tokenQueue.size();
    }
}

/*

// Shared instance
LexemeQueue sharedQueue = new LexemeQueue();

// Thread 1: Tokenizer
new Thread(() -> {
    while(sourceAvailable) {
        Token t = emitToken();
        sharedQueue.pushNextToken(t);
    }
}).start();

// Thread 2: Parser
new Thread(() -> {
    while(sharedQueue.hasMoreTokens()) {
        Token t = sharedQueue.pullNextToken();
        // parse logic...
    }
}).start();

 */
