package org.lazulite.lzgraph;

import java.util.Map;
import java.util.Set;

public record GraphNode(
        String collection,
        Object key,
        Set<String> labels,
        Map<String, Object> properties
) {
    public GraphNode {
        labels = Set.copyOf(labels);
        properties = Map.copyOf(properties);
    }

    public Object get(String property) {
        return properties.get(property);
    }

    public boolean hasLabel(String label) {
        return labels.contains(label);
    }
}