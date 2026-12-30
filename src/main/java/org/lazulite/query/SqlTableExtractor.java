package org.lazulite.query;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class SqlTableExtractor {
    private static final Pattern TRANSACTIONAL = Pattern.compile(
            "(?i)^\\s*(insert|update|delete|merge|truncate)\\b"
    );

    private static final Pattern TABLE_NAME = Pattern.compile(
            "(?i)\\b(?:from|into|update|join|table)\\s+(?:(?:[a-zA-Z_][a-zA-Z0-9_]*|\"[^\"]+\")\\.)?([a-zA-Z_][a-zA-Z0-9_]*|\"[^\"]+\")"
    );

    public static boolean isTransactional(String sql) {
        return TRANSACTIONAL.matcher(sql).find();
    }

    public static String extractTableName(String sql) {
        String normalized = sql.trim().replaceAll("\\s+", " ");
        Matcher matcher = TABLE_NAME.matcher(normalized);
        if (!matcher.find()) {
            throw new IllegalArgumentException("Table name not found in query: " + sql);
        }
        String table = matcher.group(1);
        if (table.startsWith("\"") && table.endsWith("\"")) {
            table = table.substring(1, table.length() - 1);
        }
        return table;
    }
}