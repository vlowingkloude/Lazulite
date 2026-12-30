package org.lazulite.query;

import java.util.List;
import java.util.Locale;

import org.lazulite.architecture.ArchitectureModels;
import org.lazulite.architecture.ArchitectureModels.ArchitectureSnapshot;
import org.lazulite.architecture.ArchitectureModels.CollectionNode;
import org.lazulite.architecture.ArchitectureModels.Role;
import org.lazulite.architecture.ArchitectureModels.StoreNode;
import org.lazulite.architecture.ArchitectureService;
import org.lazulite.engines.Engine;
import org.lazulite.engines.EngineManager;
import org.lazulite.engines.EngineResult;
import org.lazulite.query.QueryModels.QueryPath;
import org.lazulite.query.QueryModels.QueryRequest;
import org.lazulite.query.QueryModels.QueryResponse;

public final class DirectQueryExecutor implements QueryExecutor {
    private final ArchitectureService architectureService;
    private final EngineManager engineManager;

    public DirectQueryExecutor(ArchitectureService architectureService, EngineManager engineManager) {
        this.architectureService = architectureService;
        this.engineManager = engineManager;
    }

    @Override
    public QueryResponse execute(QueryRequest request) {
        String sql = request.query() == null ? "" : request.query().trim();
        Long freshness = request.acceptableFreshness();
        try {
            String table = SqlTableExtractor.extractTableName(sql);
            ArchitectureSnapshot snapshot = architectureService.snapshot();

            CollectionNode collection = findCollection(snapshot, table);
            if (!"TABLE".equals(collection.kind())) {
                throw new IllegalArgumentException("Direct transactional execution is only supported for tables, not " + collection.kind());
            }
            if (collection.role() == Role.SECONDARY || collection.role() == Role.PROMOTABLE_SECONDARY) {
                String primary = primaryCollection(snapshot, collection.name());
                throw new IllegalArgumentException(
                        "CUD on secondary collection '" + collection.name() + "' is not supported yet. Run it against primary collection"
                                + (primary == null ? "" : " '" + primary + "'") + " instead."
                );
            }

            StoreNode store = findStore(snapshot, collection.storeName());
            String storeType = store.type() == null ? "" : store.type().toLowerCase(Locale.ROOT);
            // todo: we need to change this to a supportsSql call
            if (!storeType.equals("postgresql") && !storeType.equals("sqlite")) {
                throw new IllegalArgumentException("Store '" + store.name() + "' (" + store.type() + ") cannot execute SQL directly");
            }

            Engine engine = engineManager.get(store);
            EngineResult result = engine.execute(sql);
            boolean isTransactional = SqlTableExtractor.isTransactional(sql);
            if (isTransactional) {
                collection.freshnessState().advance();
            }
            return new QueryResponse(
                    sql,
                    QueryPath.DIRECT,
                    true,
                    "OK",
                    store.name(),
                    collection.name(),
                    freshness,
                    result.columns(),
                    result.rows(),
                    result.updateCount(),
                    null,
                    isTransactional,
                    collection.freshnessState().getCurrentTs(),
                    List.of(),
                    null,
                    null
            );
        } catch (RuntimeException e) {
            return QueryResponse.error(sql, QueryPath.DIRECT, e.getMessage(), freshness);
        }
    }

    private static CollectionNode findCollection(ArchitectureSnapshot snapshot, String name) {
        return snapshot.collections().stream()
                .filter(collection -> collection.name().equalsIgnoreCase(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Collection not found: " + name));
    }

    private static StoreNode findStore(ArchitectureSnapshot snapshot, String name) {
        if (name == null) {
            throw new IllegalArgumentException("Collection is not assigned to a store");
        }
        return snapshot.stores().stream()
                .filter(store -> store.name().equalsIgnoreCase(name))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Store not found: " + name));
    }

    private static String primaryCollection(ArchitectureSnapshot snapshot, String secondaryName) {
        return snapshot.relationships().stream()
                .filter(edge -> edge.type().equals("ReplicatesTo") && edge.target().equalsIgnoreCase(secondaryName))
                .map(ArchitectureModels.RelationshipEdge::source)
                .findFirst()
                .orElse(null);
    }
}