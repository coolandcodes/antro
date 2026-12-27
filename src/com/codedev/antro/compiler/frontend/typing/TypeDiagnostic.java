package com.codedev.antro.compiler.frontend.typing;

import java.util.List;

import com.codedev.antro.compiler.frontend.lexer.Token;

/*
 * Antro Compiler Project
 * https://www.coolcodes.io/antro
 * Copyright (c) 2014-2027 Ifeora Okechukwu
 * Licensed under the MIT license. See 'LICENSE' for details.
 */

/**
 * One problem found in the source, and where it is.
 */
public final class TypeDiagnostic {

    public enum Severity {
        ERROR,
        WARNING
    }

    private final Severity severity;
    private final String fileName;
    private final Token token;
    private final String message;
    private final String help;

    public TypeDiagnostic(Severity severity, String fileName, Token token, String message, String help) {
        this.severity = severity;
        this.fileName = fileName;
        this.token = token;
        this.message = message;
        this.help = help;
    }

    public Severity getSeverity() {
        return severity;
    }

    public int getLine() {
        return token.getLineNumber();
    }

    public int getColumn() {
        return token.getColumnNumber();
    }

    public String getFileName() {
        return fileName;
    }

    public String getMessage() {
        return message;
    }

    /** How to fix the problem. Can be null. */
    public String getHelp() {
        return help;
    }

    /**
     * Format the problem together with the line of code that it is about.
     *
     * @param sourceLines the lines of the file, without line ends.
     */
    public String render(List<String> sourceLines) {
        String margin = " ".repeat(String.valueOf(getLine()).length());
        StringBuilder text = new StringBuilder()
            .append(severity.name().toLowerCase()).append(": ").append(message).append('\n')
            .append(margin).append(" --> ").append(fileName).append(':').append(getLine()).append(':').append(getColumn()).append('\n');

        if (getLine() >= 1 && getLine() <= sourceLines.size()) {
            String line = sourceLines.get(getLine() - 1).stripTrailing();
            int start = Math.min(getColumn() - 1, line.length());
            int length = Math.max(1, Math.min(token.getImage().length(), line.length() - start));

            /* @HINT: Keep the tabs of the line, so that the marker lines up on any tab size */
            StringBuilder indent = new StringBuilder();
            for (int index = 0; index < start; index++) {
                indent.append(line.charAt(index) == '\t' ? '\t' : ' ');
            }

            text.append(margin).append("  |\n")
                .append(getLine()).append("  | ").append(line).append('\n')
                .append(margin).append("  | ").append(indent).append("^".repeat(length)).append('\n');
        }

        if (help != null) {
            text.append(margin).append("  = help: ").append(help).append('\n');
        }
        return text.toString();
    }

    @Override
    public String toString() {
        return severity + " at " + fileName + ":" + getLine() + ":" + getColumn() + " - " + message;
    }
}
