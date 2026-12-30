package org.lazulite.query;

import java.util.*;

import org.lazulite.architecture.ArchitectureModels.ArchitectureSnapshot;
import org.lazulite.architecture.ArchitectureModels.CollectionNode;
import org.lazulite.architecture.ArchitectureModels.RelationshipEdge;
import org.lazulite.architecture.ArchitectureModels.StoreNode;
import org.lazulite.architecture.ArchitectureService;
import org.lazulite.engines.EngineManager;
import org.lazulite.engines.EngineResult;
import org.lazulite.query.QueryModels.QueryPath;
import org.lazulite.query.QueryModels.QueryRequest;
import org.lazulite.query.QueryModels.QueryResponse;
import org.lazulite.sync.ReplicationService;

public final class CalciteQueryExecutor implements QueryExecutor {
    private final ArchitectureService architectureService;
    private final ReplicationService replicationService;
    private final EngineManager engineManager;
    private final GraphQueryTranslator graphTranslator = new GraphQueryTranslator();

    public CalciteQueryExecutor(ArchitectureService architectureService, ReplicationService replicationService, EngineManager engineManager) {
        this.architectureService = architectureService;
        this.replicationService = replicationService;
        this.engineManager = engineManager;
    }

    @Override
    public QueryResponse execute(QueryRequest request) {
        String sql = request.query() == null ? "" : request.query().trim();
        Long freshness = request.acceptableFreshness();
        try {
            QueryType type = QueryClassifier.classify(sql);
            ArchitectureSnapshot snapshot = architectureService.snapshot();
            long allowedLag = freshness == null ? 0 : Math.abs(freshness);

            if (type == QueryType.GRAPH_LIKE && architectureService.snapshot().isGraphEngineAvailable()) {
                // todo: better do a more complete analysis before try... like check if columns are projected
                QueryResponse graphResponse = tryGraph(sql, freshness, snapshot, allowedLag);
                if (graphResponse != null) {
                    return graphResponse;
                }
            }
            return executeRelational(sql, freshness, snapshot, allowedLag);
        } catch (Exception e) {
            return QueryResponse.error(sql, QueryPath.QUERY_INTERFACE, e.getMessage(), freshness);
        }
    }

    private QueryResponse tryGraph(String sql, Long freshness, ArchitectureSnapshot snapshot, long allowedLag) {
        GraphQueryTranslator.GraphQuery graphQuery = graphTranslator.translate(sql, snapshot);
        if (graphQuery == null) {
            return null;
        }
        if (!replicationService.isFresh(snapshot, graphQuery.targetCollection(), allowedLag)) {
            return null;
        }
        CollectionNode targetCollection = snapshot.collections().stream()
                .filter(collection -> collection.name().equalsIgnoreCase(graphQuery.targetCollection()))
                .findFirst()
                .orElse(null);
        if (targetCollection == null) {
            return null;
        }
        StoreNode graphStore = storeByName(snapshot, targetCollection.storeName());
        if (graphStore == null) {
            return null;
        }
        EngineResult result = engineManager.get(graphStore).execute(graphQuery.cypher(), graphQuery.params());
        return response(sql, graphStore.name(), graphQuery.targetCollection(), freshness, result);
    }

    private QueryResponse executeRelational(String sql, Long freshness, ArchitectureSnapshot snapshot, long allowedLag) {
        List<String> tables = QueryClassifier.tableNames(sql);
        ReplicaPlan replicaPlan = replicaPlan(tables, snapshot, allowedLag);
        if (replicaPlan != null) {
            String rewrittenSql = rewriteTables(sql, replicaPlan.tableRewrites());
            EngineResult result = engineManager.get(replicaPlan.store()).query(rewrittenSql);
            return response(sql, replicaPlan.store().name(), replicaPlan.collectionLabel(), freshness, result);
        }

        CollectionNode primaryCollection = firstCollection(snapshot, tables);
        StoreNode primaryStore = primaryCollection == null ? null : storeByName(snapshot, primaryCollection.storeName());
        if (primaryStore == null) {
            throw new IllegalArgumentException("No store found for query tables: " + tables);
        }
        EngineResult result = engineManager.get(primaryStore).query(sql);
        return response(sql, primaryStore.name(), primaryCollection.name(), freshness, result);
    }

    private ReplicaPlan replicaPlan(List<String> tables, ArchitectureSnapshot snapshot, long allowedLag) {
        Map<String, String> rewrites = new LinkedHashMap<>();
        List<String> targetCollections = new ArrayList<>();
        StoreNode commonStore = null;

        for (String table : tables) {
            ReplicationTarget target = bestReplicationTarget(table, snapshot);
            if (target == null) {
                return null;
            }
            if (!replicationService.isFresh(snapshot, target.collection().name(), allowedLag)) {
                return null;
            }
            if (commonStore == null) {
                commonStore = target.store();
            } else if (!commonStore.name().equals(target.store().name())) {
                // Cross-store joins are not supported yet.
                return null;
            }
            rewrites.put(table, target.collection().name());
            targetCollections.add(target.collection().name());
        }
        return new ReplicaPlan(commonStore, rewrites, String.join(",", targetCollections));
    }

    private ReplicationTarget bestReplicationTarget(String table, ArchitectureSnapshot snapshot) {
        return snapshot.relationships().stream()
                .filter(edge -> edge.type().equals("ReplicatesTo") && edge.source().equalsIgnoreCase(table))
                .map(edge -> {
                    CollectionNode target = collectionByName(snapshot, edge.target());
                    StoreNode store = target == null ? null : storeByName(snapshot, target.storeName());
                    return store == null ? null : new ReplicationTarget(target, store, priorityRank(edge));
                })
                .filter(Objects::nonNull)
                .min(Comparator.comparingInt(ReplicationTarget::priority))
                .orElse(null);
    }

    private static int priorityRank(RelationshipEdge edge) {
        Object priority = edge.properties().get("priority");
        if (priority == null) {
            return 2;
        }
        return switch (String.valueOf(priority).toLowerCase(Locale.ROOT)) {
            case "high" -> 0;
            case "medium" -> 1;
            default -> 2;
        };
    }

    private static String rewriteTables(String sql, Map<String, String> tableRewrites) {
        String rewritten = sql;
        for (Map.Entry<String, String> entry : tableRewrites.entrySet()) {
            rewritten = rewritten.replaceAll("(?i)\\b" + java.util.regex.Pattern.quote(entry.getKey()) + "\\b", entry.getValue());
        }
        return rewritten;
    }

    private static CollectionNode firstCollection(ArchitectureSnapshot snapshot, List<String> tables) {
        for (String table : tables) {
            CollectionNode collection = collectionByName(snapshot, table);
            if (collection != null) {
                return collection;
            }
        }
        return null;
    }

    private static CollectionNode collectionByName(ArchitectureSnapshot snapshot, String name) {
        return snapshot.collections().stream()
                .filter(collection -> collection.name().equalsIgnoreCase(name))
                .findFirst()
                .orElse(null);
    }

    private static StoreNode storeByName(ArchitectureSnapshot snapshot, String name) {
        if (name == null) {
            return null;
        }
        return snapshot.stores().stream()
                .filter(store -> store.name().equalsIgnoreCase(name))
                .findFirst()
                .orElse(null);
    }

    private static QueryResponse response(String sql, String engine, String collection,
                                          Long freshness, EngineResult result) {
        return new QueryResponse(sql, QueryPath.QUERY_INTERFACE, true, "OK", engine, collection, freshness,
                result.columns(), result.rows(), result.updateCount(), null, false, 0L, List.of(), null, null);
    }

    private record ReplicationTarget(CollectionNode collection, StoreNode store, int priority) {}

    private record ReplicaPlan(StoreNode store, Map<String, String> tableRewrites, String collectionLabel) {}
}