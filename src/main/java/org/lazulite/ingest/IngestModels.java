package org.lazulite.ingest;

import java.util.List;

public final class IngestModels {
    private IngestModels() {}

    public record IngestRequest(
            String path
    ) {}

    public record CollectionIngestResult(
            String collection,
            String kind,
            String store,
            long rows,
            double durationMs,
            String error
    ) {
        public boolean succeeded() {
            return error == null;
        }
    }

    public record IngestReport(
            String datasetPath,
            List<CollectionIngestResult> collections,
            List<String> errors,
            double durationMs
    ) {}
}
