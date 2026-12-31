package com.codedev.antro.compiler.frontend;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;

import java.util.Map;

import com.codedev.antro.compiler.frontend.lexer.Token;
import com.codedev.antro.compiler.frontend.lexer.TokenType;
import com.codedev.antro.compiler.frontend.lexer.LexemeQueue;

import com.codedev.antro.compiler.frontend.ast.contracts.concerns.LexisException;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * The core logic for turning file/string bytes or contents of buffered reader
 * into a series of tokens.
 *
 * @NOTE: Every token carries the line and column of its FIRST character. The
 * parser relies on this to tell `a:b` (field access) from `case a: b` (label).
 */
public class Tokenizer {

    private static final char END = '\0';

    private final BufferedReader reader; /* @TODO: Modify this to use `NamedBufferedReader` instead in the future */
    private final LexemeQueue tokenQueue;

    private String source = "";
    private int position = 0;

    private int line;
    private int column;

    // @INFO: Where the token being scanned right now started
    private int startLine;
    private int startColumn;


    /* ============================
       Keywords List Map
    ============================ */

    private static final Map<String, TokenType> KEYWORDS = Map.ofEntries(
        Map.entry("if", TokenType.IF),
        Map.entry("else", TokenType.ELSE),
        Map.entry("elif", TokenType.ELIF),
        Map.entry("for", TokenType.FOR),
        Map.entry("while", TokenType.WHILE),
        Map.entry("do", TokenType.DO),
        Map.entry("begin", TokenType.BEGIN),
        Map.entry("end", TokenType.END),
        Map.entry("def", TokenType.DEF),
        Map.entry("var", TokenType.VAR),
        Map.entry("retn", TokenType.RETURN),
        Map.entry("continue", TokenType.CONTINUE),
        Map.entry("break", TokenType.BREAK),
        Map.entry("switch", TokenType.SWITCH),
        Map.entry("case", TokenType.CASE),
        Map.entry("default", TokenType.DEFAULT),
        Map.entry("void", TokenType.VOID),
        Map.entry("true", TokenType.BOOLEAN),
        Map.entry("false", TokenType.BOOLEAN),
        Map.entry("null", TokenType.NULL),
        Map.entry("panic_on", TokenType.PANIC_ON),
        Map.entry("eject_on", TokenType.EJECT_ON),
        Map.entry("use", TokenType.USE),
        Map.entry("call", TokenType.CALL),
        Map.entry("new", TokenType.NEW),
        Map.entry("super", TokenType.SUPER),
        Map.entry("export", TokenType.EXPORT),
        Map.entry("require", TokenType.REQUIRE),
        Map.entry("defer", TokenType.DEFER),
        Map.entry("guard", TokenType.INVARIANTS),
        Map.entry("as", TokenType.ALIASER),
        Map.entry("static", TokenType.STATIC),
        Map.entry("struct", TokenType.STRUCT),
        Map.entry("impl", TokenType.IMPLEMENTATION),
        Map.entry("pause", TokenType.PAUSE),
        Map.entry("inherits", TokenType.INHERITS),
        Map.entry("trait", TokenType.TRAIT),
        Map.entry("on", TokenType.MODIFIER),
        Map.entry("of", TokenType.TERK),
        Map.entry("in", TokenType.SINK),
        Map.entry("abstract", TokenType.QUALIFIER),
        Map.entry("package", TokenType.MODULE),
        Map.entry("yield_if_needed", TokenType.YIELD),
        Map.entry("synchronize_on", TokenType.SYNC),
        Map.entry("release_on", TokenType.RELEASE),
        Map.entry("enum", TokenType.ENUM),
        Map.entry("match", TokenType.MATCH),
        Map.entry("const", TokenType.CONST)
    );

    private static final Map<String, TokenType> BUILT_IN_TYPES = Map.ofEntries(
        Map.entry(".int", TokenType.TYPE_INT),
        Map.entry(".uint8", TokenType.TYPE_UINT),
        Map.entry(".uint16", TokenType.TYPE_UINT),
        Map.entry(".uint32", TokenType.TYPE_UINT),
        Map.entry(".uint64", TokenType.TYPE_UINT),
        Map.entry(".float", TokenType.TYPE_FLT),
        Map.entry(".double", TokenType.TYPE_DBL),
        Map.entry(".long", TokenType.TYPE_LONG),
        Map.entry(".ulong", TokenType.TYPE_ULONG),
        Map.entry(".char", TokenType.TYPE_CHAR),
        Map.entry(".byte", TokenType.TYPE_BYTE),
        Map.entry(".str", TokenType.TYPE_STR),
        Map.entry(".bool", TokenType.TYPE_BOOL),
        Map.entry(".arr", TokenType.TYPE_ARR),
        Map.entry(".nil", TokenType.TYPE_NIL),
        Map.entry(".any", TokenType.TYPE_ANY),
        Map.entry(".anyarray", TokenType.TYPE_ANYARRAY),
        Map.entry(".anynumber", TokenType.TYPE_ANYNUMBER),
        Map.entry(".anypointer", TokenType.TYPE_ANYPOINTER),
        Map.entry(".anystruct", TokenType.TYPE_ANYSTRUCT),
        Map.entry(".Err", TokenType.TYPE_ERR),
        Map.entry(".fn", TokenType.TYPE_FN),
        Map.entry(".File", TokenType.TYPE_FILE)
    );

    /**
     * Constructs a new `Tokenizer` instance from a string
     *
     * @param source
     * @param tokenQueue
     */
    public Tokenizer(String source, LexemeQueue tokenQueue) {
        this(source, tokenQueue, 1, 1);
    }

    /**
     * Constructs a new `Tokenizer` instance for a fragment of a larger source
     * (e.g. the `{...}` part of a formatted string), so that its tokens report 
     * their position in the original file.
     */
    public Tokenizer(String source, LexemeQueue tokenQueue, int line, int column) {
        this(new BufferedReader(new StringReader(source)), tokenQueue);
        this.line = line;
        this.column = column;
    }

    /**
     * Constructs  a new `Tokenizer` instance from a reader
     *
     * @param reader
     * @param tokenQueue
     */
    public Tokenizer(BufferedReader reader, LexemeQueue tokenQueue) {
        this.reader = reader;
        this.tokenQueue = tokenQueue;
        this.line = 1;
        this.column = 1;
    }


    /* ============================
       Public APIs
    ============================ */

    /**
     * This is a variant of the `UNSAFE_tokenize()` method 
     * that signals that this variant throws an unchecked 
     * exception if and when it fails and this is always 
     * guaranteed.
     *
     * @throws LexisException
     */
    public final void FATAL_tokenize () {
        /**!
            @INFO:

            The prefix 'FATAL_' signals to the API consumer
            that this method throws an unchecked exception
            and will never throw a checked exception.

            The use of 'FATAL_' is a custom convention and is
            standardized throughout this compiler project.

            It also makes a judgement based on the assumption
            that the API consumer will not try to recover from
            the unchecked exception by catching and unwrapping
            said unchecked exception and then inspecting it.
        */
        try {
            UNSAFE_tokenize();
        } catch (Exception err) {
            throw new LexisException(
                "lexical scan of source failed; " + err.getMessage(), 
                err
            );
        }
    }

    /**
     * Executes the lexing process until it succeeds or fails.
     *
     * @throws Exception
     */
    public final void UNSAFE_tokenize () throws Exception {
        /**!
            @INFO:

            The prefix 'UNSAFE_' signals to the API consumer
            that this method throws a checked exception and
            will never throw an unchecked exception.

            The use of 'UNSAFE_' is a custom convention and is
            standardized throughout this compiler project.

            This API makes a judgement that the API consumer
            will/may need to recover from this error and so
            therefore will catch and then wrap or inspect the 
            exception and/or other exceptions chained to it.
        */
        Exception primaryException = null;

        try {
            source = readAll();

            while (!isAtEnd()) {
                if (Thread.currentThread().isInterrupted()) {
                    error("lexer shutting down; reason: queue may be stuck or parser has been halted by an error");
                }
                scanNextToken();
            }
        } catch (Exception ex) {
            primaryException = ex;
            throw ex;
        } finally {
            /* @HINT: Whether or not an error is thrown; the parser needs an `EOF` token to halt */
            try {
                tokenQueue.pushNextToken(new Token(TokenType.EOF, String.valueOf(END), line, column));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                if (primaryException != null) {
                    primaryException.addSuppressed(ex);
                }
            }
        }
    }

    /**
     * Turn the escape sequences in the raw text of a string into 
     * the characters they stand for.
     *
     * @throws IllegalArgumentException
     */
    public static String unescape (String raw) {
        StringBuilder text = new StringBuilder(raw.length());

        for (int index = 0; index < raw.length(); index++) {
            char c = raw.charAt(index);
            if (c != '\\' || index + 1 >= raw.length()) {
                text.append(c);
                continue;
            }

            char escaped = raw.charAt(++index);
            switch (escaped) {
                case 'n' -> text.append('\n');
                case 't' -> text.append('\t');
                case 'r' -> text.append('\r');
                case 'b' -> text.append('\b');
                case 'f' -> text.append('\f');
                case '0' -> text.append('\0');
                case '\\', '"', '\'', '{', '}' -> text.append(escaped);
                case 'u' -> {
                    if (index + 4 >= raw.length()) {
                        throw new IllegalArgumentException("Invalid Unicode escape sequence");
                    }
                    try {
                        text.append((char) Integer.parseInt(raw.substring(index + 1, index + 5), 16));
                    } catch (NumberFormatException ex) {
                        throw new IllegalArgumentException("Invalid Unicode escape sequence");
                    }
                    index += 4;
                }
                default -> throw new IllegalArgumentException("Unknown escape sequence: '\\" + escaped + "'");
            }
        }
        return text.toString();
    }


    /* ============================
       Core scanning
    ============================ */

    private String readAll() throws IOException {
        StringBuilder text = new StringBuilder();
        char[] chunk = new char[4096];
        int count;
        while ((count = reader.read(chunk)) != -1) {
            text.append(chunk, 0, count);
        }
        return text.toString();
    }

    /**
     * Scan the next token (or skip the next whitespace/comment) 
     * from the source text.
     *
     * @throws Exception
     */
    private void scanNextToken() throws Exception {
        startLine = line;
        startColumn = column;

        char c = advance();

        if (isWhitespace(c)) return;

        /* @HINT: Scan for comments: `#` runs to the end of the line, `/*` to its closing pair */
        if (c == '#') {
            while (!isAtEnd() && peek() != '\n') advance();
            return;
        }

        if (c == '/' && match('*')) {
            while (!(peek() == '*' && peek(1) == '/')) {
                if (isAtEnd()) errorAtStart("Unterminated comment found at EOF");
                advance();
            }
            advance();
            advance();
            return;
        }

        /* @HINT: Scan for string literal */
        if (c == '"' || c == '\'') {
            readString(c, false);
            return;
        }

        /* @HINT: Scan for formatted string literal */
        if (c == 'f' && (peek() == '"' || peek() == '\'')) {
            readString(advance(), true);
            return;
        }

        /**
         * @NOTE: A leading `-` is never part of a number. It used to be, which
         * turned `x -1` into two values with no operator between them.
         */
        if (isDigit(c) || (c == '.' && isDigit(peek()))) {
            readNumber(c);
            return;
        }

        /* @HINT: Scan for identifiers / keywords */
        if (isIdentifierStart(c)) {
            readIdentifier();
            return;
        }

        /* @HINT: Scan for type annotations (e.g. `.int`, `.uint8`, `.ShipState`) */
        if (c == '.' && isIdentifierStart(peek())) {
            readType();
            return;
        }

        /* @HINT: Scan for operators, punctuations and other vocabulary; the longest match wins */
        switch (c) {
            case '+' -> emit(match('+') ? TokenType.INCREMENT : match('=') ? TokenType.PLUS_ASSIGN : TokenType.PLUS);
            case '-' -> {
                if (match('>')) {
                    emit(match('>') ? TokenType.DOUBLE_ARROW : TokenType.ARROW);
                } else {
                    emit(match('-') ? TokenType.DECREMENT : match('=') ? TokenType.MINUS_ASSIGN : TokenType.MINUS);
                }
            }
            case '*' -> emit(match('=') ? TokenType.STAR_ASSIGN : TokenType.STAR);
            case '/' -> emit(match('=') ? TokenType.SLASH_ASSIGN : TokenType.SLASH);
            case '%' -> emit(match('=') ? TokenType.MOD_ASSIGN : match('%') ? TokenType.ANNOTATION : TokenType.MODULO);
            case '&' -> emit(match('&') ? TokenType.LOGICAL_AND : TokenType.BIT_AND);
            case '|' -> emit(match('|') ? TokenType.LOGICAL_OR : match('>') ? TokenType.CONS : TokenType.BIT_OR);
            case '<' -> emit(match('<') ? TokenType.SHIFT_LEFT : match('=') ? TokenType.LESS_EQUAL : TokenType.LESS);
            case '>' -> emit(match('>') ? TokenType.SHIFT_RIGHT : match('=') ? TokenType.GREATER_EQUAL : TokenType.GREATER);
            case '!' -> {
                if (match('=')) {
                    emit(match('=') ? TokenType.STRICT_NOT_EQUAL : TokenType.NOT_EQUAL);
                } else {
                    emit(TokenType.LOGICAL_NOT);
                }
            }
            case '=' -> {
                if (match('=')) {
                    emit(match('=') ? TokenType.STRICT_EQUAL : TokenType.EQUAL);
                } else {
                    emit(match('>') ? TokenType.DIRECTED : TokenType.ASSIGN);
                }
            }
            case '.' -> {
                if (match('.')) {
                    emit(match('.') ? TokenType.REST : TokenType.RANGE);
                } else {
                    emit(TokenType.DOT);
                }
            }
            case ':' -> emit(match(':') ? TokenType.JOINER : TokenType.COLON);
            case '(' -> emit(TokenType.LPAREN);
            case ')' -> emit(TokenType.RPAREN);
            case '{' -> emit(TokenType.LBRACE);
            case '}' -> emit(TokenType.RBRACE);
            case '[' -> emit(TokenType.LBRACKET);
            case ']' -> emit(TokenType.RBRACKET);
            case ',' -> emit(TokenType.COMMA);
            case ';' -> emit(TokenType.SEMICOLON);
            case '?' -> emit(TokenType.QUESTION);
            case '@' -> emit(TokenType.AT);

            default -> errorAtStart("Unexpected character found: '" + c + "'");
        }
    }

    /* ============================
       Lexical Collection
    ============================ */

    /**
     * Collect a keyword or identifier.
     *
     * @throws Exception
     */
    private void readIdentifier() throws Exception {
        int start = position - 1;
        while (isIdentifierPart(peek())) advance();

        String text = source.substring(start, position);

        /* @HINT: `self&` is a single token, while `self & x` stays a bitwise expression */
        if (text.equals("self") && peek() == '&' && peek(1) != '&') {
            advance();
            emit(TokenType.SELF, "self&");
            return;
        }

        emit(KEYWORDS.getOrDefault(text, TokenType.IDENTIFIER), text);
    }

    /**
     * Collect a type annotation. 
     *
     * @NOTE: The whole word is read before it is looked up, so `.anynumber`
     * is never split into `.any` and `number`.
     *
     * @throws Exception
     */
    private void readType() throws Exception {
        int start = position - 1;
        while (isIdentifierPart(peek())) advance();

        String text = source.substring(start, position);
        emit(BUILT_IN_TYPES.getOrDefault(text, TokenType.TYPE_CUSTOM), text);
    }

    /**
     * Collect a number literal.
     *
     * @param first
     *
     * @throws Exception
     */
    private void readNumber(char first) throws Exception {
        int start = position - 1;

        if (first == '0' && (peek() == 'x' || peek() == 'X')) {
            advance();
            if (!isHexDigit(peek())) errorAtStart("Expected a hexadecimal digit after `0x`");
            while (isHexDigit(peek())) advance();
            endNumber();
            emit(TokenType.INT_LITERAL, source.substring(start, position));
            return;
        }

        boolean hasDecimal = first == '.';
        while (isDigit(peek())) advance();

        /* @HINT: The digit check keeps the range `0..8` from being read as the float `0.` */
        if (!hasDecimal && peek() == '.' && isDigit(peek(1))) {
            hasDecimal = true;
            advance();
            while (isDigit(peek())) advance();
        }

        /* @HINT: An exponent needs its `e`: `1.5-3` is a subtraction and `1.5e-3` is one number */
        boolean hasExponent = false;
        if (peek() == 'e' || peek() == 'E') {
            boolean signed = peek(1) == '-' || peek(1) == '+';
            if (isDigit(peek(signed ? 2 : 1))) {
                hasExponent = true;
                advance();
                if (signed) advance();
                while (isDigit(peek())) advance();
            }
        }

        endNumber();
        emit(
            hasDecimal || hasExponent ? TokenType.DOUBLE_LITERAL : TokenType.INT_LITERAL,
            source.substring(start, position)
        );
    }

    private void endNumber() throws Exception {
        if (isIdentifierPart(peek())) {
            errorAtStart("Unexpected character found: '" + peek() + "' inside a number");
        }
    }

    /**
     * Collect a string literal. The text of a formatted string is
     * forwarded raw, because the parser still has to find its `{...}` parts.
     *
     * @param quote
     * @param formatted
     *
     * @throws Exception
     */
    private void readString(char quote, boolean formatted) throws Exception {
        int start = position;

        while (peek() != quote) {
            if (isAtEnd()) errorAtStart("Unterminated string literal found");
            if (advance() == '\\' && !isAtEnd()) advance();
        }

        String text = source.substring(start, position);
        advance();

        if (formatted) {
            emit(TokenType.FORMATTED_STRING, text);
            return;
        }

        try {
            emit(TokenType.STRING, unescape(text));
        } catch (IllegalArgumentException ex) {
            errorAtStart(ex.getMessage());
        }
    }

    /* ============================
       Low-level helpers
    ============================ */

    private boolean isAtEnd() {
        return position >= source.length();
    }

    private char advance() {
        char c = source.charAt(position++);
        if (c == '\n') {
            line++;
            column = 1;
        } else {
            column++;
        }
        return c;
    }

    private char peek() {
        return peek(0);
    }

    /**
     * Peek at the character `distance` places after the next one.
     */
    private char peek(int distance) {
        return position + distance < source.length() ? source.charAt(position + distance) : END;
    }

    /**
     * Match and consume the character only when it is expected.
     */
    private boolean match(char expected) {
        if (isAtEnd() || peek() != expected) return false;
        advance();
        return true;
    }

    /**
     * Forward an operator or punctuation token, whose image is
     * everything read since the token started.
     */
    private void emit(TokenType type) throws Exception {
        int length = column - startColumn;
        emit(type, source.substring(position - length, position));
    }

    private void emit(TokenType type, String image) throws Exception {
        if (!tokenQueue.pushNextToken(new Token(type, image, startLine, startColumn))) {
            /* @HINT: Token was not queued; so, hard fail! */
            errorAtStart("Unexpected issue with queuing token: '" + image + "'");
        }
    }

    private boolean isWhitespace (char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '\f' || c == '\b' || c == '\uFEFF';
    }

    private boolean isDigit (char c) {
        return c >= '0' && c <= '9';
    }

    private boolean isHexDigit (char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private boolean isIdentifierStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '$' || c == '_';
    }

    private boolean isIdentifierPart(char c) {
        return isIdentifierStart(c) || isDigit(c);
    }

    /**
     * Raise a checked exception at the current position.
     */
    private void error(String message) throws Exception {
        throw new Exception("[line: " + line + ", column: " + column + "]; " + message);
    }

    /**
     * Raise a checked exception at the start of the current token.
     */
    private void errorAtStart(String message) throws Exception {
        throw new Exception("[line: " + startLine + ", column: " + startColumn + "]; " + message);
    }
}
