package org.lazulite.architecture;

import java.util.*;

import org.lazulite.architecture.ArchitectureModels.*;
import org.lazulite.engines.EngineManager;
import org.lazulite.lzgraph.GraphEdge;
import org.lazulite.lzgraph.GraphNode;
import org.lazulite.lzgraph.LzGraphEngine;
import org.lazulite.lzgraph.LzGraphStore;

public final class ArchitectureService {
    private final ArchitectureApplier applier;
    private final EngineManager engineManager;
    private LzGraphStore graph = new LzGraphStore("architecture");
    private LzGraphEngine engine = new LzGraphEngine(graph);
    private long version;
    private ApplyReport lastApplyReport;
    private ArchitectureSnapshot cachedSnapshot = null;
    private long snapshotVersion;

    public ArchitectureService(EngineManager engineManager) {
        this.engineManager = engineManager;
        this.applier = new ArchitectureApplier(engineManager);
    }

    public synchronized ArchitectureSubmitResponse submit(String cypher, boolean replace) {
        if (cypher == null || cypher.isBlank()) {
            throw new IllegalArgumentException("Cypher script must not be empty");
        }
        if (replace) {
            reset();
        }
        engine.executeScript(cypher);
        version++;
        return new ArchitectureSubmitResponse(snapshot(), lastApplyReport);
    }

    public synchronized ArchitectureSnapshot snapshot() {
        if (cachedSnapshot != null && snapshotVersion == version) {
            return cachedSnapshot;
        }
        List<StoreNode> stores = new ArrayList<>();
        Set<String> availableTypes = new LinkedHashSet<>();
        List<CollectionNode> collections = new ArrayList<>();
        List<RelationshipEdge> relationships = new ArrayList<>();
        List<ForeignKeyConstraint> constraints = new ArrayList<>();

        for (GraphNode node : graph.allNodes()) {
            String name = name(node);
            if (node.hasLabel("Database")) {
                availableTypes.add(storeType(node));
                stores.add(new StoreNode(name, storeType(node), new LinkedHashMap<>(node.properties())));
            }
            if (node.hasLabel("Collection")) {
                collections.add(new CollectionNode(
                        name,
                        collectionKind(node),
                        sortedLabels(node),
                        new LinkedHashMap<>(node.properties()),
                        null,
                        Role.NONE,
                        SyncState.of()
                ));
            }
        }

        Map<String, String> collectionStores = new LinkedHashMap<>();
        for (GraphEdge edge : graph.allEdges()) {
            relationships.add(new RelationshipEdge(
                    edge.type(),
                    name(edge.source()),
                    name(edge.target()),
                    new LinkedHashMap<>(edge.properties())
            ));
            if ("StoresOn".equals(edge.type())) {
                collectionStores.put(name(edge.source()), name(edge.target()));
            } else if ("Refers".equals(edge.type())) {
                String sourceTable = (String) edge.source().key();
                String targetTable = (String) edge.target().key();
                if (edge.properties().get("fields_dst") instanceof List<?> targetFields &&
                        edge.properties().get("fields_src") instanceof List<?> sourceFields) {
                    assert targetFields.size() == sourceFields.size();
                    for (int i = 0; i < sourceFields.size(); i++) {
                        constraints.add(new ForeignKeyConstraint(sourceTable, targetTable, (String) sourceFields.get(i), (String) targetFields.get(i)));
                    }
                }
            }
        }

        List<CollectionNode> withStores = new ArrayList<>();
        for (CollectionNode collection : collections) {
            String storeName = collectionStores.get(collection.name());
            withStores.add(new CollectionNode(
                    collection.name(),
                    collection.kind(),
                    collection.labels(),
                    collection.properties(),
                    storeName,
                    role(collection.name(), graph),
                    SyncState.of(collection.freshnessState().getCurrentTs())
            ));
        }
        withStores.sort(Comparator.comparing(CollectionNode::name));
        stores.sort(Comparator.comparing(StoreNode::name));
        relationships.sort(Comparator
                .comparing(RelationshipEdge::type)
                .thenComparing(RelationshipEdge::source)
                .thenComparing(RelationshipEdge::target));

        cachedSnapshot = new ArchitectureSnapshot(version, List.copyOf(stores), Set.copyOf(availableTypes), List.copyOf(withStores), List.copyOf(relationships), List.copyOf(constraints));
        snapshotVersion = version;
        return cachedSnapshot;
    }

    public synchronized ApplyReport apply() {
        ArchitectureSnapshot snapshot = snapshot();
        lastApplyReport = applier.apply(snapshot);
        return lastApplyReport;
    }

    public synchronized void reset() {
        graph.close();
        graph = new LzGraphStore("architecture");
        engine = new LzGraphEngine(graph);
        lastApplyReport = null;
    }

    public synchronized void close() {
        engineManager.close();
    }

    private static String name(GraphNode node) {
        Object name = node.get("name");
        return name == null ? String.valueOf(node.key()) : String.valueOf(name);
    }

    private static String storeType(GraphNode node) {
        Object type = node.get("type");
        return type == null ? "unknown" : String.valueOf(type);
    }

    private static String collectionKind(GraphNode node) {
        if (node.hasLabel("Node")) {
            return "NODE";
        }
        if (node.hasLabel("Edge")) {
            return "EDGE";
        }
        return "TABLE";
    }

    private static List<String> sortedLabels(GraphNode node) {
        return node.labels().stream().sorted().toList();
    }

    private static Role role(String collectionName, LzGraphStore graph) {
        boolean hasOutgoingReplication = false;
        boolean hasIncomingReplication = false;
        Role secondaryRole = Role.NONE;

        for (GraphEdge edge : graph.allEdges()) {
            if (!"ReplicatesTo".equals(edge.type())) {
                continue;
            }
            String source = name(edge.source());
            String target = name(edge.target());
            if (collectionName.equals(source)) {
                hasOutgoingReplication = true;
            }
            if (collectionName.equals(target)) {
                hasIncomingReplication = true;
                if ("undirected".equalsIgnoreCase(String.valueOf(edge.get("direction")))) {
                    secondaryRole = Role.PROMOTABLE_SECONDARY;
                } else if (secondaryRole != Role.PROMOTABLE_SECONDARY) {
                    secondaryRole = Role.SECONDARY;
                }
            }
        }

        if (hasOutgoingReplication && !hasIncomingReplication) {
            return Role.PRIMARY;
        }
        if (hasIncomingReplication) {
            return secondaryRole;
        }
        return Role.NONE;
    }
}