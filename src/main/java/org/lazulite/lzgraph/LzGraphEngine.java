package org.lazulite.lzgraph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

import org.lazulite.lzgraph.CypherAst.*;

public final class LzGraphEngine {

    private final LzGraphStore graph;

    public LzGraphEngine(LzGraphStore graph) {
        this.graph = graph;
    }

    public QueryRows execute(String cypher) {
        Query query = new CypherParser(cypher).parse();
        return executeQuery(query);
    }

    public QueryRows executeScript(String cypherScript) {
        List<Query> queries = new CypherParser(cypherScript).parseScript();
        QueryRows last = QueryRows.empty();
        for (Query query : queries) {
            last = executeQuery(query);
        }
        return last;
    }

    private QueryRows executeQuery(Query query) {
        List<Map<String, Object>> bindings = new ArrayList<>();
        bindings.add(new LinkedHashMap<>());
        for (Clause clause : query.clauses()) {
            switch (clause) {
                case Match match -> bindings = executeMatch(match, bindings);
                case Create create -> bindings = executeCreate(create, bindings);
                case ReturnClause returnClause -> {
                    return executeReturn(returnClause, bindings);
                }
                case null, default -> throw new IllegalArgumentException("Unsupported clause: " + clause);
            }
        }
        return QueryRows.empty();
    }

    private List<Map<String, Object>> executeMatch(Match match, List<Map<String, Object>> seeds) {
        List<Map<String, Object>> bindings = new ArrayList<>(seeds);
        for (PathPattern path : match.paths()) {
            List<Map<String, Object>> next = new ArrayList<>();
            for (Map<String, Object> seed : bindings) {
                next.addAll(matchPath(path, seed));
            }
            bindings = next;
        }
        if (match.where() != null) {
            List<Map<String, Object>> filtered = new ArrayList<>();
            for (Map<String, Object> binding : bindings) {
                if (truthy(eval(match.where(), binding))) {
                    filtered.add(binding);
                }
            }
            bindings = filtered;
        }
        return bindings;
    }

    private List<Map<String, Object>> executeCreate(Create create, List<Map<String, Object>> seeds) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> seed : seeds) {
            Map<String, Object> binding = new LinkedHashMap<>(seed);
            for (PathPattern path : create.paths()) {
                createPath(path, binding);
            }
            result.add(binding);
        }
        return result;
    }

    private void createPath(PathPattern path, Map<String, Object> binding) {
        if (path.edges().isEmpty()) {
            NodePattern nodePattern = path.nodes().getFirst();
            resolveNodeForCreate(nodePattern, binding);
            return;
        }
        if (path.edges().size() != 1 || path.nodes().size() != 2) {
            throw new IllegalArgumentException("CREATE only supports one relationship between two nodes");
        }
        NodePattern sourcePattern = path.nodes().getFirst();
        EdgePattern edgePattern = path.edges().getFirst();
        NodePattern targetPattern = path.nodes().get(1);

        GraphNode source = resolveNodeForCreate(sourcePattern, binding);
        GraphNode target = resolveNodeForCreate(targetPattern, binding);
        GraphEdge edge = graph.createEdge(edgePattern.type(), List.of(), source, target, edgePattern.properties());
        bindOrFail(binding, edgePattern.variable(), edge);
    }

    private GraphNode resolveNodeForCreate(NodePattern pattern, Map<String, Object> binding) {
        if (pattern.variable() != null) {
            Object existing = binding.get(pattern.variable());
            if (existing instanceof GraphNode node) {
                return node;
            }
            if (existing != null) {
                throw new IllegalArgumentException("Variable " + pattern.variable() + " is not bound to a node");
            }
        }
        GraphNode node = graph.createNode(pattern.labels(), pattern.properties());
        if (pattern.variable() != null) {
            binding.put(pattern.variable(), node);
        }
        return node;
    }

    private static void bindOrFail(Map<String, Object> binding, String variable, Object value) {
        if (variable == null) {
            return;
        }
        Object existing = binding.get(variable);
        if (existing != null && !existing.equals(value)) {
            throw new IllegalArgumentException("Variable " + variable + " is already bound to a different value");
        }
        binding.put(variable, value);
    }

    private List<Map<String, Object>> matchPath(PathPattern path, Map<String, Object> seed) {
        return matchNode(path, 0, seed, null);
    }

    private List<Map<String, Object>> matchNode(
            PathPattern path, int nodeIndex, Map<String, Object> seed, GraphNode forcedNode) {
        List<Map<String, Object>> results = new ArrayList<>();
        NodePattern pattern = path.nodes().get(nodeIndex);
        List<GraphNode> candidates = forcedNode == null ? graph.allNodes() : List.of(forcedNode);
        for (GraphNode node : candidates) {
            if (!matchesNode(pattern, node)) {
                continue;
            }
            Map<String, Object> binding = new LinkedHashMap<>(seed);
            if (!bind(binding, pattern.variable(), node)) {
                continue;
            }
            if (nodeIndex >= path.edges().size()) {
                results.add(binding);
                continue;
            }
            EdgePattern edgePattern = path.edges().get(nodeIndex);
            NodePattern nextNodePattern = path.nodes().get(nodeIndex + 1);
            for (GraphEdge edge : graph.allEdges()) {
                if (!matchesEdge(edgePattern, edge)) {
                    continue;
                }
                if (!edge.source().equals(node)) {
                    continue;
                }
                if (!matchesNode(nextNodePattern, edge.target())) {
                    continue;
                }
                Map<String, Object> withEdge = new LinkedHashMap<>(binding);
                if (!bind(withEdge, edgePattern.variable(), edge)) {
                    continue;
                }
                results.addAll(matchNode(path, nodeIndex + 1, withEdge, edge.target()));
            }
        }
        return results;
    }

    private static boolean bind(Map<String, Object> binding, String variable, Object value) {
        if (variable == null) {
            return true;
        }
        Object existing = binding.get(variable);
        if (existing != null && !existing.equals(value)) {
            return false;
        }
        binding.put(variable, value);
        return true;
    }

    private static boolean matchesNode(NodePattern pattern, GraphNode node) {
        for (String label : pattern.labels()) {
            if (!node.hasLabel(label)) {
                return false;
            }
        }
        for (Map.Entry<String, Object> entry : pattern.properties().entrySet()) {
            if (!Objects.equals(node.get(entry.getKey()), entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchesEdge(EdgePattern pattern, GraphEdge edge) {
        if (pattern.type() != null && !Objects.equals(edge.type(), pattern.type())) {
            return false;
        }
        for (Map.Entry<String, Object> entry : pattern.properties().entrySet()) {
            if (!Objects.equals(edge.get(entry.getKey()), entry.getValue())) {
                return false;
            }
        }
        return true;
    }

    private QueryRows executeReturn(ReturnClause returnClause, List<Map<String, Object>> bindings) {
        boolean aggregate = returnClause.items().stream().anyMatch(item -> containsAggregate(item.expression()));
        List<ResultRow> resultRows = new ArrayList<>();
        if (aggregate) {
            LinkedHashMap<List<Object>, List<Map<String, Object>>> groups = new LinkedHashMap<>();
            for (Map<String, Object> binding : bindings) {
                List<Object> key = new ArrayList<>();
                for (ReturnItem item : returnClause.items()) {
                    if (!containsAggregate(item.expression())) {
                        key.add(eval(item.expression(), binding));
                    }
                }
                groups.computeIfAbsent(key, k -> new ArrayList<>()).add(binding);
            }
            for (List<Map<String, Object>> group : groups.values()) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (ReturnItem item : returnClause.items()) {
                    row.put(item.alias(), evalGroup(item.expression(), group));
                }
                resultRows.add(new ResultRow(row, group));
            }
            boolean hasGroupingKey = returnClause.items().stream()
                    .anyMatch(item -> !containsAggregate(item.expression()));
            if (groups.isEmpty() && !hasGroupingKey) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (ReturnItem item : returnClause.items()) {
                    row.put(item.alias(), evalGroup(item.expression(), List.of()));
                }
                resultRows.add(new ResultRow(row, List.of()));
            }
        } else {
            for (Map<String, Object> binding : bindings) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (ReturnItem item : returnClause.items()) {
                    row.put(item.alias(), eval(item.expression(), binding));
                }
                resultRows.add(new ResultRow(row, List.of(binding)));
            }
        }

        if (returnClause.distinct()) {
            LinkedHashMap<String, ResultRow> unique = new LinkedHashMap<>();
            for (ResultRow row : resultRows) {
                unique.putIfAbsent(row.values().toString(), row);
            }
            resultRows = new ArrayList<>(unique.values());
        }

        if (!returnClause.orderBy().isEmpty()) {
            resultRows.sort((left, right) -> compareRows(returnClause.orderBy(), left, right));
        }
        if (returnClause.limit() != null && resultRows.size() > returnClause.limit()) {
            resultRows = new ArrayList<>(resultRows.subList(0, returnClause.limit()));
        }

        List<String> columns = returnClause.items().stream().map(ReturnItem::alias).toList();
        List<Map<String, Object>> rows = resultRows.stream().map(ResultRow::values).toList();
        return new QueryRows(columns, rows);
    }

    private Object eval(Expr expression, Map<String, Object> binding) {
        if (expression instanceof Literal(Object value)) {
            return value;
        }
        if (expression instanceof Variable(String name)) {
            return binding.get(name);
        }
        if (expression instanceof Property(Expr propertyTarget, String name)) {
            Object targetValue = eval(propertyTarget, binding);
            if (targetValue instanceof GraphNode node) {
                return node.get(name);
            }
            if (targetValue instanceof GraphEdge edge) {
                return edge.get(name);
            }
            if (targetValue instanceof Map<?, ?> map) {
                return map.get(name);
            }
            return null;
        }
        if (expression instanceof Unary(String operator, Expr operand)) {
            Object value = eval(operand, binding);
            return applyUnary(operator, value);
        }
        if (expression instanceof Binary binary) {
            return evalBinary(binary, binding);
        }
        if (expression instanceof ListLiteral(List<Expr> items)) {
            List<Object> values = new ArrayList<>();
            for (Expr item : items) {
                values.add(eval(item, binding));
            }
            return values;
        }
        if (expression instanceof Function function) {
            throw new IllegalArgumentException("Aggregate function outside aggregation context: " + function.name());
        }
        if (expression instanceof Star) {
            throw new IllegalArgumentException("'*' is only valid inside count(*)");
        }
        throw new IllegalArgumentException("Unsupported expression: " + expression);
    }

    private Object applyUnary(String operator, Object value) {
        return switch (operator) {
            case "NOT" -> !truthy(value);
            case "-" -> value == null ? null : -number(value).doubleValue();
            case "IS NULL" -> value == null;
            case "IS NOT NULL" -> value != null;
            default -> throw new IllegalArgumentException("Unsupported unary operator: " + operator);
        };
    }

    private Object evalGroup(Expr expression, List<Map<String, Object>> group) {
        if (expression instanceof Function function && isAggregate(function.name())) {
            return evalAggregate(function, group);
        }
        if (expression instanceof Binary(String operator, Expr left, Expr right)) {
            return combine(operator, evalGroup(left, group), evalGroup(right, group));
        }
        if (expression instanceof Unary(String operator, Expr operand)) {
            Object value = evalGroup(operand, group);
            return applyUnary(operator, value);
        }
        return eval(expression, group.getFirst());
    }

    private Object evalBinary(Binary binary, Map<String, Object> binding) {
        if ("AND".equals(binary.operator())) {
            return truthy(eval(binary.left(), binding)) && truthy(eval(binary.right(), binding));
        }
        if ("OR".equals(binary.operator())) {
            return truthy(eval(binary.left(), binding)) || truthy(eval(binary.right(), binding));
        }
        if ("IN".equals(binary.operator())) {
            Object left = eval(binary.left(), binding);
            Object right = eval(binary.right(), binding);
            if (right instanceof Collection<?> collection) {
                for (Object item : collection) {
                    if (compareValues(left, item) == 0) {
                        return true;
                    }
                }
            }
            return false;
        }
        return combine(binary.operator(), eval(binary.left(), binding), eval(binary.right(), binding));
    }

    private Object combine(String operator, Object left, Object right) {
        return switch (operator) {
            case "=" -> compareValues(left, right) == 0;
            case "<>" -> compareValues(left, right) != 0;
            case "<" -> compareValues(left, right) < 0;
            case "<=" -> compareValues(left, right) <= 0;
            case ">" -> compareValues(left, right) > 0;
            case ">=" -> compareValues(left, right) >= 0;
            case "+" -> {
                if (left instanceof String || right instanceof String) {
                    yield String.valueOf(left) + right;
                }
                yield numeric(left, right, '+');
            }
            case "-" -> numeric(left, right, '-');
            case "*" -> numeric(left, right, '*');
            case "/" -> numeric(left, right, '/');
            case "%" -> numeric(left, right, '%');
            case "AND" -> truthy(left) && truthy(right);
            case "OR" -> truthy(left) || truthy(right);
            default -> throw new IllegalArgumentException("Unsupported operator: " + operator);
        };
    }

    private Object numeric(Object left, Object right, char operator) {
        if (left == null || right == null) {
            return null;
        }
        boolean decimal = left instanceof Double || left instanceof Float
                || right instanceof Double || right instanceof Float;
        if (decimal) {
            double a = number(left).doubleValue();
            double b = number(right).doubleValue();
            return switch (operator) {
                case '+' -> a + b;
                case '-' -> a - b;
                case '*' -> a * b;
                case '/' -> a / b;
                case '%' -> a % b;
                default -> throw new IllegalArgumentException("Unsupported operator " + operator);
            };
        }
        long a = number(left).longValue();
        long b = number(right).longValue();
        return switch (operator) {
            case '+' -> a + b;
            case '-' -> a - b;
            case '*' -> a * b;
            case '/' -> b == 0 ? null : a / b;
            case '%' -> b == 0 ? null : a % b;
            default -> throw new IllegalArgumentException("Unsupported operator " + operator);
        };
    }

    private Object evalAggregate(Function function, List<Map<String, Object>> group) {
        String name = function.name().toLowerCase(Locale.ROOT);
        if (name.equals("count")) {
            if (function.arguments().size() == 1 && function.arguments().getFirst() instanceof Star) {
                return (long) group.size();
            }
            LinkedHashSet<Object> seen = new LinkedHashSet<>();
            long count = 0;
            for (Map<String, Object> binding : group) {
                Object value = eval(function.arguments().getFirst(), binding);
                if (value == null) {
                    continue;
                }
                if (!function.distinct() || seen.add(value)) {
                    count++;
                }
            }
            return count;
        }
        List<Object> values = new ArrayList<>();
        for (Map<String, Object> binding : group) {
            Object value = eval(function.arguments().getFirst(), binding);
            if (value != null) {
                values.add(value);
            }
        }
        if (function.distinct()) {
            values = new ArrayList<>(new LinkedHashSet<>(values));
        }
        return switch (name) {
            case "sum" -> values.stream().mapToDouble(v -> number(v).doubleValue()).sum();
            case "avg" -> values.isEmpty() ? null
                    : values.stream().mapToDouble(v -> number(v).doubleValue()).average().orElse(0);
            case "min" -> values.stream().min(this::compareValues).orElse(null);
            case "max" -> values.stream().max(this::compareValues).orElse(null);
            default -> throw new IllegalArgumentException("Unsupported function: " + function.name());
        };
    }

    private static boolean containsAggregate(Expr expression) {
        if (expression instanceof Function function) {
            return isAggregate(function.name())
                    || function.arguments().stream().anyMatch(LzGraphEngine::containsAggregate);
        }
        if (expression instanceof Binary binary) {
            return containsAggregate(binary.left()) || containsAggregate(binary.right());
        }
        if (expression instanceof Unary unary) {
            return containsAggregate(unary.operand());
        }
        if (expression instanceof Property property) {
            return containsAggregate(property.target());
        }
        return false;
    }

    private static boolean isAggregate(String name) {
        return switch (name.toLowerCase(Locale.ROOT)) {
            case "count", "sum", "avg", "min", "max" -> true;
            default -> false;
        };
    }

    private int compareRows(List<OrderItem> orderBy, ResultRow left, ResultRow right) {
        for (OrderItem item : orderBy) {
            Object leftValue = orderValue(item.expression(), left);
            Object rightValue = orderValue(item.expression(), right);
            int comparison = compareValues(leftValue, rightValue);
            if (comparison != 0) {
                return item.ascending() ? comparison : -comparison;
            }
        }
        return 0;
    }

    private Object orderValue(Expr expression, ResultRow row) {
        if (expression instanceof Variable(String name) && row.values().containsKey(name)) {
            return row.values().get(name);
        }
        return evalGroup(expression, row.group());
    }

    private int compareValues(Object left, Object right) {
        if (left == null && right == null) {
            return 0;
        }
        if (left == null) {
            return 1;
        }
        if (right == null) {
            return -1;
        }
        if (left instanceof Number a && right instanceof Number b) {
            return Double.compare(a.doubleValue(), b.doubleValue());
        }
        if (left instanceof Comparable<?> comparable && left.getClass().isInstance(right)) {
            @SuppressWarnings("unchecked")
            Comparable<Object> c = (Comparable<Object>) comparable;
            return c.compareTo(right);
        }
        return String.valueOf(left).compareTo(String.valueOf(right));
    }

    private static boolean truthy(Object value) {
        return switch (value) {
            case null -> false;
            case Boolean bool -> bool;
            case Number number -> number.doubleValue() != 0;
            case String string -> !string.isEmpty();
            default -> true;
        };
    }

    private static Number number(Object value) {
        if (value instanceof Number number) {
            return number;
        }
        return Double.parseDouble(String.valueOf(value));
    }

    private record ResultRow(Map<String, Object> values, List<Map<String, Object>> group) {
    }
}