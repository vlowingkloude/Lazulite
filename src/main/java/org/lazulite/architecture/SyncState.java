package org.lazulite.architecture;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

// collectionNames state
public final class SyncState {
    private long currentTs;

    public SyncState() {
        this.currentTs = 0;
    }

    public SyncState(long ts) {
        this.currentTs = ts;
    }

    public static SyncState of() {
        return new SyncState();
    }

    public static SyncState of(long ts) {
        return new SyncState(ts);
    }

    public synchronized long getCurrentTs() {
        return this.currentTs;
    }

    public synchronized void advance() {
        this.currentTs++;
    }

    public synchronized void markAppliedAt(long targetTs) {
        this.currentTs = targetTs;
    }
}