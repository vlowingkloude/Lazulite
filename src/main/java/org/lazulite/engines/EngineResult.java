package org.lazulite.engines;

import java.util.List;
import java.util.Map;

public record EngineResult(
        List<String> columns,
        List<Map<String, Object>> rows,
        int updateCount
) {
    public EngineResult {
        columns = List.copyOf(columns);
        rows = List.copyOf(rows);
    }

    public static EngineResult ofWrite(int updateCount) {
        return new EngineResult(List.of(), List.of(), updateCount);
    }

    public static EngineResult ofRows(List<String> columns, List<Map<String, Object>> rows) {
        return new EngineResult(columns, rows, 0);
    }
}