package org.lazulite.sync;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ReplicationSqlRewriter {
    private static final Pattern INSERT = Pattern.compile(
            "(?is)^(INSERT\\s+INTO\\s+)([^\\s(]+)(\\s*\\((.*?)\\))?(\\s*VALUES\\s+)(.*)$"
    );
    private static final Pattern UPDATE = Pattern.compile(
            "(?is)^(UPDATE\\s+)(\\S+)(\\s+SET\\s+)(.*)$"
    );

    private final String sourceTable;
    private final String targetTable;
    private final Map<String, String> columns;

    ReplicationSqlRewriter(String sourceTable, String targetTable, List<String> sourceColumns, List<String> targetColumns) {
        this.sourceTable = sourceTable;
        this.targetTable = targetTable;
        this.columns = new LinkedHashMap<>();
        for (int i = 0; i < Math.min(sourceColumns.size(), targetColumns.size()); i++) {
            columns.put(sourceColumns.get(i), targetColumns.get(i));
        }
    }

    String rewrite(String sql) {
        String trimmed = sql.trim();
        if (columns.isEmpty()) {
            // Replica collections keep the same column names; only the table
            // name needs to change.
            return replaceIdentifiers(trimmed);
        }
        String upper = trimmed.toUpperCase(Locale.ROOT);
        if (upper.startsWith("INSERT")) {
            return rewriteInsert(trimmed);
        }
        if (upper.startsWith("UPDATE")) {
            return rewriteUpdate(trimmed);
        }
        return replaceIdentifiers(trimmed);
    }

    private String rewriteInsert(String sql) {
        Matcher matcher = INSERT.matcher(sql);
        if (!matcher.matches()) {
            return replaceIdentifiers(sql);
        }

        String prefix = matcher.group(1);
        String columnsPart = matcher.group(3);
        String valuesKeyword = matcher.group(5);
        String valuesPart = matcher.group(6);

        if (columnsPart == null || columnsPart.isBlank()) {
            return prefix + targetTable + valuesKeyword + valuesPart;
        }

        String columnsText = matcher.group(4);
        List<String> sourceColumns = splitTopLevel(columnsText);
        List<String> targetColumns = new ArrayList<>();
        List<Integer> retainedIndices = new ArrayList<>();
        for (int i = 0; i < sourceColumns.size(); i++) {
            String mapped = mapColumn(sourceColumns.get(i));
            if (mapped != null) {
                targetColumns.add(mapped);
                retainedIndices.add(i);
            }
        }
        if (targetColumns.isEmpty()) {
            throw new IllegalArgumentException("No replicated columns remain after rewriting INSERT");
        }

        String rewrittenValues = valuesPart;
        if (retainedIndices.size() != sourceColumns.size()) {
            rewrittenValues = removeValues(valuesPart, sourceColumns.size(), retainedIndices);
        }

        return prefix + targetTable + " (" + String.join(", ", targetColumns) + ")" + valuesKeyword + rewrittenValues;
    }

    private String rewriteUpdate(String sql) {
        Matcher matcher = UPDATE.matcher(sql);
        if (!matcher.matches()) {
            return replaceIdentifiers(sql);
        }

        String prefix = matcher.group(1);
        String rest = matcher.group(4);

        int whereIndex = findTopLevelKeyword(rest);
        String setPart = whereIndex >= 0 ? rest.substring(0, whereIndex) : rest;
        String wherePart = whereIndex >= 0 ? rest.substring(whereIndex) : "";

        List<String> assignments = splitTopLevel(setPart);
        List<String> rewrittenAssignments = new ArrayList<>();
        for (String assignment : assignments) {
            int equalsIndex = findTopLevelChar(assignment);
            if (equalsIndex < 0) {
                rewrittenAssignments.add(replaceIdentifiers(assignment));
                continue;
            }
            String sourceColumn = assignment.substring(0, equalsIndex).trim();
            String expression = assignment.substring(equalsIndex + 1).trim();
            String targetColumn = mapColumn(sourceColumn);
            if (targetColumn != null) {
                rewrittenAssignments.add(targetColumn + " = " + replaceIdentifiers(expression));
            }
        }

        if (rewrittenAssignments.isEmpty()) {
            throw new IllegalArgumentException("No replicated columns remain after rewriting UPDATE");
        }

        return prefix + targetTable + " SET " + String.join(", ", rewrittenAssignments) + (wherePart.isEmpty() ? "" : " " + wherePart);
    }

    private String removeValues(String valuesPart, int columnCount, List<Integer> retainedIndices) {
        String valuePart = valuesPart.trim();
        String trailing = "";
        if (valuePart.endsWith(";")) {
            valuePart = valuePart.substring(0, valuePart.length() - 1).trim();
            trailing = ";";
        }
        if (!valuePart.startsWith("(")) {
            return valuesPart;
        }
        int close = findMatchingParen(valuePart);
        if (close < 0) {
            return valuesPart;
        }
        String firstTuple = valuePart.substring(1, close);
        List<String> values = splitTopLevel(firstTuple);
        if (values.size() != columnCount) {
            return valuesPart;
        }
        List<String> retainedValues = new ArrayList<>();
        for (int index : retainedIndices) {
            retainedValues.add(values.get(index));
        }
        return "(" + String.join(", ", retainedValues) + ")" + valuePart.substring(close + 1) + trailing;
    }

    private String replaceIdentifiers(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int i = 0;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '\'') {
                int end = readQuoted(sql, i);
                out.append(sql, i, end);
                i = end;
                continue;
            }
            if (Character.isLetter(c) || c == '_') {
                int start = i;
                while (i < sql.length() && (Character.isLetterOrDigit(sql.charAt(i)) || sql.charAt(i) == '_')) {
                    i++;
                }
                String token = sql.substring(start, i);
                String mapped = mapToken(token);
                out.append(mapped == null ? token : mapped);
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private String mapToken(String token) {
        if (token.equalsIgnoreCase(sourceTable)) {
            return targetTable;
        }
        return mapColumn(token);
    }

    private String mapColumn(String column) {
        String normalized = column.trim();
        if (normalized.startsWith("\"") && normalized.endsWith("\"") && normalized.length() > 1) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        String token = normalized;
        String key = columns.keySet().stream()
                .filter(candidate -> candidate.equalsIgnoreCase(token))
                .findFirst()
                .orElse(null);
        return key == null ? null : columns.get(key);
    }

    private static int readQuoted(String sql, int start) {
        int i = start + 1;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == '\'') {
                return i + 1;
            }
            if (c == '\\' && i + 1 < sql.length()) {
                i++;
            }
            i++;
        }
        return sql.length();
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