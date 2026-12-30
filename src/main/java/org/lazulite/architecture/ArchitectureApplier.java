package org.lazulite.architecture;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.lazulite.architecture.ArchitectureModels.*;
import org.lazulite.engines.Engine;
import org.lazulite.engines.EngineManager;

public final class ArchitectureApplier {
    private final EngineManager engineManager;

    public ArchitectureApplier(EngineManager engineManager) {
        this.engineManager = engineManager;
    }

    public ApplyReport apply(ArchitectureSnapshot snapshot) {
        List<String> statements = new ArrayList<>();
        List<String> errors = new ArrayList<>();
        int createdTables = 0;
        int clearedGraphCollections = 0;

        Map<String, StoreNode> stores = new LinkedHashMap<>();
        for (StoreNode store : snapshot.stores()) {
            stores.put(store.name(), store);
        }

        for (CollectionNode collection : snapshot.collections()) {
            try {
                StoreNode store = stores.get(collection.storeName());
                if (store == null) {
                    errors.add("Collection " + collection.name() + " has no store (StoresOn)");
                    continue;
                }
                switch (collection.kind()) {
                    case "TABLE" -> createdTables += createTable(store, collection, statements, errors, snapshot.constraints());
                    case "NODE", "EDGE" -> clearedGraphCollections += clearGraphCollection(store, collection, statements, errors);
                    default -> errors.add("Unsupported collection kind " + collection.kind() + " for " + collection.name());
                }
            } catch (RuntimeException e) {
                errors.add("Failed to apply " + collection.name() + ": " + e.getMessage());
            }
        }

        return new ApplyReport(snapshot.version(), createdTables, clearedGraphCollections, List.copyOf(statements), List.copyOf(errors));
    }

    private int createTable(StoreNode store, CollectionNode collection, List<String> statements, List<String> errors, List<ForeignKeyConstraint> constraints) {
        String type = store.type() == null ? "" : store.type().toLowerCase(Locale.ROOT);
        if (!type.equals("postgresql") && !type.equals("sqlite")) {
            errors.add("Store " + store.name() + " (" + store.type() + ") cannot host table " + collection.name());
            return 0;
        }

        List<String> fields = stringList(collection.properties().get("fields"));
        List<String> types = stringList(collection.properties().get("types"));
        List<String> pk = stringList(collection.properties().get("pk"));

        if (fields.isEmpty()) {
            errors.add("Table " + collection.name() + " has no fields");
            return 0;
        }
        if (fields.size() != types.size()) {
            errors.add("Table " + collection.name() + " field/type count mismatch");
            return 0;
        }

        String drop = "DROP TABLE IF EXISTS " + quote(collection.name())
                + (type.equals("postgresql") ? " CASCADE" : "");
        execute(store, drop, statements, errors);

        StringBuilder ddl = new StringBuilder("CREATE TABLE ").append(quote(collection.name())).append(" (");
        for (int i = 0; i < fields.size(); i++) {
            if (i > 0) {
                ddl.append(", ");
            }
            ddl.append(quote(fields.get(i))).append(' ').append(sqlType(type, types.get(i)));
        }
        if (!pk.isEmpty()) {
            ddl.append(", PRIMARY KEY (");
            for (int i = 0; i < pk.size(); i++) {
                if (i > 0) {
                    ddl.append(", ");
                }
                ddl.append(quote(pk.get(i)));
            }
            ddl.append(')');
        }
        if (!constraints.isEmpty()) {
            for (ForeignKeyConstraint constraint : constraints) {
                if (constraint.sourceTable().equals(collection.name())) {
                    ddl.append(", ");
                    ddl.append("FOREIGN KEY (");
                    ddl.append(constraint.sourceColumn());
                    ddl.append(") REFERENCES ");
                    ddl.append(constraint.targetTable());
                    ddl.append(" (");
                    ddl.append(constraint.targetColumn());
                    ddl.append(") ");
                }
            }
        }
        ddl.append(')');
        execute(store, ddl.toString(), statements, errors);
        return 1;
    }

    private int clearGraphCollection(StoreNode store, CollectionNode collection, List<String> statements, List<String> errors) {
        String type = store.type() == null ? "" : store.type().toLowerCase(Locale.ROOT);
        if (!type.equals("neo4j")) {
            errors.add("Store " + store.name() + " (" + store.type() + ") cannot host graph collection " + collection.name());
            return 0;
        }

        try {
            Engine engine = engineManager.get(store);
            if ("NODE".equals(collection.kind())) {
                List<String> labels = stringList(collection.properties().get("labels"));
                if (labels.isEmpty()) {
                    errors.add("Node collection " + collection.name() + " has no labels");
                    return 0;
                }
                for (String label : labels) {
                    String cypher = "MATCH (n:" + escapeLabel(label) + ") DETACH DELETE n";
                    engine.execute(cypher);
                    statements.add(cypher);
                }
            } else {
                Object edgeLabel = collection.properties().get("edge_label");
                if (edgeLabel == null) {
                    errors.add("Edge collection " + collection.name() + " has no edge_label");
                    return 0;
                }
                String cypher = "MATCH ()-[r:" + escapeLabel(String.valueOf(edgeLabel)) + "]->() DELETE r";
                engine.execute(cypher);
                statements.add(cypher);
            }
        } catch (RuntimeException e) {
            errors.add("Failed to clear graph collection " + collection.name() + ": " + e.getMessage());
            return 0;
        }
        return 1;
    }

    private void execute(StoreNode store, String statement, List<String> statements, List<String> errors) {
        try {
            engineManager.get(store).execute(statement);
            statements.add(statement);
        } catch (RuntimeException e) {
            errors.add("Statement failed: " + statement + " -> " + e.getMessage());
        }
    }

    private static String sqlType(String storeType, String fieldType) {
        String t = fieldType == null ? "string" : fieldType.toLowerCase(Locale.ROOT);
        return switch (t) {
            case "bigint", "long", "int8" -> "BIGINT";
            case "integer", "int", "int2", "int4", "smallint" -> "INTEGER";
            case "double", "float", "float4", "float8", "real" -> storeType.equals("sqlite") ? "REAL" : "DOUBLE PRECISION";
            case "boolean", "bool" -> storeType.equals("sqlite") ? "INTEGER" : "BOOLEAN";
            default -> "TEXT";
        };
    }

    private static String quote(String identifier) {
        if (identifier.matches("[a-zA-Z_][a-zA-Z0-9_]*")) {
            return identifier;
        }
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static String escapeLabel(String label) {
        return "`" + label.replace("`", "``") + "`";
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return new ArrayList<>();
    }
}