package com.yash.crawler.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Tests for the two-layer deduplication service.
 * Verifies both local (ConcurrentHashMap) and distributed (Redis SETNX) layers.
 */
@ExtendWith(MockitoExtension.class)
class DeduplicationServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    private DeduplicationService deduplicationService;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        deduplicationService = new DeduplicationService(redisTemplate);
    }

    @Test
    @DisplayName("First URL should NOT be seen — both local and Redis return new")
    void firstUrlIsNotSeen() {
        when(valueOps.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);

        boolean result = deduplicationService.isAlreadySeen("https://example.com/page1");

        assertFalse(result, "First occurrence of a URL should not be seen");
        verify(valueOps).setIfAbsent(anyString(), eq("1"), any(Duration.class));
    }

    @Test
    @DisplayName("Same URL checked twice — second call blocked by local cache, no Redis call")
    void duplicateUrlBlockedByLocalCache() {
        when(valueOps.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);

        // First call — goes through to Redis
        assertFalse(deduplicationService.isAlreadySeen("https://example.com/page1"));

        // Second call — blocked by local ConcurrentHashMap, should NOT hit Redis again
        assertTrue(deduplicationService.isAlreadySeen("https://example.com/page1"));

        // Redis SETNX should only be called once (first call)
        verify(valueOps, times(1)).setIfAbsent(anyString(), eq("1"), any(Duration.class));
    }

    @Test
    @DisplayName("URL already claimed by another worker in Redis — blocked at Redis layer")
    void urlAlreadyClaimedInRedis() {
        // Redis SETNX returns false (key already exists — another worker claimed it)
        when(valueOps.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(false);

        boolean result = deduplicationService.isAlreadySeen("https://example.com/claimed-by-other");

        assertTrue(result, "URL claimed by another worker in Redis should be seen");
    }

    @Test
    @DisplayName("Different URLs should each be treated as new")
    void differentUrlsAreIndependent() {
        when(valueOps.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);

        assertFalse(deduplicationService.isAlreadySeen("https://example.com/page1"));
        assertFalse(deduplicationService.isAlreadySeen("https://example.com/page2"));
        assertFalse(deduplicationService.isAlreadySeen("https://example.com/page3"));

        verify(valueOps, times(3)).setIfAbsent(anyString(), eq("1"), any(Duration.class));
    }

    @Test
    @DisplayName("Concurrent access — only one thread should win for the same URL")
    void concurrentAccessOnlyOneWins() throws InterruptedException {
        // Redis SETNX always returns true (simulating first-ever check)
        when(valueOps.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);

        int threadCount = 20;
        String url = "https://example.com/race-condition";
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threadCount);
        AtomicInteger notSeenCount = new AtomicInteger(0);

        ExecutorService executor = Executors.newFixedThreadPool(threadCount);

        for (int i = 0; i < threadCount; i++) {
            executor.submit(() -> {
                try {
                    startLatch.await(); // All threads start at the same time
                    if (!deduplicationService.isAlreadySeen(url)) {
                        notSeenCount.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown(); // Release all threads
        doneLatch.await();
        executor.shutdown();

        // Only one thread should have gotten "not seen" (the one that won putIfAbsent)
        assertEquals(1, notSeenCount.get(),
                "Only one thread should win the local ConcurrentHashMap race");
    }

    @Test
    @DisplayName("clearLocalCache resets the in-memory map")
    void clearLocalCacheAllowsRecheck() {
        when(valueOps.setIfAbsent(anyString(), eq("1"), any(Duration.class))).thenReturn(true);

        assertFalse(deduplicationService.isAlreadySeen("https://example.com/page1"));
        assertTrue(deduplicationService.isAlreadySeen("https://example.com/page1"));

        // Clear local cache
        deduplicationService.clearLocalCache();

        // Now it should go to Redis again (which returns true = new)
        assertFalse(deduplicationService.isAlreadySeen("https://example.com/page1"));
        verify(valueOps, times(2)).setIfAbsent(anyString(), eq("1"), any(Duration.class));
    }
}
