package com.codedev.antro.compiler.frontend.lexer;

import java.util.ArrayList;
import java.util.List;
import java.util.Deque;
import java.util.ArrayDeque;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.codedev.antro.compiler.frontend.helpers.NoticeConsoleLogger;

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
     */
    public final boolean pushNextToken(Token token) throws InterruptedException {
        if (token == null) return false;

        int PUSH_MAX_ATTEMPTS = 5; // 5 x 120ms = ~600ms before giving up
        long PUSH_ATTEMPT_TIMEOUT_MS = 120;
        boolean enqueued = false;
        boolean isEOF = isEOFToken(token);

        if (isEOF) {
            /* @HINT: Must not be lost. Blocks until there is room or the thread is interrupted. */
            tokenQueue.put(token);
            enqueued = true;
        } else {
            for (int attempt = 1; attempt <= PUSH_MAX_ATTEMPTS; attempt++) {
                if (tokenQueue.offer(token, PUSH_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    enqueued = true;
                    break;
                }
                /* @HINT: Queue still full: loop and retry. */
                /* @INFO: Whenever the lexer thread is interrupted, this retry loop gets cancelled cleanly. */
            }
        }

        if (!enqueued) {
            NoticeConsoleLogger.logMessage(
                "LEXEME_QUEUE",
                "pushNextToken(...) gave up after " + PUSH_MAX_ATTEMPTS
                    + " attempts; queue full at line " + token.getLineNumber()
            );
            return enqueued;
        }

        /**
         * @HINT:
         * 
         * Update shared state only after the token is really in the queue.
         * The line number is written before the EOF flag so that a consumer who
         * sees `ALL_TOKENS_QUEUED == true` also sees the final line number.
         */
        lastSeenLineNumber = token.getLineNumber();
        if (isEOF) {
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
        if (!lookaheadStack.isEmpty()) {
            return lookaheadStack.peek();
        }
        
        // This snippet achieves the exact wait logic (4 cycles of 100ms = 400ms) efficiently:
        // `Token token = tokenQueue.poll(400, TimeUnit.MILLISECONDS);`

        /* 
            @NOTE:
            
            However, i don't want to use `tokenQueue.poll(...)` because i'm going to have to 
            re-add the token back to the queue after calling `tokenQueue.poll(...)`.

            Therefore, i'll use `tokenQueue.peek(...)` along with `Thread.sleep(...)` instead
        */

        Token token = null;
        int MAX_IDLE_WAIT_CYCLE = 4;
        int CURR_IDLE_WAIT_CYCLE = 0;

        while ((token = tokenQueue.peek()) == null) {
            Thread.sleep(100);
            if (!tokenQueue.isEmpty()) {
                continue;
            }

            if (CURR_IDLE_WAIT_CYCLE >= MAX_IDLE_WAIT_CYCLE) {
                NoticeConsoleLogger.logMessage(
                    "LEXEME_QUEUE",
                    "peekLookaheadToken(...) gave up after " + MAX_IDLE_WAIT_CYCLE
                        + " attempts; queue full at line " + lastSeenLineNumber + 1
                );
                break;
            } else if (tokenQueue.isEmpty()) {
                NoticeConsoleLogger.logMessage(
                    "LEXEME_QUEUE",
                    "peekLookaheadToken(...) queue is empty "
                );
                break;
            }
            CURR_IDLE_WAIT_CYCLE++;
        }

        return token == null ? new Token(TokenType.EOF, "\0", lastSeenLineNumber + 1, 1) : token;
    }

    /**
     * Pulls the next token out entirely. 
     * If the queue is empty, this will return EOF only after trigerring
     * a scheduling point (i.e. calling `Thread.sleep(...)`) through max cycle.
     */
    public final Token pullNextToken(boolean canIdleWait) throws InterruptedException {
        Token token;
        int MAX_IDLE_WAIT_CYCLE = 3;
        int CURR_IDLE_WAIT_CYCLE = 0;
        int PULL_ATTEMPT_TIMEOUT_MS = 150;

        if (!lookaheadStack.isEmpty()) {
            token = lookaheadStack.pop();
        } else {
            token = canIdleWait
                ? tokenQueue.take()
                : tokenQueue.poll(PULL_ATTEMPT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        }

        while (token == null && (token = peekLookAheadToken()) == null) {
            Thread.sleep(120);
            if (!tokenQueue.isEmpty()) {
                continue;
            }

            if (CURR_IDLE_WAIT_CYCLE >= MAX_IDLE_WAIT_CYCLE) {
                NoticeConsoleLogger.logMessage(
                    "LEXEME_QUEUE",
                    "pullNextToken(...) gave up after " + MAX_IDLE_WAIT_CYCLE
                        + " attempts; queue full at line " + lastSeenLineNumber + 1
                );
                break;
            } else if (tokenQueue.isEmpty()) {
                NoticeConsoleLogger.logMessage(
                    "LEXEME_QUEUE",
                    "pullNextToken(...) queue is empty "
                );
                break;
            }
            CURR_IDLE_WAIT_CYCLE++;
        }

        if (token != null) {
            tokensHistoryList.add(token.clone());

            if (tokensHistoryList.size() > 5) {
                tokensHistoryList.remove(tokensHistoryList_HeadIndex);
            }
        }

        return token == null ? new Token(TokenType.EOF, "\0", lastSeenLineNumber + 1, 1) : token;
    }

    /**
     * Overload version of `pullNextToken(boolean canIdleWait)`
     */
    public final Token pullNextToken() throws InterruptedException {
        return pullNextToken(false);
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
            if (!lookaheadStack.isEmpty() && !lookaheadStack.peek().equals(token)) {
                NoticeConsoleLogger.logMessage(
                    "LEXEME_QUEUE",
                    "pushBackToken(...) called with possible duplicate token already in queue"
                );
            }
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
