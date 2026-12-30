package org.lazulite.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import io.javalin.Javalin;
import io.javalin.http.staticfiles.Location;
import io.javalin.plugin.bundled.CorsPluginConfig.CorsRule;

import org.lazulite.architecture.ArchitectureModels.ArchitectureRequest;
import org.lazulite.architecture.ArchitectureService;
import org.lazulite.engines.EngineManager;
import org.lazulite.ingest.IngestModels.IngestRequest;
import org.lazulite.ingest.IngestService;
import org.lazulite.query.QueryModels.QueryRequest;
import org.lazulite.query.QueryService;
import org.lazulite.sync.ReplicationService;

public final class LazuliteServer {
    private final ArchitectureService architectureService;
    private final EngineManager engineManager;
    private final ReplicationService replicationService;
    private final QueryService queryService;
    private final IngestService ingestService;
    private final int port;

    public LazuliteServer(ArchitectureService architectureService, EngineManager engineManager, int port) {
        this.architectureService = architectureService;
        this.engineManager = engineManager;
        this.replicationService = new ReplicationService(architectureService, engineManager);
        this.queryService = new QueryService(architectureService, replicationService, engineManager);
        this.ingestService = new IngestService(architectureService);
        this.port = port;
    }

    public Javalin start() {
        Javalin app = Javalin.create(config -> {
            config.showJavalinBanner = false;
            config.bundledPlugins.enableCors(cors -> cors.addRule(CorsRule::anyHost));
            config.staticFiles.add(staticFiles -> {
                staticFiles.hostedPath = "/";
                staticFiles.directory = uiDirectory();
                staticFiles.location = Location.EXTERNAL;
            });
        });

        app.get("/api/health", ctx -> ctx.json(Map.of(
                "status", "ok",
                "service", "lazulite",
                "architectureVersion", architectureService.snapshot().version()
        )));

        app.get("/api/architecture", ctx -> ctx.json(architectureService.snapshot()));

        app.post("/api/architecture", ctx -> {
            ArchitectureRequest request = ctx.bodyAsClass(ArchitectureRequest.class);
            ctx.json(architectureService.submit(request.cypher(), request.replace()));
        });

        app.post("/api/architecture/apply", ctx -> ctx.json(architectureService.apply()));

        app.post("/api/query", ctx -> {
            QueryRequest request = ctx.bodyAsClass(QueryRequest.class);
            ctx.json(queryService.execute(request));
        });

        app.post("/api/ingest", ctx -> {
            IngestRequest request = ctx.bodyAsClass(IngestRequest.class);
            ctx.json(ingestService.ingest(request.path()));
        });

        app.get("/api/sync/status", ctx -> ctx.json(Map.of(
                "collections", replicationService.collectionNames(),
                "lastErrors", replicationService.lastErrors(),
                "disabledCollections", replicationService.disabledCollections()
        )));

        app.post("/api/sync/collections/{name}/disable", ctx -> {
            replicationService.disable(ctx.pathParam("name"));
            ctx.json(Map.of(
                    "collection", ctx.pathParam("name"),
                    "disabledCollections", replicationService.disabledCollections()
            ));
        });

        app.exception(IllegalArgumentException.class, (e, ctx) -> ctx.status(400).json(Map.of("error", e.getMessage())));

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            app.stop();
            replicationService.close();
            engineManager.close();
        }));
        app.start(port);
        return app;
    }

    private static String uiDirectory() {
        Path angularDist = Path.of("frontend", "dist", "lazulite-webui", "browser");
        if (Files.isDirectory(angularDist)) {
            return angularDist.toAbsolutePath().toString();
        }
        Path resourceWebapp = Path.of("src", "main", "resources", "webapp");
        return resourceWebapp.toAbsolutePath().toString();
    }
}
