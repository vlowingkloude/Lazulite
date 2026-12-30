package org.lazulite.engines;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

import org.lazulite.architecture.ArchitectureModels.StoreNode;

public final class JdbcEngine implements Engine {
    private final String name;
    private final String type;
    private final HikariDataSource dataSource;

    public JdbcEngine(StoreNode store) {
        this.name = store.name();
        this.type = store.type() == null ? "jdbc" : store.type().toLowerCase(Locale.ROOT);
        String connString = String.valueOf(store.properties().getOrDefault("conn_string", ""));
        if (this.type.equals("sqlite") && !connString.startsWith("jdbc:sqlite:")) {
            connString = "jdbc:sqlite:" + connString;
        }

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(connString);
        config.setPoolName("lazulite-" + name);
        config.setMaximumPoolSize(this.type.equals("sqlite") ? 1 : 8);
        config.setMinimumIdle(1);
        config.setConnectionTimeout(10_000);
        config.setAutoCommit(true);
        if (this.type.equals("sqlite")) {
            config.addDataSourceProperty("busy_timeout", "10000");
        }
        this.dataSource = new HikariDataSource(config);
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public String type() {
        return type;
    }

    @Override
    public EngineResult execute(String statement) {
        try (Connection connection = dataSource.getConnection();
             Statement jdbcStatement = connection.createStatement()) {
            boolean hasResultSet = jdbcStatement.execute(statement);
            if (hasResultSet) {
                return readRows(jdbcStatement.getResultSet());
            }
            return EngineResult.ofWrite(jdbcStatement.getUpdateCount());
        } catch (SQLException e) {
            throw new RuntimeException("Failed to execute statement on engine " + name + ": " + e.getMessage(), e);
        }
    }

    @Override
    public EngineResult query(String query) {
        return execute(query);
    }

    @Override
    public void close() {
        dataSource.close();
    }

    private static EngineResult readRows(ResultSet resultSet) throws SQLException {
        ResultSetMetaData metaData = resultSet.getMetaData();
        int columnCount = metaData.getColumnCount();
        List<String> columns = new ArrayList<>();
        for (int i = 1; i <= columnCount; i++) {
            columns.add(metaData.getColumnLabel(i));
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        while (resultSet.next()) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (int i = 1; i <= columnCount; i++) {
                row.put(metaData.getColumnLabel(i), resultSet.getObject(i));
            }
            rows.add(row);
        }
        return EngineResult.ofRows(columns, rows);
    }
}