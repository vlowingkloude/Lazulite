package org.lazulite.query;

import java.util.List;
import java.util.Map;

public final class QueryModels {
    private QueryModels() {}

    public enum QueryPath {
        DIRECT,
        QUERY_INTERFACE
    }

    public record QueryRequest(
            String query,
            Long acceptableFreshness
    ) {}

    public record QueryResponse(
            String query,
            QueryPath path,
            boolean executed,
            String status,
            String engine,
            String collection,
            Long acceptableFreshness,
            List<String> columns,
            List<Map<String, Object>> rows,
            int updateCount,
            Long replicationSeq,
            boolean isTransactional,
            Long resultedTs,
            List<String> replicationTargets,
            Double latencyMs,
            String error
    ) {
        public static QueryResponse error(String query, QueryPath path, String error, Long freshness) {
            return new QueryResponse(query, path, false, "ERROR", null, null, freshness, List.of(), List.of(), 0, null, false, -1L, List.of(), null, error);
        }

        public QueryResponse withReplication(long replicationSeq, List<String> replicationTargets) {
            return new QueryResponse(
                    query,
                    path,
                    executed,
                    status,
                    engine,
                    collection,
                    acceptableFreshness,
                    columns,
                    rows,
                    updateCount,
                    replicationSeq,
                    isTransactional,
                    resultedTs,
                    List.copyOf(replicationTargets),
                    latencyMs,
                    error
            );
        }

        public QueryResponse withLatency(double millis) {
            return new QueryResponse(
                    query,
                    path,
                    executed,
                    status,
                    engine,
                    collection,
                    acceptableFreshness,
                    columns,
                    rows,
                    updateCount,
                    replicationSeq,
                    isTransactional,
                    resultedTs,
                    replicationTargets,
                    millis,
                    error
            );
        }
    }
}