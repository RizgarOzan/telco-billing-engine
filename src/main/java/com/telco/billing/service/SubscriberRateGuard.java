package com.telco.billing.service;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Sliding-window per-subscriber CDR burst guard.
 * Uses Redis sorted sets when enabled in production; falls back to a synchronized
 * per-key in-memory ring when running standalone or in local test profiles.
 */
@Component
public class SubscriberRateGuard {

    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final boolean useRedis;
    private final int maxEventsPerWindow;
    private final long windowMillis;
    private final ConcurrentHashMap<String, Deque<Long>> localWindows = new ConcurrentHashMap<>();

    public SubscriberRateGuard(
            ObjectProvider<StringRedisTemplate> redisProvider,
            @Value("${billing.rate-limit.use-redis:false}") boolean useRedis,
            @Value("${billing.rate-limit.max-events-per-window:5000}") int maxEventsPerWindow,
            @Value("${billing.rate-limit.window-seconds:60}") long windowSeconds
    ) {
        this.redisProvider = redisProvider;
        this.useRedis = useRedis;
        this.maxEventsPerWindow = maxEventsPerWindow;
        this.windowMillis = windowSeconds * 1000L;
    }

    public boolean tryAcquire(String subscriberId, String eventId) {
        long nowMs = Instant.now().toEpochMilli();
        if (useRedis) {
            StringRedisTemplate redis = redisProvider.getIfAvailable();
            if (redis != null) {
                try {
                    return acquireRedis(redis, subscriberId, eventId, nowMs);
                } catch (Exception ignored) {
                    // Fall through to local sliding window if Redis is transiently unreachable
                }
            }
        }
        return acquireLocal(subscriberId, nowMs);
    }

    private boolean acquireRedis(StringRedisTemplate redis, String subscriberId, String eventId, long nowMs) {
        String key = "telco:rl:" + subscriberId;
        long cutoff = nowMs - windowMillis;
        redis.opsForZSet().removeRangeByScore(key, 0, cutoff);
        Long count = redis.opsForZSet().zCard(key);
        if (count != null && count >= maxEventsPerWindow) {
            return false;
        }
        redis.opsForZSet().add(key, eventId + ":" + nowMs, nowMs);
        redis.expire(key, windowMillis + 1000L, TimeUnit.MILLISECONDS);
        return true;
    }

    private boolean acquireLocal(String subscriberId, long nowMs) {
        Deque<Long> window = localWindows.computeIfAbsent(subscriberId, ignored -> new ArrayDeque<>());
        synchronized (window) {
            long cutoff = nowMs - windowMillis;
            while (!window.isEmpty() && window.peekFirst() < cutoff) {
                window.pollFirst();
            }
            if (window.size() >= maxEventsPerWindow) {
                return false;
            }
            window.addLast(nowMs);
            return true;
        }
    }

    public void resetLocal() {
        localWindows.clear();
    }
}
