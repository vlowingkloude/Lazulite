package org.lazulite.lzgraph;

import java.util.Map;
import java.util.List;

public record QueryRows(
        List<String> columns,
        List<Map<String, Object>> rows
) {
    public QueryRows {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }

    public static QueryRows empty() {
        return new QueryRows(List.of(), List.of());
    }
}