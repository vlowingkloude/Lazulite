package org.lazulite.lzgraph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.lazulite.lzgraph.CypherAst.*;
import org.lazulite.lzgraph.CypherLexer.*;

final class CypherParser {
    private final List<Token> tokens;
    private int index;

    CypherParser(String cypher) {
        this.tokens = new CypherLexer(cypher).tokenize();
    }

    private IllegalArgumentException error(String message) {
        return new IllegalArgumentException(message + " in " + tokens.stream().map(Token::text)
                .reduce((a, b) -> a + " " + b).orElse(""));
    }

    private Token advance() {
        return tokens.get(index++);
    }

    private Token current() {
        return tokens.get(index);
    }

    private Token expect(Type type) {
        Token token = current();
        if (token.type() != type) {
            throw error("Expected " + type + " but got " + token.type());
        }
        return advance();
    }

    private boolean check(Type type) {
        return current().type() == type;
    }

    private boolean checkAndAdvance(Type type) {
        if (check(type)) {
            index++;
            return true;
        }
        return false;
    }

    private boolean matchKeywordAndAdvance(String s) {
        if (check(Type.IDENT) && current().isKeyword(s)) {
            index++;
            return true;
        }
        return false;
    }

    private void expectKeyword(String keyword) {
        if (!matchKeywordAndAdvance(keyword)) {
            throw error("Expected keyword " + keyword + " but got " + current().text());
        }
    }

    private Expr parsePostfix() {
        Expr expression = parsePrimary();
        while (checkAndAdvance(Type.DOT)) {
            expression = new Property(expression, expect(Type.IDENT).text());
        }
        return expression;
    }

    private Expr parseUnary() {
        if (checkAndAdvance(Type.DASH)) {
            return new Unary("-", parseUnary());
        }
        if (checkAndAdvance(Type.PLUS)) {
            return parseUnary();
        }
        return parsePostfix();
    }

    private Expr parseMultiplicative() {
        Expr left = parseUnary();
        while (true) {
            if (checkAndAdvance(Type.STAR)) {
                left = new Binary("*", left, parseUnary());
            } else if (checkAndAdvance(Type.SLASH)) {
                left = new Binary("/", left, parseUnary());
            } else if (checkAndAdvance(Type.PERCENT)) {
                left = new Binary("%", left, parseUnary());
            } else {
                return left;
            }
        }
    }

    private Expr parseAdditive() {
        Expr left = parseMultiplicative();
        while (true) {
            if (checkAndAdvance(Type.PLUS)) {
                left = new Binary("+", left, parseMultiplicative());
            } else if (checkAndAdvance(Type.DASH)) {
                left = new Binary("-", left, parseMultiplicative());
            } else {
                return left;
            }
        }
    }

    private Expr parseComparison() {
        Expr left = parseAdditive();
        while (true) {
            if (checkAndAdvance(Type.EQ)) {
                left = new Binary("=", left, parseAdditive());
            } else if (checkAndAdvance(Type.NE)) {
                left = new Binary("<>", left, parseAdditive());
            } else if (checkAndAdvance(Type.LT)) {
                left = new Binary("<", left, parseAdditive());
            } else if (checkAndAdvance(Type.LE)) {
                left = new Binary("<=", left, parseAdditive());
            } else if (checkAndAdvance(Type.GT)) {
                left = new Binary(">", left, parseAdditive());
            } else if (checkAndAdvance(Type.GE)) {
                left = new Binary(">=", left, parseAdditive());
            } else if (matchKeywordAndAdvance("IS")) {
                boolean not = matchKeywordAndAdvance("NOT");
                expectKeyword("NULL");
                left = new Unary(not ? "IS NOT NULL" : "IS NULL", left);
            } else if (matchKeywordAndAdvance("IN")) {
                left = new Binary("IN", left, parsePrimary());
            } else {
                return left;
            }
        }
    }

    private Expr parseNot() {
        if (matchKeywordAndAdvance("NOT")) {
            return new Unary("NOT", parseNot());
        }
        return parseComparison();
    }

    private Expr parseAnd() {
        Expr left = parseNot();
        while (matchKeywordAndAdvance("AND")) {
            left = new Binary("AND", left, parseNot());
        }
        return left;
    }

    private Expr parseOr() {
        Expr left = parseAnd();
        while (matchKeywordAndAdvance("OR")) {
            left = new Binary("OR", left, parseAnd());
        }
        return left;
    }

    private Expr parseExpression() {
        return parseOr();
    }

    private Expr parsePrimary() {
        if (check(Type.NUMBER) || check(Type.STRING)) {
            return new Literal(advance().value());
        }
        if (checkAndAdvance(Type.LPAREN)) {
            Expr expression = parseExpression();
            expect(Type.RPAREN);
            return expression;
        }
        if (checkAndAdvance(Type.STAR)) {
            return new Star();
        }
        if (checkAndAdvance(Type.LBRACKET)) {
            List<Expr> items = new ArrayList<>();
            if (!check(Type.RBRACKET)) {
                do {
                    items.add(parseExpression());
                } while (checkAndAdvance(Type.COMMA));
            }
            expect(Type.RBRACKET);
            return new ListLiteral(items);
        }
        if (check(Type.IDENT)) {
            String name = advance().text();
            String lower = name.toLowerCase(Locale.ROOT);
            switch (lower) {
                case "true" -> {
                    return new Literal(Boolean.TRUE);
                }
                case "false" -> {
                    return new Literal(Boolean.FALSE);
                }
                case "null" -> {
                    return new Literal(null);
                }
                default -> {
                    // Function call or variable.
                }
            }
            if (checkAndAdvance(Type.LPAREN)) {
                boolean distinct = matchKeywordAndAdvance("DISTINCT");
                List<Expr> arguments = new ArrayList<>();
                if (!check(Type.RPAREN)) {
                    do {
                        arguments.add(parseExpression());
                    } while (checkAndAdvance(Type.COMMA));
                }
                expect(Type.RPAREN);
                return new Function(lower, arguments, distinct);
            }
            return new Variable(name);
        }
        throw error("unknown expression " + current());
    }

    private OrderItem parseOrderItem() {
        Expr expression = parseExpression();
        boolean ascending = !matchKeywordAndAdvance("DESC") && !matchKeywordAndAdvance("DESCENDING");
        return new OrderItem(expression, ascending);
    }

    private String defaultAlias(Expr expression) {
        if (expression instanceof Property property) {
            return property.name();
        }
        if (expression instanceof Variable(String name)) {
            return name;
        }
        if (expression instanceof Function function) {
            return function.name().toLowerCase(Locale.ROOT);
        }
        if (expression instanceof Star) {
            return "*";
        }
        return "expr";
    }

    private ReturnItem parseReturnItem() {
        Expr expression = parseExpression();
        String alias = defaultAlias(expression);
        if (matchKeywordAndAdvance("AS")) {
            alias = expect(Type.IDENT).text();
        }
        return new ReturnItem(expression, alias);
    }

    private Object parseLiteralValue() {
        if (check(Type.NUMBER) || check(Type.STRING)) {
            return advance().value();
        }
        if (checkAndAdvance(Type.LBRACKET)) {
            List<Object> items = new ArrayList<>();
            if (!check(Type.RBRACKET)) {
                do {
                    items.add(parseLiteralValue());
                } while (checkAndAdvance(Type.COMMA));
            }
            expect(Type.RBRACKET);
            return items;
        }
        if (check(Type.LBRACE)) {
            return parsePropertyMap();
        }
        if (check(Type.IDENT)) {
            String text = advance().text();
            return switch (text.toLowerCase(Locale.ROOT)) {
                case "true" -> Boolean.TRUE;
                case "false" -> Boolean.FALSE;
                case "null" -> null;
                default -> text;
            };
        }
        if (check(Type.DASH)) {
            expect(Type.DASH);
            Token number = expect(Type.NUMBER);
            if (number.value() instanceof Long value) {
                return -value;
            }
            return -((Number) number.value()).doubleValue();
        }
        throw error("unknown literal");
    }

    private Map<String, Object> parsePropertyMap() {
        expect(Type.LBRACE);
        Map<String, Object> properties = new LinkedHashMap<>();
        if (checkAndAdvance(Type.RBRACE)) {
            return properties;
        }
        while (!check(Type.RBRACE)) {
            String key = expect(Type.IDENT).text();
            expect(Type.COLON);
            properties.put(key, parseLiteralValue());
            if (!checkAndAdvance(Type.COMMA)) {
                break;
            }
        }
        expect(Type.RBRACE);
        return properties;
    }

    private EdgePattern parseEdgePattern() {
        String variable = null;
        if (check(Type.IDENT) && !isClauseStart(current().text())) {
            variable = advance().text();
        }
        String type = null;
        if (checkAndAdvance(Type.COLON)) {
            type = expect(Type.IDENT).text();
        }
        Map<String, Object> properties = Map.of();
        if (check(Type.LBRACE)) {
            properties = parsePropertyMap();
        }
        return new EdgePattern(variable, type, properties);
    }

    private boolean isClauseStart(String keyword) {
        return switch (keyword.toLowerCase(Locale.ROOT)) {
            case "match", "create", "return", "where", "order", "limit", "skip", "with", "union" -> true;
            default -> false;
        };
    }

    private NodePattern parseNodePattern() {
        expect(Type.LPAREN);
        String variable = null;
        if (check(Type.IDENT) && !isClauseStart(current().text())) {
            variable = advance().text();
        }
        List<String> labels = new ArrayList<>();
        while (checkAndAdvance(Type.COLON)) {
            labels.add(expect(Type.IDENT).text());
        }
        Map<String, Object> properties = Map.of();
        if (check(Type.LBRACE)) {
            properties = parsePropertyMap();
        }
        expect(Type.RPAREN);
        return new NodePattern(variable, labels, properties);
    }

    private PathPattern parsePath() {
        List<NodePattern> nodes = new ArrayList<>();
        List<EdgePattern> edges = new ArrayList<>();
        nodes.add(parseNodePattern());
        while (check(Type.DASH) || check(Type.ARROW)) {
            if (check(Type.ARROW)) {
                throw error("expected an edge after -");
            }
            expect(Type.DASH);
            expect(Type.LBRACKET);
            EdgePattern edge = parseEdgePattern();
            expect(Type.RBRACKET);
            if (checkAndAdvance(Type.ARROW)) {
                // directed right: ()-[...]->()
            } else if (checkAndAdvance(Type.DASH)) {
                expect(Type.GT);
            } else {
                throw error("expected -> after an edge pattern");
            }
            edges.add(edge);
            nodes.add(parseNodePattern());
        }
        return new PathPattern(nodes, edges);
    }

    private Match parseMatchClause() {
        List<PathPattern> paths = new ArrayList<>();
        do {
            paths.add(parsePath());
        } while (checkAndAdvance(Type.COMMA));
        Expr where = null;
        if (matchKeywordAndAdvance("WHERE")) {
            where = parseExpression();
        }
        return new Match(paths, where);
    }

    private Create parseCreateClause() {
        List<PathPattern> paths = new ArrayList<>();
        do {
            paths.add(parsePath());
        } while (checkAndAdvance(Type.COMMA));
        return new Create(paths);
    }

    private ReturnClause parseReturnClause() {
        boolean distinct = matchKeywordAndAdvance("DISTINCT");
        List<ReturnItem> returns = new ArrayList<>();
        do {
            returns.add(parseReturnItem());
        } while (checkAndAdvance(Type.COMMA));
        List<OrderItem> orderBy = new ArrayList<>();
        if (matchKeywordAndAdvance("ORDER")) {
            expectKeyword("BY");
            do {
                orderBy.add(parseOrderItem());
            } while (checkAndAdvance(Type.COMMA));
        }
        Integer limit = null;
        if (matchKeywordAndAdvance("LIMIT")) {
            Token token = expect(Type.NUMBER);
            limit = ((Number) token.value()).intValue();
        }
        return new ReturnClause(distinct, returns, orderBy, limit);
    }

    Query parse() {
        return parseStatement();
    }

    List<Query> parseScript() {
        List<Query> statements = new ArrayList<>();
        while (!check(Type.EOF)) {
            if (check(Type.SEMICOLON)) {
                advance();
                continue;
            }
            statements.add(parseStatement());
            if (!check(Type.EOF) && !check(Type.SEMICOLON)) {
                throw error("Expected ';' between Cypher statements but got " + current().text());
            }
        }
        return statements;
    }

    private Query parseStatement() {
        List<Clause> clauses = new ArrayList<>();
        while (!check(Type.EOF) && !check(Type.SEMICOLON)) {
            if (matchKeywordAndAdvance("MATCH")) {
                clauses.add(parseMatchClause());
            } else if (matchKeywordAndAdvance("CREATE")) {
                clauses.add(parseCreateClause());
            } else if (matchKeywordAndAdvance("RETURN")) {
                clauses.add(parseReturnClause());
            } else {
                throw error("Expected MATCH, CREATE, or RETURN but got " + current().text());
            }
        }
        if (clauses.isEmpty()) {
            throw error("Empty Cypher statement");
        }
        return new Query(List.copyOf(clauses));
    }
}