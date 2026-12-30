package org.lazulite.engines;

import java.util.Locale;

import org.lazulite.architecture.ArchitectureModels.StoreNode;

public final class EngineFactory {
    public static Engine open(StoreNode store) {
        String type = store.type() == null ? "" : store.type().toLowerCase(Locale.ROOT);
        return switch (type) {
            case "postgresql", "sqlite" -> new JdbcEngine(store);
            case "neo4j" -> new Neo4jEngine(store);
            default -> throw new IllegalArgumentException("Unsupported engine type: " + store.type());
        };
    }
}