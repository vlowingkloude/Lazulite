package org.lazulite.lzgraph;

import java.util.List;
import java.util.Map;

public final class CypherAst {
    public record NodePattern(
            String variable,
            List<String> labels,
            Map<String, Object> properties
    ) {}

    public record EdgePattern(
            String variable,
            String type,
            Map<String, Object> properties
    ) {}

    public record PathPattern(
            List<NodePattern> nodes,
            List<EdgePattern> edges
    ) {}

    public sealed interface Expr
            permits Literal, Variable, Property, Function, Unary, Binary, Star, ListLiteral {}

    public record Literal(Object value) implements Expr {}

    public record Variable(String name) implements Expr {}

    public record Property(Expr target, String name) implements Expr {}

    public record Function(
            String name,
            List<Expr> arguments,
            boolean distinct
    ) implements Expr {}

    public record Unary(String operator, Expr operand) implements Expr {}

    public record Binary(String operator, Expr left, Expr right) implements Expr {}

    public record Star() implements Expr {}

    public record ListLiteral(List<Expr> items) implements Expr {}

    public record ReturnItem(Expr expression, String alias) {}

    public record OrderItem(Expr expression, boolean ascending) {}

    public sealed interface Clause permits Match, Create, ReturnClause {}

    public record Match(
            List<PathPattern> paths,
            Expr where
    ) implements Clause {}

    public record Create(
            List<PathPattern> paths
    ) implements Clause {}

    public record ReturnClause(
            boolean distinct,
            List<ReturnItem> items,
            List<OrderItem> orderBy,
            Integer limit
    ) implements Clause {}

    public record Query(
            List<Clause> clauses
    ) {}
}