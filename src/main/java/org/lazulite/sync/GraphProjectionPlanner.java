package org.lazulite.sync;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.lazulite.architecture.ArchitectureModels.CollectionNode;
import org.lazulite.architecture.ArchitectureModels.RelationshipEdge;

final class GraphProjectionPlanner {
    private static final Pattern INSERT = Pattern.compile(
            "(?is)^INSERT\\s+INTO\\s+([^\\s(]+)\\s*\\(([^)]*)\\)\\s*VALUES\\s*(.*)$"
    );
    private static final Pattern UPDATE = Pattern.compile(
            "(?is)^UPDATE\\s+(\\S+)\\s+SET\\s+(.*)$"
    );
    private static final Pattern DELETE = Pattern.compile(
            "(?is)^DELETE\\s+FROM\\s+(\\S+)(?:\\s+WHERE\\s+(.*))?$"
    );

    record GraphStatement(String cypher, Map<String, Object> params) {}

    List<GraphStatement> plan(String sql, CollectionNode target, RelationshipEdge projection) {
        String trimmed = sql.trim();
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (upper.startsWith("INSERT")) {
            return planInsert(trimmed, target, projection);
        }
        if (upper.startsWith("UPDATE")) {
            return planUpdate(trimmed, target, projection);
        }
        if (upper.startsWith("DELETE")) {
            return planDelete(trimmed, target, projection);
        }
        throw new IllegalArgumentException("Unsupported CUD statement for graph projection: " + sql);
    }

    private List<GraphStatement> planInsert(String sql, CollectionNode target, RelationshipEdge projection) {
        Matcher matcher = INSERT.matcher(sql);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Unsupported INSERT shape for graph projection: " + sql);
        }
        List<String> columns = splitTopLevel(matcher.group(2));
        String valuesPart = matcher.group(3).trim();
        if (!valuesPart.startsWith("(")) {
            throw new IllegalArgumentException("INSERT without explicit VALUES tuple is not supported yet");
        }
        int close = findMatchingParen(valuesPart);
        if (close < 0) {
            throw new IllegalArgumentException("Malformed INSERT VALUES: " + sql);
        }
        List<String> values = splitTopLevel(valuesPart.substring(1, close));
        if (columns.size() != values.size()) {
            throw new IllegalArgumentException("INSERT column/value count mismatch: " + sql);
        }

        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i < columns.size(); i++) {
            row.put(columns.get(i), parseValue(values.get(i)));
        }
        return "NODE".equals(target.kind()) ? insertNode(target, projection, row) : insertEdge(target, projection, row);
    }

    private List<GraphStatement> planUpdate(String sql, CollectionNode target, RelationshipEdge projection) {
        Matcher matcher = UPDATE.matcher(sql);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Unsupported UPDATE shape for graph projection: " + sql);
        }
        String rest = matcher.group(2);
        int whereIndex = findTopLevelKeyword(rest);
        String setPart = whereIndex >= 0 ? rest.substring(0, whereIndex) : rest;
        String wherePart = whereIndex >= 0 ? rest.substring(whereIndex + "WHERE".length()).trim() : "";

        Map<String, Object> assignments = new LinkedHashMap<>();
        for (String assignment : splitTopLevel(setPart)) {
            int eq = findTopLevelChar(assignment);
            if (eq < 0) {
                continue;
            }
            assignments.put(assignment.substring(0, eq).trim(), parseValue(assignment.substring(eq + 1).trim()));
        }
        Map<String, Object> where = parseWhere(wherePart);

        return "NODE".equals(target.kind()) ? updateNode(target, projection, assignments, where) : updateEdge(target, projection, assignments, where);
    }

    private List<GraphStatement> planDelete(String sql, CollectionNode target, RelationshipEdge projection) {
        Matcher matcher = DELETE.matcher(sql);
        if (!matcher.matches()) {
            throw new IllegalArgumentException("Unsupported DELETE shape for graph projection: " + sql);
        }
        Map<String, Object> where = matcher.group(2) == null ? Map.of() : parseWhere(matcher.group(2));
        return "NODE".equals(target.kind()) ? deleteNode(target, projection, where) : deleteEdge(target, where);
    }

    private List<GraphStatement> insertNode(CollectionNode target, RelationshipEdge projection, Map<String, Object> row) {
        Map<String, String> sourceToTarget = sourceToTarget(projection);
        List<String> nodeProperties = stringList(target.properties().get("node_properties"));
        String label = first(stringList(target.properties().get("labels")));
        String keyProperty = nodeProperties.getFirst();

        Map<String, Object> params = new LinkedHashMap<>();
        StringBuilder set = new StringBuilder();
        for (String targetProperty : nodeProperties) {
            String sourceColumn = sourceToTarget.get(targetProperty);
            if (sourceColumn == null || !row.containsKey(sourceColumn)) {
                continue;
            }
            Object value = row.get(sourceColumn);
            if (targetProperty.equals(keyProperty)) {
                params.put("key", value);
            } else {
                String param = "p_" + targetProperty;
                params.put(param, value);
                if (!set.isEmpty()) {
                    set.append(", ");
                }
                set.append("n.").append(backtick(targetProperty)).append(" = $").append(param);
            }
        }
        String cypher = "MERGE (n:" + label + " {" + backtick(keyProperty) + ": $key})";
        if (!set.isEmpty()) {
            cypher += " SET " + set;
        }
        return List.of(new GraphStatement(cypher, params));
    }

    private List<GraphStatement> updateNode(CollectionNode target, RelationshipEdge projection, Map<String, Object> assignments, Map<String, Object> where) {
        Map<String, String> sourceToTarget = sourceToTarget(projection);
        Map<String, String> targetToSource = targetToSource(projection);
        List<String> nodeProperties = stringList(target.properties().get("node_properties"));
        String label = first(stringList(target.properties().get("labels")));
        String keyProperty = nodeProperties.getFirst();
        String keySource = sourceToTarget.get(keyProperty);

        Object keyValue = where.get(keySource);
        if (keyValue == null) {
            throw new IllegalArgumentException("Graph node UPDATE requires WHERE on " + keySource);
        }

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("key", keyValue);
        StringBuilder set = new StringBuilder();
        for (Map.Entry<String, Object> assignment : assignments.entrySet()) {
            String targetProperty = targetToSource.get(assignment.getKey());
            if (targetProperty == null || targetProperty.equals(keyProperty)) {
                continue;
            }
            String param = "p_" + targetProperty;
            params.put(param, assignment.getValue());
            if (!set.isEmpty()) {
                set.append(", ");
            }
            set.append("n.").append(backtick(targetProperty)).append(" = $").append(param);
        }
        if (set.isEmpty()) {
            throw new IllegalArgumentException("No projected node properties are updated by this statement");
        }
        String cypher = "MATCH (n:" + label + " {" + backtick(keyProperty) + ": $key}) SET " + set;
        return List.of(new GraphStatement(cypher, params));
    }

    private List<GraphStatement> deleteNode(CollectionNode target, RelationshipEdge projection, Map<String, Object> where) {
        Map<String, String> sourceToTarget = sourceToTarget(projection);
        List<String> nodeProperties = stringList(target.properties().get("node_properties"));
        String label = first(stringList(target.properties().get("labels")));
        String keyProperty = nodeProperties.getFirst();
        String keySource = sourceToTarget.get(keyProperty);
        Object keyValue = where.get(keySource);
        if (keyValue == null) {
            throw new IllegalArgumentException("Graph node DELETE requires WHERE on " + keySource);
        }
        String cypher = "MATCH (n:" + label + " {" + backtick(keyProperty) + ": $key}) DETACH DELETE n";
        return List.of(new GraphStatement(cypher, Map.of("key", keyValue)));
    }

    private List<GraphStatement> insertEdge(CollectionNode target, RelationshipEdge projection, Map<String, Object> row) {
        String srcLabel = first(stringList(target.properties().get("src_node_labels")));
        String dstLabel = first(stringList(target.properties().get("dst_node_labels")));
        String srcNodeProperty = first(stringList(target.properties().get("src_node_properties")));
        String dstNodeProperty = first(stringList(target.properties().get("dst_node_properties")));
        String srcSourceColumn = first(stringList(target.properties().get("map_src_properties")));
        String dstSourceColumn = first(stringList(target.properties().get("map_dst_properties")));
        String edgeLabel = String.valueOf(target.properties().get("edge_label"));
        List<String> edgeProperties = stringList(target.properties().get("edge_properties"));
        Map<String, String> sourceToTarget = sourceToTarget(projection);

        Object srcKey = row.get(srcSourceColumn);
        Object dstKey = row.get(dstSourceColumn);
        if (srcKey == null || dstKey == null) {
            throw new IllegalArgumentException("Edge projection requires source and destination keys in the INSERT");
        }

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("srcKey", srcKey);
        params.put("dstKey", dstKey);

        StringBuilder set = new StringBuilder();
        for (String edgeProperty : edgeProperties) {
            String sourceColumn = sourceToTarget.get(edgeProperty);
            if (sourceColumn == null || !row.containsKey(sourceColumn)) {
                continue;
            }
            String param = "p_" + edgeProperty;
            params.put(param, row.get(sourceColumn));
            if (!set.isEmpty()) {
                set.append(", ");
            }
            set.append("r.").append(backtick(edgeProperty)).append(" = $").append(param);
        }

        assert srcNodeProperty != null;
        assert dstNodeProperty != null;
        String cypher = "MERGE (src:" + srcLabel + " {" + backtick(srcNodeProperty) + ": $srcKey}) "
                + "MERGE (dst:" + dstLabel + " {" + backtick(dstNodeProperty) + ": $dstKey}) "
                + "MERGE (src)-[r:" + backtick(edgeLabel) + "]->(dst)";
        if (!set.isEmpty()) {
            cypher += " SET " + set;
        }
        return List.of(new GraphStatement(cypher, params));
    }

    private List<GraphStatement> updateEdge(CollectionNode target, RelationshipEdge projection, Map<String, Object> assignments, Map<String, Object> where) {
        String srcLabel = first(stringList(target.properties().get("src_node_labels")));
        String dstLabel = first(stringList(target.properties().get("dst_node_labels")));
        String srcNodeProperty = first(stringList(target.properties().get("src_node_properties")));
        String dstNodeProperty = first(stringList(target.properties().get("dst_node_properties")));
        String srcSourceColumn = first(stringList(target.properties().get("map_src_properties")));
        String dstSourceColumn = first(stringList(target.properties().get("map_dst_properties")));
        String edgeLabel = String.valueOf(target.properties().get("edge_label"));
        List<String> edgeProperties = stringList(target.properties().get("edge_properties"));
        Map<String, String> targetToSource = targetToSource(projection);

        Object srcKey = where.get(srcSourceColumn);
        Object dstKey = where.get(dstSourceColumn);
        if (srcKey == null || dstKey == null) {
            throw new IllegalArgumentException("Graph edge UPDATE requires WHERE on both " + srcSourceColumn + " and " + dstSourceColumn);
        }

        Map<String, Object> params = new LinkedHashMap<>();
        params.put("srcKey", srcKey);
        params.put("dstKey", dstKey);
        StringBuilder set = new StringBuilder();
        for (Map.Entry<String, Object> assignment : assignments.entrySet()) {
            String targetProperty = targetToSource.get(assignment.getKey());
            if (targetProperty == null || !edgeProperties.contains(targetProperty)) {
                continue;
            }
            String param = "p_" + targetProperty;
            params.put(param, assignment.getValue());
            if (!set.isEmpty()) {
                set.append(", ");
            }
            set.append("r.").append(backtick(targetProperty)).append(" = $").append(param);
        }
        if (set.isEmpty()) {
            throw new IllegalArgumentException("No projected edge properties are updated by this statement");
        }

        assert srcNodeProperty != null;
        assert dstNodeProperty != null;
        String cypher = "MATCH (src:" + srcLabel + " {" + backtick(srcNodeProperty) + ": $srcKey}) "
                + "MATCH (dst:" + dstLabel + " {" + backtick(dstNodeProperty) + ": $dstKey}) "
                + "MATCH (src)-[r:" + backtick(edgeLabel) + "]->(dst) SET " + set;
        return List.of(new GraphStatement(cypher, params));
    }

    private List<GraphStatement> deleteEdge(CollectionNode target, Map<String, Object> where) {
        String srcLabel = first(stringList(target.properties().get("src_node_labels")));
        String dstLabel = first(stringList(target.properties().get("dst_node_labels")));
        String srcNodeProperty = first(stringList(target.properties().get("src_node_properties")));
        String dstNodeProperty = first(stringList(target.properties().get("dst_node_properties")));
        String srcSourceColumn = first(stringList(target.properties().get("map_src_properties")));
        String dstSourceColumn = first(stringList(target.properties().get("map_dst_properties")));
        String edgeLabel = String.valueOf(target.properties().get("edge_label"));

        Object srcKey = where.get(srcSourceColumn);
        Object dstKey = where.get(dstSourceColumn);
        if (srcKey == null || dstKey == null) {
            throw new IllegalArgumentException("Graph edge DELETE requires WHERE on both " + srcSourceColumn + " and " + dstSourceColumn);
        }

        assert srcNodeProperty != null;
        assert dstNodeProperty != null;
        String cypher = "MATCH (src:" + srcLabel + " {" + backtick(srcNodeProperty) + ": $srcKey}) "
                + "MATCH (dst:" + dstLabel + " {" + backtick(dstNodeProperty) + ": $dstKey}) "
                + "MATCH (src)-[r:" + backtick(edgeLabel) + "]->(dst) DELETE r";
        return List.of(new GraphStatement(cypher, Map.of("srcKey", srcKey, "dstKey", dstKey)));
    }

    private static Map<String, String> sourceToTarget(RelationshipEdge projection) {
        List<String> sources = stringList(projection.properties().get("fields_src"));
        List<String> targets = stringList(projection.properties().get("fields_dst"));
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(sources.size(), targets.size()); i++) {
            result.put(targets.get(i), sources.get(i));
        }
        return result;
    }

    private static Map<String, String> targetToSource(RelationshipEdge projection) {
        List<String> sources = stringList(projection.properties().get("fields_src"));
        List<String> targets = stringList(projection.properties().get("fields_dst"));
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(sources.size(), targets.size()); i++) {
            result.put(sources.get(i), targets.get(i));
        }
        return result;
    }

    private static Map<String, Object> parseWhere(String wherePart) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (wherePart == null || wherePart.isBlank()) {
            return result;
        }
        for (String condition : splitTopLevel(wherePart.replaceAll("(?i)\\s+AND\\s+", " , "))) {
            int eq = findTopLevelChar(condition);
            if (eq > 0) {
                result.put(condition.substring(0, eq).trim(), parseValue(condition.substring(eq + 1).trim()));
            }
        }
        return result;
    }

    private static Object parseValue(String raw) {
        String value = raw.trim();
        if (value.endsWith(";")) {
            value = value.substring(0, value.length() - 1).trim();
        }
        if (value.startsWith("'") && value.endsWith("'") && value.length() >= 2) {
            return value.substring(1, value.length() - 1).replace("''", "'");
        }
        if (value.equalsIgnoreCase("null")) {
            return null;
        }
        if (value.matches("-?\\d+")) {
            return Long.parseLong(value);
        }
        if (value.matches("-?\\d+\\.\\d+")) {
            return Double.parseDouble(value);
        }
        return value;
    }

    private static String first(List<String> values) {
        return values.isEmpty() ? null : values.getFirst();
    }

    private static String backtick(String value) {
        return "`" + value.replace("`", "``") + "`";
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    private static List<String> splitTopLevel(String text) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        int depth = 0;
        boolean singleQuoted = false;
        boolean doubleQuoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'' && !doubleQuoted) {
                singleQuoted = !singleQuoted;
            } else if (c == '"' && !singleQuoted) {
                doubleQuoted = !doubleQuoted;
            } else if (!singleQuoted && !doubleQuoted) {
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                } else if (c == ',' && depth == 0) {
                    parts.add(text.substring(start, i).trim());
                    start = i + 1;
                }
            }
        }
        parts.add(text.substring(start).trim());
        return parts;
    }

    private static int findMatchingParen(String text) {
        int depth = 0;
        boolean singleQuoted = false;
        boolean doubleQuoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'' && !doubleQuoted) {
                singleQuoted = !singleQuoted;
            } else if (c == '"' && !singleQuoted) {
                doubleQuoted = !doubleQuoted;
            } else if (!singleQuoted && !doubleQuoted) {
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                    if (depth == 0) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    private static int findTopLevelKeyword(String text) {
        int depth = 0;
        boolean singleQuoted = false;
        boolean doubleQuoted = false;
        String upper = text.toUpperCase(Locale.ROOT);
        String upperKeyword = "WHERE".toUpperCase(Locale.ROOT);
        for (int i = 0; i <= text.length() - "WHERE".length(); i++) {
            char c = text.charAt(i);
            if (c == '\'' && !doubleQuoted) {
                singleQuoted = !singleQuoted;
                continue;
            }
            if (c == '"' && !singleQuoted) {
                doubleQuoted = !doubleQuoted;
                continue;
            }
            if (singleQuoted || doubleQuoted) {
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth == 0 && upper.startsWith(upperKeyword, i)) {
                boolean beforeOk = i == 0 || !Character.isLetterOrDigit(text.charAt(i - 1)) && text.charAt(i - 1) != '_';
                int end = i + "WHERE".length();
                boolean afterOk = end >= text.length() || !Character.isLetterOrDigit(text.charAt(end)) && text.charAt(end) != '_';
                if (beforeOk && afterOk) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static int findTopLevelChar(String text) {
        int depth = 0;
        boolean singleQuoted = false;
        boolean doubleQuoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\'' && !doubleQuoted) {
                singleQuoted = !singleQuoted;
            } else if (c == '"' && !singleQuoted) {
                doubleQuoted = !doubleQuoted;
            } else if (!singleQuoted && !doubleQuoted) {
                if (c == '(') {
                    depth++;
                } else if (c == ')') {
                    depth--;
                } else if (c == '=' && depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }
}