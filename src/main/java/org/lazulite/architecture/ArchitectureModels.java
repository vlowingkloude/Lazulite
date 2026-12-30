package org.lazulite.architecture;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class ArchitectureModels {
    private ArchitectureModels() {}

    public enum Role {
        PRIMARY,
        SECONDARY,
        PROMOTABLE_SECONDARY,
        NONE
    }

    public record StoreNode(
            String name,
            String type,
            Map<String, Object> properties
    ) {}

    public record CollectionNode(
            String name,
            String kind,
            List<String> labels,
            Map<String, Object> properties,
            String storeName,
            Role role,
            SyncState freshnessState
    ) {}

    public record RelationshipEdge(
            String type,
            String source,
            String target,
            Map<String, Object> properties
    ) {}

    public record ForeignKeyConstraint(
            String sourceTable,
            String targetTable,
            String sourceColumn,
            String targetColumn
    ) {}

    public record ArchitectureSnapshot(
            long version,
            List<StoreNode> stores,
            Set<String> availableTypes,
            List<CollectionNode> collections,
            List<RelationshipEdge> relationships,
            List<ForeignKeyConstraint> constraints
    ) {
        public boolean isGraphEngineAvailable() {
            // hmmm, that's all we so far have anyway...
            return availableTypes.contains("neo4j");
        }
    }

    public record ArchitectureRequest(
            String cypher,
            boolean replace
    ) {}

    public record ApplyReport(
            long version,
            int createdTables,
            int clearedGraphCollections,
            List<String> statements,
            List<String> errors
    ) {}

    public record ArchitectureSubmitResponse(
            ArchitectureSnapshot architecture,
            ApplyReport lastApplyReport
    ) {}
}