package org.lazulite.lzgraph;

import java.util.ArrayList;
import java.util.List;

final class CypherLexer {
    enum Type {
        IDENT, STRING, NUMBER, LPAREN, RPAREN,
        LBRACKET, RBRACKET, LBRACE, RBRACE,
        COLON, COMMA, DOT, DASH, ARROW, LT, GT,
        LE, GE, EQ, NE,
        STAR, PLUS, SLASH, PERCENT, SEMICOLON, EOF
    }

    record Token(Type type, String text, Object value) {
        boolean isKeyword(String keyword) {
            return type == Type.IDENT && text.equalsIgnoreCase(keyword);
        }
    }

    private final String input;
    private int position;

    CypherLexer(String input) {
        this.input = input;
    }

    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException(message + " in " + input + " at " + position);
    }

    private boolean peek(char c) {
        return position < input.length() && input.charAt(position) == c;
    }

    private void skipWhitespaceAndComment() {
        while (position < input.length()) {
            char c = input.charAt(position);
            if (Character.isWhitespace(c)) {
                position++;
            } else if (c == '/' && position + 1 < input.length() && input.charAt(position + 1) == '/') {
                position += 2;
                while (position < input.length() && input.charAt(position) != '\n') {
                    position++;
                }
            } else {
                return;
            }
        }
    }

    private Token string(char quote) {
        position++;
        StringBuilder sb = new StringBuilder();
        while (position < input.length()) {
            char c = input.charAt(position++);
            if (c == quote) {
                return new Token(Type.STRING, sb.toString(), sb.toString());
            }
            if (c == '\\' && position < input.length()) {
                char escaped = input.charAt(position++);
                sb.append(switch (escaped) {
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    case 't' -> '\t';
                    default -> escaped;
                });
            } else {
                sb.append(c);
            }
        }
        throw error("string not terminated");
    }

    private Token number() {
        int start = position;
        boolean decimal = false;
        while (position < input.length()) {
            char c = input.charAt(position);
            if (Character.isDigit(c)) {
                position++;
            } else if (c == '.' && !decimal && position + 1 < input.length()
                    && Character.isDigit(input.charAt(position + 1))) {
                decimal = true;
                position++;
            } else if ((c == 'e' || c == 'E') && position + 1 < input.length()
                    && (Character.isDigit(input.charAt(position + 1))
                    || ((input.charAt(position + 1) == '-' || input.charAt(position + 1) == '+')
                    && position + 2 < input.length() && Character.isDigit(input.charAt(position + 2))))) {
                decimal = true;
                position++;
                if (input.charAt(position) == '-' || input.charAt(position) == '+') {
                    position++;
                }
            } else {
                break;
            }
        }
        String text = input.substring(start, position);
        Object value = decimal ? (Object) Double.parseDouble(text) : (Object) Long.parseLong(text);
        return new Token(Type.NUMBER, text, value);
    }

    private Token identifier() {
        int start = position;
        if (input.charAt(position) == '`') {
            position++;
            StringBuilder sb = new StringBuilder();
            while (position < input.length() && input.charAt(position) != '`') {
                sb.append(input.charAt(position++));
            }
            if (position >= input.length()) {
                throw error("backtick identifier not terminated");
            }
            position++;
            return new Token(Type.IDENT,  sb.toString(), null);
        }
        while (position < input.length()) {
            char c = input.charAt(position);
            if (Character.isLetterOrDigit(c) || c == '_') {
                position++;
            } else {
                break;
            }
        }
        String text = input.substring(start, position);
        return new Token(Type.IDENT, text, null);
    }

    private Token next() {
        skipWhitespaceAndComment();
        if (position >= input.length()) {
            return new Token(Type.EOF, "<eof>", null);
        }
        char c = input.charAt(position);
        if (Character.isLetter(c) || c == '_' || c == '`') {
            return identifier();
        }
        if (Character.isDigit(c) || (c == '.' && position + 1 < input.length()
                && Character.isDigit(input.charAt(position + 1)))) {
            return number();
        }
        if (c == '\'' || c == '"') {
            return string(c);
        }
        position++;
        return switch (c) {
            case '(' -> new Token(Type.LPAREN, "(", null);
            case ')' -> new Token(Type.RPAREN, ")", null);
            case '[' -> new Token(Type.LBRACKET, "[", null);
            case ']' -> new Token(Type.RBRACKET, "]", null);
            case '{' -> new Token(Type.LBRACE, "{", null);
            case '}' -> new Token(Type.RBRACE, "}", null);
            case ':' -> new Token(Type.COLON, ":", null);
            case ',' -> new Token(Type.COMMA, ",", null);
            case ';' -> new Token(Type.SEMICOLON, ";", null);
            case '.' -> new Token(Type.DOT, ".", null);
            case '+' -> new Token(Type.PLUS, "+", null);
            case '*' -> new Token(Type.STAR, "*", null);
            case '/' -> new Token(Type.SLASH, "/", null);
            case '%' -> new Token(Type.PERCENT, "%", null);
            case '=' -> new Token(Type.EQ, "=", null);
            case '-' -> {
                if (peek('>')) {
                    position++;
                    yield new Token(Type.ARROW, "->", null);
                }
                yield new Token(Type.DASH, "-", null);
            }
            case '<' -> {
                if (peek('=')) {
                    position++;
                    yield new Token(Type.LE, "<=", null);
                }
                if (peek('>')) {
                    position++;
                    yield new Token(Type.NE, "<>", null);
                }
                if (peek('-')) {
                    position++;
                    yield new Token(Type.LT, "<-", null);
                }
                yield new Token(Type.LT, "<", null);
            }
            case '>' -> {
                if (peek('=')) {
                    position++;
                    yield new Token(Type.GE, ">=", null);
                }
                yield new Token(Type.GT, ">", null);
            }
            case '!' -> {
                if (peek('=')) {
                    position++;
                    yield new Token(Type.NE, "!=", null);
                }
                throw error("unexpected '!'");
            }
            default -> throw error("unexpected character " + c);
        };
    }

    List<Token> tokenize() {
        List<Token> tokens = new ArrayList<>();
        while (true) {
            Token token = next();
            tokens.add(token);
            if (token.type == Type.EOF) {
                return tokens;
            }
        }
    }
}