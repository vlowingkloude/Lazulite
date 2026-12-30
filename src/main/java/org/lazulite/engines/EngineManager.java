package org.lazulite.engines;

import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;

import org.lazulite.architecture.ArchitectureModels;

public final class EngineManager implements AutoCloseable {
    private final Map<String, Engine> engines = new ConcurrentHashMap<>();

    public Engine get(ArchitectureModels.StoreNode store) {
        return engines.computeIfAbsent(store.name(), name -> EngineFactory.open(store));
    }

    @Override
    public void close() {
        for (Engine engine : engines.values()) {
            engine.close();
        }
        engines.clear();
    }
}