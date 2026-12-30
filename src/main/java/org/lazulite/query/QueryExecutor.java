package org.lazulite.query;

import org.lazulite.query.QueryModels.QueryRequest;
import org.lazulite.query.QueryModels.QueryResponse;

public interface QueryExecutor {
    QueryResponse execute(QueryRequest request);
}