package com.yash.crawler.service;

import com.yash.crawler.config.RedisScripts;
import com.yash.crawler.service.DeduplicationService.Claim;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Tests for the local layer of deduplication. The Redis layer is a Lua script, so it is tested
 * against a real Redis in CrawlIntegrationTest.
 */
@ExtendWith(MockitoExtension.class)
class DeduplicationServiceTest {

    private static final String URL = "https://example.com/page1";

    @Mock
    private StringRedisTemplate redisTemplate;

    private DeduplicationService deduplicationService;

    @BeforeEach
    void setUp() {
        deduplicationService = new DeduplicationService(redisTemplate, 60_000);
    }

    @Test
    @DisplayName("A finished URL is remembered locally, so Redis is asked only once")
    void doneIsCachedLocally() {
        redisAnswers("DONE");

        assertEquals(Claim.DONE, deduplicationService.claim("crawl1", URL, "a"));
        assertEquals(Claim.DONE, deduplicationService.claim("crawl1", URL, "b"));

        verifyRedisAsked(1);
    }

    @Test
    @DisplayName("A claimed URL is NOT remembered locally, so it can be claimed again after a failure")
    void claimIsNotCachedLocally() {
        redisAnswers("CLAIMED");

        assertEquals(Claim.CLAIMED, deduplicationService.claim("crawl1", URL, "a"));
        assertEquals(Claim.CLAIMED, deduplicationService.claim("crawl1", URL, "b"));

        verifyRedisAsked(2);
    }

    @Test
    @DisplayName("A URL finished in one crawl is still new in another")
    void localCacheIsPerCrawl() {
        redisAnswers("DONE", "CLAIMED");

        assertEquals(Claim.DONE, deduplicationService.claim("crawl1", URL, "a"));
        assertEquals(Claim.CLAIMED, deduplicationService.claim("crawl2", URL, "b"));
    }

    private void redisAnswers(String first, String... next) {
        when(redisTemplate.execute(eq(RedisScripts.CLAIM_URL), anyList(), any(), any(), any()))
                .thenReturn(first, next);
    }

    private void verifyRedisAsked(int times) {
        verify(redisTemplate, times(times))
                .execute(eq(RedisScripts.CLAIM_URL), any(List.class), any(), any(), any());
    }
}
