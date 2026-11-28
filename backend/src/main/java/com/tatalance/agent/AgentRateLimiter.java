package com.tatalance.agent;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Fixed one-minute window per key. One Cloud Run instance (max-instances=1), so memory is enough. */
public class AgentRateLimiter {
    private final int perMinute;
    private final Clock clock;
    private final Map<String, long[]> windows = new ConcurrentHashMap<>();

    public AgentRateLimiter(int perMinute, Clock clock) {
        this.perMinute = perMinute;
        this.clock = clock;
    }

    public boolean tryAcquire(String keyId) {
        long minute = clock.millis() / 60_000L;
        long[] w = windows.compute(keyId, (k, old) -> {
            if (old == null || old[0] != minute) return new long[]{minute, 1};
            old[1]++;
            return old;
        });
        return w[1] <= perMinute;
    }
}
