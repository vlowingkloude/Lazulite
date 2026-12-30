package org.lazulite.ingest;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Session;

import org.lazulite.architecture.ArchitectureModels.ArchitectureSnapshot;
import org.lazulite.architecture.ArchitectureModels.CollectionNode;
import org.lazulite.architecture.ArchitectureModels.RelationshipEdge;
import org.lazulite.architecture.ArchitectureModels.StoreNode;
import org.lazulite.architecture.ArchitectureService;
import org.lazulite.ingest.IngestModels.CollectionIngestResult;
import org.lazulite.ingest.IngestModels.IngestReport;

// for prefilling ldbc data, the arch is assumed..
public final class IngestService {
    private static final int JDBC_BATCH_SIZE = 5000;
    private static final int NEO4J_BATCH_SIZE = 10000;

    private static final String PERSON_FILE = "person_0_0.csv";
    private static final String KNOWS_FILE = "person_knows_person_0_0.csv";

    private static final String ID_FIELD = "id";
    private static final String SRC_FIELD = "id_src";
    private static final String DST_FIELD = "id_dst";
    private static final String CREATION_DATE_FIELD = "creationDate";

    private final ArchitectureService architectureService;

    public IngestService(ArchitectureService architectureService) {
        this.architectureService = architectureService;
    }

    public synchronized IngestReport ingest(String requestedPath) {
        long started = System.nanoTime();
        if (requestedPath == null || requestedPath.isBlank()) {
            throw new IllegalArgumentException("Dataset path must not be empty");
        }
        Path dynamicDir = resolveDynamicDir(requestedPath);
        Path personCsv = dynamicDir.resolve(PERSON_FILE);
        Path knowsCsv = dynamicDir.resolve(KNOWS_FILE);
        if (!Files.isRegularFile(personCsv)) {
            throw new IllegalArgumentException("Person CSV not found: " + personCsv);
        }
        if (!Files.isRegularFile(knowsCsv)) {
            throw new IllegalArgumentException("Knows CSV not found: " + knowsCsv);
        }

        ArchitectureSnapshot snapshot = architectureService.snapshot();
        Map<String, StoreNode> stores = new LinkedHashMap<>();
        for (StoreNode store : snapshot.stores()) {
            stores.put(store.name(), store);
        }

        List<String> errors = new ArrayList<>();
        List<LoadUnit> units = plan(snapshot, stores, personCsv, errors);
        List<CollectionIngestResult> results = new ArrayList<>();

        Map<String, Connection> connections = new LinkedHashMap<>();
        Map<String, Driver> drivers = new LinkedHashMap<>();
        Map<String, String> storeClearErrors = new HashMap<>();

        try {
            clearStores(units, connections, storeClearErrors, errors);

            for (LoadUnit unit : units) {
                long unitStarted = System.nanoTime();
                String collectionName = unit.collection().name();
                String kind = unit.collection().kind();
                String storeName = unit.store().name();
                String clearError = storeClearErrors.get(storeName);
                if (clearError != null) {
                    results.add(new CollectionIngestResult(collectionName, kind, storeName, 0, elapsedMs(unitStarted), clearError));
                    continue;
                }
                try {
                    long rows = switch (unit.phase()) {
                        case 0, 1 -> loadTable(unit, connections, personCsv, knowsCsv);
                        case 2 -> loadNodeCollection(unit, snapshot, drivers, personCsv);
                        case 3 -> loadEdgeCollection(unit, drivers, knowsCsv);
                        default -> throw new IllegalArgumentException("Unknown load phase: " + unit.phase());
                    };
                    results.add(new CollectionIngestResult(collectionName, kind, storeName, rows, elapsedMs(unitStarted), null));
                    System.out.printf(Locale.ROOT, "Ingested %s (%s) into %s: %,d rows (%.1f ms)%n",
                            collectionName, kind, storeName, rows, elapsedMs(unitStarted));
                } catch (RuntimeException | IOException | SQLException e) {
                    String message = e.getMessage() == null ? e.toString() : e.getMessage();
                    results.add(new CollectionIngestResult(collectionName, kind, storeName, 0, elapsedMs(unitStarted), message));
                    errors.add(collectionName + ": " + message);
                    Connection connection = connections.get(storeName);
                    if (connection != null) {
                        try {
                            connection.rollback();
                        } catch (SQLException ignored) {
                        }
                    }
                }
            }
        } finally {
            for (Connection connection : connections.values()) {
                try {
                    connection.close();
                } catch (SQLException ignored) {
                }
            }
            for (Driver driver : drivers.values()) {
                driver.close();
            }
        }

        return new IngestReport(dynamicDir.toString(), List.copyOf(results), List.copyOf(errors), elapsedMs(started));
    }

    private record LoadUnit(CollectionNode collection, StoreNode store, int phase) {}

    private List<LoadUnit> plan(ArchitectureSnapshot snapshot, Map<String, StoreNode> stores, Path personCsv, List<String> errors) {
        Set<String> personColumns = readHeader(personCsv).stream()
                .map(column -> column.toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        Set<String> knowsColumns = Set.of(ID_FIELD, SRC_FIELD, DST_FIELD, CREATION_DATE_FIELD);
        List<LoadUnit> units = new ArrayList<>();

        for (CollectionNode collection : snapshot.collections()) {
            StoreNode store = stores.get(collection.storeName());
            if (store == null) {
                errors.add(collection.name() + ": no store assigned (StoresOn)");
                continue;
            }
            try {
                switch (collection.kind()) {
                    case "TABLE" -> {
                        List<String> fields = stringList(collection.properties().get("fields")).stream()
                                .map(field -> field.toLowerCase(Locale.ROOT)).toList();
                        if (fields.contains(SRC_FIELD) && fields.contains(DST_FIELD)) {
                            if (!knowsColumns.containsAll(fields)) {
                                throw new IllegalArgumentException("Fields do not match LDBC knows data: " + fields);
                            }
                            units.add(new LoadUnit(collection, store, 1));
                        } else if (!fields.isEmpty() && personColumns.containsAll(fields)) {
                            units.add(new LoadUnit(collection, store, 0));
                        } else {
                            throw new IllegalArgumentException("Fields do not match LDBC person data: " + fields);
                        }
                    }
                    case "NODE" -> units.add(new LoadUnit(collection, store, 2));
                    case "EDGE" -> units.add(new LoadUnit(collection, store, 3));
                    default -> throw new IllegalArgumentException("Unsupported collection kind: " + collection.kind());
                }
            } catch (RuntimeException e) {
                errors.add(collection.name() + ": " + e.getMessage());
            }
        }
        units.sort(Comparator.comparingInt(LoadUnit::phase)
                .thenComparing(unit -> unit.collection().name().toLowerCase(Locale.ROOT)));
        return units;
    }

    private void clearStores(
            List<LoadUnit> units,
            Map<String, Connection> connections,
            Map<String, String> storeClearErrors,
            List<String> errors) {
        Map<String, List<LoadUnit>> tablesByStore = new LinkedHashMap<>();
        for (LoadUnit unit : units) {
            if (unit.phase() == 0 || unit.phase() == 1) {
                tablesByStore.computeIfAbsent(unit.store().name(), key -> new ArrayList<>()).add(unit);
            }
        }
        for (Map.Entry<String, List<LoadUnit>> entry : tablesByStore.entrySet()) {
            StoreNode store = entry.getValue().getFirst().store();
            try {
                Connection connection = connection(store, connections);
                clearTables(store, entry.getValue(), connection);
            } catch (RuntimeException | SQLException e) {
                String message = "Failed to clear store " + store.name() + ": " + e.getMessage();
                storeClearErrors.put(store.name(), message);
                errors.add(message);
            }
        }
    }

    private void clearTables(StoreNode store, List<LoadUnit> units, Connection connection) throws SQLException {
        String storeType = requireRelationalStore(store);
        try (Statement statement = connection.createStatement()) {
            if (storeType.equals("postgresql")) {
                List<String> tableNames = units.stream().map(unit -> quote(unit.collection().name())).toList();
                statement.execute("TRUNCATE TABLE " + String.join(", ", tableNames));
            } else {
                // SQLite: delete knows-like tables before the tables they reference.
                List<LoadUnit> reversed = new ArrayList<>(units);
                reversed.sort(Comparator.comparingInt(LoadUnit::phase).reversed());
                for (LoadUnit unit : reversed) {
                    statement.executeUpdate("DELETE FROM " + quote(unit.collection().name()));
                }
            }
        }
        connection.commit();
    }

    private long loadTable(LoadUnit unit, Map<String, Connection> connections, Path personCsv, Path knowsCsv)
            throws IOException, SQLException {
        CollectionNode collection = unit.collection();
        StoreNode store = unit.store();
        Connection connection = connection(store, connections);

        List<String> fields = stringList(collection.properties().get("fields"));
        List<String> types = stringList(collection.properties().get("types"));
        if (fields.isEmpty()) {
            throw new IllegalArgumentException("Table " + collection.name() + " has no fields");
        }
        String sql = "INSERT INTO " + quote(collection.name())
                + " (" + fields.stream().map(IngestService::quote).collect(Collectors.joining(", ")) + ")"
                + " VALUES (" + fields.stream().map(field -> "?").collect(Collectors.joining(", ")) + ")";

        Path csv = unit.phase() == 0 ? personCsv : knowsCsv;
        long count = 0;
        try (BufferedReader reader = Files.newBufferedReader(csv, StandardCharsets.UTF_8);
             PreparedStatement statement = connection.prepareStatement(sql)) {
            Map<String, Integer> header = headerIndex(reader.readLine());
            long sequence = 0;
            int inBatch = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                String[] values = line.split("\\|", -1);
                if (unit.phase() == 0) {
                    for (int i = 0; i < fields.size(); i++) {
                        String field = fields.get(i);
                        Integer index = header.get(field);
                        if (index == null || index >= values.length) {
                            throw new IllegalArgumentException("CSV column not found for field " + field + ": " + csv);
                        }
                        statement.setObject(i + 1, convertValue(values[index], typeAt(types, i)));
                    }
                } else {
                    sequence++;
                    for (int i = 0; i < fields.size(); i++) {
                        String field = fields.get(i).toLowerCase(Locale.ROOT);
                        String raw = knowsValue(field, values, header, sequence);
                        statement.setObject(i + 1, convertValue(raw, typeAt(types, i)));
                    }
                }
                statement.addBatch();
                count++;
                inBatch++;
                if (inBatch >= JDBC_BATCH_SIZE) {
                    statement.executeBatch();
                    connection.commit();
                    inBatch = 0;
                }
            }
            if (inBatch > 0) {
                statement.executeBatch();
            }
            connection.commit();
        }
        return count;
    }

    private Connection connection(StoreNode store, Map<String, Connection> connections) throws SQLException {
        Connection existing = connections.get(store.name());
        if (existing != null) {
            return existing;
        }
        String storeType = requireRelationalStore(store);
        String url = String.valueOf(store.properties().getOrDefault("conn_string", ""));
        if (url.isBlank()) {
            throw new IllegalArgumentException("Store " + store.name() + " has no conn_string");
        }
        if (storeType.equals("sqlite") && !url.startsWith("jdbc:sqlite:")) {
            url = "jdbc:sqlite:" + url;
        }
        if (storeType.equals("postgresql") && !url.contains("reWriteBatchedInserts")) {
            url += (url.contains("?") ? "&" : "?") + "reWriteBatchedInserts=true";
        }
        Connection connection = DriverManager.getConnection(url);
        connection.setAutoCommit(false);
        connections.put(store.name(), connection);
        return connection;
    }

    private static String requireRelationalStore(StoreNode store) {
        String type = normalize(store.type());
        if (!type.equals("postgresql") && !type.equals("sqlite")) {
            throw new IllegalArgumentException("Store " + store.name() + " (" + store.type() + ") is not a relational store");
        }
        return type;
    }

    private long loadNodeCollection(LoadUnit unit, ArchitectureSnapshot snapshot, Map<String, Driver> drivers, Path personCsv)
            throws IOException {
        CollectionNode collection = unit.collection();
        StoreNode store = unit.store();
        Driver driver = neo4jDriver(store, drivers);
        List<String> labels = stringList(collection.properties().get("labels"));
        List<String> nodeProperties = stringList(collection.properties().get("node_properties"));
        if (labels.isEmpty()) {
            throw new IllegalArgumentException("Node collection " + collection.name() + " has no labels");
        }
        if (nodeProperties.isEmpty()) {
            throw new IllegalArgumentException("Node collection " + collection.name() + " has no node_properties");
        }
        String label = labels.getFirst();
        String keyProperty = nodeProperties.getFirst();

        PropertyMapping mapping = propertyMapping(snapshot, collection, nodeProperties);

        StringBuilder set = new StringBuilder();
        for (int i = 1; i < nodeProperties.size(); i++) {
            if (!set.isEmpty()) {
                set.append(", ");
            }
            String property = nodeProperties.get(i);
            set.append("n.").append(backtick(property)).append(" = row.").append(backtick(property));
        }
        String cypher = "UNWIND $rows AS row "
                + "MERGE (n:" + backtick(label) + " {" + backtick(keyProperty) + ": row." + backtick(keyProperty) + "})"
                + (set.isEmpty() ? "" : " SET " + set);

        try (Session session = driver.session()) {
            createNodeConstraint(session, label, keyProperty);
            session.run("MATCH (n:" + backtick(label) + ") DETACH DELETE n").consume();
        }

        long count = 0;
        try (BufferedReader reader = Files.newBufferedReader(personCsv, StandardCharsets.UTF_8);
             Session session = driver.session()) {
            Map<String, Integer> header = headerIndex(reader.readLine());
            List<Map<String, Object>> batch = new ArrayList<>(NEO4J_BATCH_SIZE);
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                String[] values = line.split("\\|", -1);
                Map<String, Object> row = new LinkedHashMap<>();
                for (String property : nodeProperties) {
                    String column = mapping.column(property);
                    Integer index = header.get(column);
                    if (index == null || index >= values.length) {
                        throw new IllegalArgumentException("CSV column not found for node property " + property + ": " + column);
                    }
                    row.put(property, convertOrInfer(values[index], mapping.type(column)));
                }
                batch.add(row);
                count++;
                if (batch.size() >= NEO4J_BATCH_SIZE) {
                    writeBatch(session, cypher, batch);
                    batch = new ArrayList<>(NEO4J_BATCH_SIZE);
                }
            }
            if (!batch.isEmpty()) {
                writeBatch(session, cypher, batch);
            }
        }
        return count;
    }

    private long loadEdgeCollection(LoadUnit unit, Map<String, Driver> drivers, Path knowsCsv)
            throws IOException {
        CollectionNode collection = unit.collection();
        StoreNode store = unit.store();
        Driver driver = neo4jDriver(store, drivers);
        Map<String, Object> properties = collection.properties();

        String edgeLabel = requiredString(properties, collection.name());
        String srcLabel = first(collection, stringList(properties.get("src_node_labels")), "src_node_labels");
        String dstLabel = first(collection, stringList(properties.get("dst_node_labels")), "dst_node_labels");
        String srcNodeProperty = first(collection, stringList(properties.get("src_node_properties")), "src_node_properties");
        String dstNodeProperty = first(collection, stringList(properties.get("dst_node_properties")), "dst_node_properties");
        String srcColumn = first(collection, stringList(properties.get("map_src_properties")), "map_src_properties");
        String dstColumn = first(collection, stringList(properties.get("map_dst_properties")), "map_dst_properties");
        List<String> edgeProperties = stringList(properties.get("edge_properties"));

        StringBuilder set = new StringBuilder();
        for (String property : edgeProperties) {
            if (!set.isEmpty()) {
                set.append(", ");
            }
            set.append("r.").append(backtick(property)).append(" = row.").append(backtick(property));
        }
        String cypher = "UNWIND $rows AS row "
                + "MATCH (src:" + backtick(srcLabel) + " {" + backtick(srcNodeProperty) + ": row.srcKey}) "
                + "MATCH (dst:" + backtick(dstLabel) + " {" + backtick(dstNodeProperty) + ": row.dstKey}) "
                + "CREATE (src)-[r:" + backtick(edgeLabel) + "]->(dst)"
                + (set.isEmpty() ? "" : " SET " + set);

        try (Session session = driver.session()) {
            session.run("MATCH ()-[r:" + backtick(edgeLabel) + "]->() DELETE r").consume();
        }

        long count = 0;
        try (BufferedReader reader = Files.newBufferedReader(knowsCsv, StandardCharsets.UTF_8);
             Session session = driver.session()) {
            Map<String, Integer> header = headerIndex(reader.readLine());
            List<Map<String, Object>> batch = new ArrayList<>(NEO4J_BATCH_SIZE);
            long sequence = 0;
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                String[] values = line.split("\\|", -1);
                sequence++;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("srcKey", inferValue(knowsValue(srcColumn.toLowerCase(Locale.ROOT), values, header, sequence)));
                row.put("dstKey", inferValue(knowsValue(dstColumn.toLowerCase(Locale.ROOT), values, header, sequence)));
                for (String property : edgeProperties) {
                    row.put(property, inferValue(knowsValue(property.toLowerCase(Locale.ROOT), values, header, sequence)));
                }
                batch.add(row);
                count++;
                if (batch.size() >= NEO4J_BATCH_SIZE) {
                    writeBatch(session, cypher, batch);
                    batch = new ArrayList<>(NEO4J_BATCH_SIZE);
                }
            }
            if (!batch.isEmpty()) {
                writeBatch(session, cypher, batch);
            }
        }
        return count;
    }

    private Driver neo4jDriver(StoreNode store, Map<String, Driver> drivers) {
        Driver existing = drivers.get(store.name());
        if (existing != null) {
            return existing;
        }
        if (!normalize(store.type()).equals("neo4j")) {
            throw new IllegalArgumentException("Store " + store.name() + " (" + store.type() + ") is not a graph store");
        }
        Object uri = store.properties().get("uri");
        Object username = store.properties().get("username");
        Object password = store.properties().get("password");
        if (uri == null || username == null || password == null) {
            throw new IllegalArgumentException("Graph store " + store.name() + " is missing uri/username/password");
        }
        Driver driver = GraphDatabase.driver(String.valueOf(uri), AuthTokens.basic(String.valueOf(username), String.valueOf(password)));
        drivers.put(store.name(), driver);
        return driver;
    }

    private static void createNodeConstraint(Session session, String label, String property) {
        String name = "lazulite_" + label.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_")
                + "_" + property.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]", "_");
        try {
            session.run("CREATE CONSTRAINT " + backtick(name) + " IF NOT EXISTS "
                    + "FOR (n:" + backtick(label) + ") REQUIRE n." + backtick(property) + " IS UNIQUE").consume();
        } catch (RuntimeException e) {
            if (!String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT).contains("already exists")) {
                throw e;
            }
        }
    }

    private static void writeBatch(Session session, String cypher, List<Map<String, Object>> rows) {
        session.executeWriteWithoutResult(tx -> tx.run(cypher, Map.of("rows", rows)).consume());
    }

    private record PropertyMapping(Map<String, String> propertyToColumn, Map<String, String> columnTypes) {
        String column(String property) {
            return propertyToColumn.getOrDefault(property, property);
        }

        String type(String column) {
            return columnTypes.get(column);
        }
    }

    private static PropertyMapping propertyMapping(
            ArchitectureSnapshot snapshot, CollectionNode collection, List<String> properties) {
        Map<String, String> propertyToColumn = new LinkedHashMap<>();
        for (String property : properties) {
            propertyToColumn.put(property, property);
        }
        Map<String, String> columnTypes = new HashMap<>();
        for (RelationshipEdge edge : snapshot.relationships()) {
            if (!"ProjectsOn".equals(edge.type()) || !edge.target().equalsIgnoreCase(collection.name())) {
                continue;
            }
            List<String> sourceFields = stringList(edge.properties().get("fields_src"));
            List<String> targetFields = stringList(edge.properties().get("fields_dst"));
            for (int i = 0; i < Math.min(sourceFields.size(), targetFields.size()); i++) {
                for (String property : properties) {
                    if (targetFields.get(i).equalsIgnoreCase(property)) {
                        propertyToColumn.put(property, sourceFields.get(i));
                    }
                }
            }
            CollectionNode sourceTable = collectionByName(snapshot, edge.source());
            if (sourceTable != null) {
                List<String> fields = stringList(sourceTable.properties().get("fields"));
                List<String> types = stringList(sourceTable.properties().get("types"));
                for (int i = 0; i < Math.min(fields.size(), types.size()); i++) {
                    columnTypes.put(fields.get(i), types.get(i));
                }
            }
        }
        return new PropertyMapping(propertyToColumn, columnTypes);
    }

    private static Path resolveDynamicDir(String requestedPath) {
        String expanded = requestedPath.trim();
        if (expanded.startsWith("~")) {
            expanded = System.getProperty("user.home") + expanded.substring(1);
        }
        Path base = Path.of(expanded).toAbsolutePath().normalize();
        if (Files.isRegularFile(base.resolve(PERSON_FILE))) {
            return base;
        }
        Path dynamic = base.resolve("dynamic");
        if (Files.isDirectory(dynamic)) {
            return dynamic;
        }
        throw new IllegalArgumentException("Dataset directory not found: " + base);
    }

    private static Set<String> readHeader(Path csv) {
        try (BufferedReader reader = Files.newBufferedReader(csv, StandardCharsets.UTF_8)) {
            String header = reader.readLine();
            if (header == null) {
                throw new IllegalArgumentException("CSV file is empty: " + csv);
            }
            return new HashSet<>(headerIndex(header).keySet());
        } catch (IOException e) {
            throw new IllegalArgumentException("Failed to read CSV header " + csv + ": " + e.getMessage(), e);
        }
    }

    private static Map<String, Integer> headerIndex(String headerLine) {
        Map<String, Integer> index = new HashMap<>();
        if (headerLine == null) {
            return index;
        }
        String[] fields = headerLine.split("\\|", -1);
        for (int i = 0; i < fields.length; i++) {
            index.putIfAbsent(fields[i], i);
        }
        return index;
    }

    private static String knowsValue(String field, String[] values, Map<String, Integer> header, long sequence) {
        return switch (field) {
            case ID_FIELD -> String.valueOf(sequence);
            case SRC_FIELD -> {
                if (values.length < 1) {
                    throw new IllegalArgumentException("Knows row has no source id");
                }
                yield values[0];
            }
            case DST_FIELD -> {
                if (values.length < 2) {
                    throw new IllegalArgumentException("Knows row has no destination id");
                }
                yield values[1];
            }
            case CREATION_DATE_FIELD -> {
                Integer index = header.get(CREATION_DATE_FIELD);
                if (index == null || index >= values.length) {
                    throw new IllegalArgumentException("Knows CSV has no creationDate column");
                }
                yield values[index];
            }
            default -> {
                Integer index = header.get(field);
                if (index == null || index >= values.length) {
                    throw new IllegalArgumentException("Knows CSV has no column: " + field);
                }
                yield values[index];
            }
        };
    }

    private static Object convertValue(String raw, String type) {
        if (raw == null) {
            return null;
        }
        String normalized = type == null ? "string" : type.toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "long", "bigint", "int8" -> Long.parseLong(raw.trim());
            case "integer", "int", "int2", "int4", "smallint" -> Integer.parseInt(raw.trim());
            case "double", "float", "float4", "float8", "real" -> Double.parseDouble(raw.trim());
            case "boolean", "bool" -> Boolean.parseBoolean(raw.trim());
            default -> raw;
        };
    }

    private static Object convertOrInfer(String raw, String type) {
        return type == null ? inferValue(raw) : convertValue(raw, type);
    }

    private static Object inferValue(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.matches("-?\\d+")) {
            try {
                return Long.parseLong(trimmed);
            } catch (NumberFormatException ignored) {
                return raw;
            }
        }
        return raw;
    }

    private static String typeAt(List<String> types, int index) {
        return index < types.size() ? types.get(index) : null;
    }

    private static String requiredString(Map<String, Object> properties, String collectionName) {
        Object value = properties.get("edge_label");
        if (value == null || String.valueOf(value).isBlank()) {
            throw new IllegalArgumentException("Collection " + collectionName + " has no " + "edge_label");
        }
        return String.valueOf(value);
    }

    private static String first(CollectionNode collection, List<String> values, String propertyName) {
        if (values.isEmpty()) {
            throw new IllegalArgumentException("Collection " + collection.name() + " has no " + propertyName);
        }
        return values.getFirst();
    }

    private static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    private static CollectionNode collectionByName(ArchitectureSnapshot snapshot, String name) {
        return snapshot.collections().stream()
                .filter(collection -> collection.name().equalsIgnoreCase(name))
                .findFirst()
                .orElse(null);
    }

    private static String normalize(String type) {
        return type == null ? "" : type.toLowerCase(Locale.ROOT);
    }

    private static String quote(String identifier) {
        if (identifier.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            return identifier;
        }
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static String backtick(String identifier) {
        return "`" + identifier.replace("`", "``") + "`";
    }

    private static double elapsedMs(long startedNanos) {
        return Math.round((System.nanoTime() - startedNanos) / 100_000.0) / 10.0;
    }
}
