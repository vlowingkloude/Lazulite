package org.lazulite.query;

import org.lazulite.architecture.ArchitectureService;
import org.lazulite.engines.EngineManager;
import org.lazulite.query.QueryModels.QueryPath;
import org.lazulite.query.QueryModels.QueryRequest;
import org.lazulite.query.QueryModels.QueryResponse;
import org.lazulite.sync.ReplicationService;

public final class QueryService {
    private final DirectQueryExecutor directExecutor;
    private final CalciteQueryExecutor calciteExecutor;
    private final ReplicationService replicationService;

    public QueryService(ArchitectureService architectureService, ReplicationService replicationService, EngineManager engineManager) {
        this.directExecutor = new DirectQueryExecutor(architectureService, engineManager);
        this.calciteExecutor = new CalciteQueryExecutor(architectureService, replicationService, engineManager);
        this.replicationService = replicationService;
    }

    public QueryResponse execute(QueryRequest request) {
        long started = System.nanoTime();
        QueryResponse response = executeInternal(request);
        double latencyMs = Math.round((System.nanoTime() - started) / 100_000.0) / 10.0;
        return response.withLatency(latencyMs);
    }

    private QueryResponse executeInternal(QueryRequest request) {
        if (request == null || request.query() == null || request.query().isBlank()) {
            throw new IllegalArgumentException("Query must not be empty");
        }
        String query = request.query().trim();

        if (SqlTableExtractor.isTransactional(query) || request.acceptableFreshness() == null) {
            // the transactional queries will anyway be routed to the primary
            return executeDirectPath(request, query);
        }
        return calciteExecutor.execute(request);
    }

    private QueryResponse executeDirectPath(QueryRequest request, String query) {
        QueryResponse response = directExecutor.execute(request);
        if (response.executed() && response.collection() != null && response.isTransactional()) {
            try {
                // the primary has been advanced
                ReplicationService.ReplicationReceipt receipt = replicationService.enqueue(response.collection(), query, response.resultedTs());
                return response.withReplication(receipt.seq(), receipt.targetCollections());
            } catch (RuntimeException e) {
                return QueryResponse.error(query, QueryPath.DIRECT,
                        "Primary query succeeded, but replication planning failed: " + e.getMessage(),
                        request.acceptableFreshness());
            }
        }
        return response;
    }
}