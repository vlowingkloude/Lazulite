package org.lazulite.server;

import org.lazulite.architecture.ArchitectureService;
import org.lazulite.engines.EngineManager;

public final class LazuliteApplication {
    private LazuliteApplication() {}

    public static void main(String[] args) {
        int port = Integer.parseInt(System.getenv().getOrDefault("LAZULITE_PORT", "13013"));
        EngineManager engineManager = new EngineManager();
        ArchitectureService architectureService = new ArchitectureService(engineManager);
        new LazuliteServer(architectureService, engineManager, port).start();
        System.out.println("Lazulite server listening on http://localhost:" + port);
    }
}