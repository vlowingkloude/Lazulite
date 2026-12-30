package org.lazulite.lzgraph;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

public final class LzGraphStore implements AutoCloseable {
    private final String name;
    private final Map<String, Map<Object, GraphNode>> nodesByCollection = new LinkedHashMap<>();
    private final Map<String, Map<Object, GraphEdge>> edgesByCollection = new LinkedHashMap<>();
    private long nodeSequence;
    private long edgeSequence;

    public LzGraphStore(String name) {
        this.name = name;
    }

    public String name() {
        return name;
    }

    public GraphNode createNode(Collection<String> labels, Map<String, Object> properties) {
        String collection = labels.isEmpty() ? "Node" : labels.iterator().next();
        Object key = properties.get("name");
        Map<Object, GraphNode> nodes = nodesByCollection.computeIfAbsent(collection, k -> new LinkedHashMap<>());
        if (key == null || nodes.containsKey(key)) {
            key = "n" + (++nodeSequence);
        }
        GraphNode node = new GraphNode(collection, key, new LinkedHashSet<>(labels), new LinkedHashMap<>(properties));
        nodes.put(key, node);
        return node;
    }

    public GraphEdge createEdge(String type, Collection<String> labels,
                                GraphNode source, GraphNode target, Map<String, Object> properties) {
        if (source == null || target == null) {
            throw new IllegalArgumentException("cannot create edge without both endpoints");
        }
        String collection = type == null || type.isBlank() ? "EDGE" : type;
        Object key = "e" + (++edgeSequence);
        GraphEdge edge = new GraphEdge(collection, key, type, new LinkedHashSet<>(labels), source, target, new LinkedHashMap<>(properties));
        edgesByCollection.computeIfAbsent(collection, k -> new LinkedHashMap<>()).put(key, edge);
        return edge;
    }

    @Override
    public void close() {
        nodesByCollection.clear();
        edgesByCollection.clear();
    }

    public List<GraphNode> allNodes() {
        List<GraphNode> nodes = new ArrayList<>();
        nodesByCollection.values().forEach(m -> nodes.addAll(m.values()));
        return nodes;
    }

    public List<GraphEdge> allEdges() {
        List<GraphEdge> edges = new ArrayList<>();
        edgesByCollection.values().forEach(m -> edges.addAll(m.values()));
        return edges;
    }

    public String toString() {
        return "In Memory Lazulite Graph Engine " + name + ". nodes = " + allNodes().size() + " edges = " + allEdges().size();
    }
}