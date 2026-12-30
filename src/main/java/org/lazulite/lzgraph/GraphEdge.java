package org.lazulite.lzgraph;

import java.util.Map;
import java.util.Set;

public record GraphEdge(
        String collection,
        Object key,
        String type,
        Set<String> labels,
        GraphNode source,
        GraphNode target,
        Map<String, Object> properties
) {
    public GraphEdge {
        labels = Set.copyOf(labels);
        properties = Map.copyOf(properties);
    }

    public Object get(String property) {
        return properties.get(property);
    }
}