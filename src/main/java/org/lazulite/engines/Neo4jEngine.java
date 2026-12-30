package org.lazulite.engines;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.neo4j.driver.AuthTokens;
import org.neo4j.driver.Driver;
import org.neo4j.driver.GraphDatabase;
import org.neo4j.driver.Record;
import org.neo4j.driver.Result;
import org.neo4j.driver.Session;

import org.lazulite.architecture.ArchitectureModels.StoreNode;

public final class Neo4jEngine implements Engine {
    private final String name;
    private final Driver driver;

    public Neo4jEngine(StoreNode store) {
        this.name = store.name();
        Object uri = store.properties().get("uri");
        Object username = store.properties().get("username");
        Object password = store.properties().get("password");
        if (uri == null || username == null || password == null) {
            throw new IllegalArgumentException("Graph store " + store.name() + " is missing uri/username/password");
        }
        this.driver = GraphDatabase.driver(String.valueOf(uri), AuthTokens.basic(String.valueOf(username), String.valueOf(password)));
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String type() {
        return "neo4j";
    }

    @Override
    public EngineResult execute(String statement) {
        return execute(statement, Map.of());
    }

    @Override
    public EngineResult execute(String statement, Map<String, Object> params) {
        try (Session session = driver.session()) {
            Result result = session.run(statement, params);
            List<String> columns = new ArrayList<>(result.keys());
            List<Map<String, Object>> rows = new ArrayList<>();
            while (result.hasNext()) {
                Record record = result.next();
                Map<String, Object> row = new LinkedHashMap<>();
                for (String key : record.keys()) {
                    row.put(key, record.get(key).asObject());
                }
                rows.add(row);
            }
            result.consume();
            return EngineResult.ofRows(columns, rows);
        }
    }

    @Override
    public EngineResult query(String query) {
        return execute(query);
    }

    @Override
    public void close() {
        driver.close();
    }
}