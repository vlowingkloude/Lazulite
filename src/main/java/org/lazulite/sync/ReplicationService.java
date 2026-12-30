package org.lazulite.sync;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.lazulite.architecture.ArchitectureModels.ArchitectureSnapshot;
import org.lazulite.architecture.ArchitectureModels.CollectionNode;
import org.lazulite.architecture.ArchitectureModels.RelationshipEdge;
import org.lazulite.architecture.ArchitectureModels.StoreNode;
import org.lazulite.architecture.ArchitectureService;
import org.lazulite.engines.Engine;
import org.lazulite.engines.EngineManager;

public final class ReplicationService implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(ReplicationService.class);

    public record ReplicationReceipt(long seq, List<String> targetCollections) {}

    public record ReplicationJob(
            String targetCollection,
            StoreNode targetStore,
            String sql,
            Map<String, Object> params,
            long ts,
            String priority,
            CollectionNode targetCollectionNode
    ) {}

    private final ArchitectureService architectureService;
    private final EngineManager engineManager;
    private final Map<String, ExecutorService> priorityExecutors = new ConcurrentHashMap<>();
    private final Map<String, String> lastErrors = new ConcurrentHashMap<>();
    private final Set<String> disabledCollections = ConcurrentHashMap.newKeySet();

    public ReplicationService(ArchitectureService architectureService, EngineManager engineManager) {
        this.architectureService = architectureService;
        this.engineManager = engineManager;
        for (String priority : List.of("high", "medium", "low")) {
            // avoid slow tasks blocking all the workers
            priorityExecutors.put(priority, newSinglePriorityExecutor(priority));
        }
    }

    public ReplicationReceipt enqueue(String sourceCollection, String sql, long ts) {
        List<ReplicationJob> jobs = plan(sourceCollection, sql, ts);
        for (ReplicationJob job : jobs) {
            priorityExecutors.getOrDefault(job.priority(), priorityExecutors.get("medium"))
                    .submit(() -> apply(job));
        }
        return new ReplicationReceipt(ts, jobs.stream().map(ReplicationJob::targetCollection).toList());
    }

    public List<String> collectionNames() {
        List<String> result = new ArrayList<>();
        for (CollectionNode collection : architectureService.snapshot().collections()) {
            result.add(collection.name());
        }
        return result;
    }

    public boolean isFresh(ArchitectureSnapshot snapshot, String collection, long allowedLag) {
        CollectionNode node = snapshot.collections().stream()
                .filter(c -> c.name().equalsIgnoreCase(collection)).findFirst().orElseThrow();
        long targetFreshness = node.freshnessState().getCurrentTs();
        List<Long> sourceFreshnessStates = new ArrayList<>();
        for (RelationshipEdge edge : snapshot.relationships()) {
            if (edge.target().equalsIgnoreCase(collection)) {
                sourceFreshnessStates.add(
                        snapshot.collections().stream()
                                .filter(c -> c.name().equalsIgnoreCase(edge.source())).findFirst().orElseThrow().freshnessState().getCurrentTs()
                );
            }
        }
        for (long sourceFreshness : sourceFreshnessStates) {
            if (sourceFreshness - targetFreshness > allowedLag) {
                return false;
            }
        }
        return true;
    }

    public Map<String, String> lastErrors() {
        return Map.copyOf(lastErrors);
    }

    public void disable(String collection) {
        if (collection != null && !collection.isBlank()) {
            disabledCollections.add(collection.toLowerCase(Locale.ROOT));
        }
    }

    public Set<String> disabledCollections() {
        return Set.copyOf(disabledCollections);
    }

    @Override
    public void close() {
        priorityExecutors.values().forEach(ExecutorService::shutdown);
    }

    private static ExecutorService newSinglePriorityExecutor(String priority) {
        return Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "lazulite-replication-" + priority);
            thread.setDaemon(true);
            return thread;
        });
    }

    private List<ReplicationJob> plan(String sourceCollection, String sql, long ts) {
        ArchitectureSnapshot snapshot = architectureService.snapshot();
        List<ReplicationJob> jobs = new ArrayList<>();
        GraphProjectionPlanner graphProjectionPlanner = new GraphProjectionPlanner();
        for (RelationshipEdge edge : snapshot.relationships()) {
            if (!edge.source().equalsIgnoreCase(sourceCollection)) {
                continue;
            }
            if (isDisabled(edge.target())) {
                continue;
            }
            if (!isIncremental(edge)) {
                // todo: full_rebuild is not supported yet
                lastErrors.put(edge.target(), "Unsupported sync_policy for " + edge.type() + ": " + edge.properties().get("sync_policy"));
                continue;
            }
            if ("ReplicatesTo".equals(edge.type())) {
                CollectionNode targetCollection = findCollection(snapshot, edge.target());
                StoreNode targetStore = findStore(snapshot, targetCollection.storeName());
                ReplicationSqlRewriter rewriter = new ReplicationSqlRewriter(
                        sourceCollection,
                        targetCollection.name(),
                        stringList(edge.properties().get("fields_src")),
                        stringList(edge.properties().get("fields_dst"))
                );
                String rewrittenSql = rewriter.rewrite(sql);
                jobs.add(new ReplicationJob(targetCollection.name(), targetStore, rewrittenSql, Map.of(), ts, priority(edge), targetCollection));
            } else if ("ProjectsOn".equals(edge.type())) {
                CollectionNode targetCollection = findCollection(snapshot, edge.target());
                StoreNode targetStore = findStore(snapshot, targetCollection.storeName());
                for (GraphProjectionPlanner.GraphStatement statement : graphProjectionPlanner.plan(sql, targetCollection, edge)) {
                    jobs.add(new ReplicationJob(targetCollection.name(), targetStore, statement.cypher(), statement.params(), ts, priority(edge), targetCollection));
                }
            }
        }
        return jobs;
    }

    private void apply(ReplicationJob job) {
        try {
            Engine engine = engineManager.get(job.targetStore());
            engine.execute(job.sql(), job.params() == null ? Map.of() : job.params());
            job.targetCollectionNode.freshnessState().markAppliedAt(job.ts());
            lastErrors.remove(job.targetCollection());
        } catch (RuntimeException e) {
            lastErrors.put(job.targetCollection(), e.getMessage());
            log.warn("Failed to apply replication job ts={} target={}: {}", job.ts(), job.targetCollection(), e.getMessage());
        }
    }

    private boolean isDisabled(String collection) {
        return collection != null && disabledCollections.contains(collection.toLowerCase(Locale.ROOT));
    }

    private static boolean isIncremental(RelationshipEdge edge) {
        Object policy = edge.properties().get("sync_policy");
        return policy == null || "incremental".equalsIgnoreCase(String.valueOf(policy));
    }

    private static String priority(RelationshipEdge edge) {
        Object priority = edge.properties().get("priority");
        if (priority == null) {
            return "medium";
        }
        String value = String.valueOf(priority).toLowerCase(Locale.ROOT);
        return switch (value) {
            case "high", "medium", "low" -> value;
            default -> "medium";
        };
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

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }
}