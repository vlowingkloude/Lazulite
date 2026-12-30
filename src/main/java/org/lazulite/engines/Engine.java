package org.lazulite.engines;

import java.util.Map;

public interface Engine extends AutoCloseable {
    String name();

    String type();

    EngineResult execute(String statement);

    default EngineResult execute(String statement, Map<String, Object> params) {
        return execute(statement);
    }

    EngineResult query(String query);

    @Override
    void close();
}