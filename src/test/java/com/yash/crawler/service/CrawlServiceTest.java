package com.yash.crawler.service;

import com.yash.crawler.messaging.CrawlMessagePublisher;
import com.yash.crawler.model.CrawlConfig;
import com.yash.crawler.model.CrawlMessage;
import com.yash.crawler.repository.PageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Tests for the CrawlService orchestration logic.
 * Verifies depth limits, domain filtering, page caps, and dedup interaction.
 */
@ExtendWith(MockitoExtension.class)
class CrawlServiceTest {

    @Mock private DeduplicationService deduplicationService;
    @Mock private PageFetcherService pageFetcherService;
    @Mock private RateLimiterService rateLimiterService;
    @Mock private CrawlConfigHolder crawlConfigHolder;
    @Mock private CrawlMessagePublisher messagePublisher;
    @Mock private PageRepository pageRepository;
    @Mock private StringRedisTemplate redisTemplate;
    @Mock private ValueOperations<String, String> valueOps;

    private CrawlService crawlService;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        crawlService = new CrawlService(
                deduplicationService,
                pageFetcherService,
                rateLimiterService,
                crawlConfigHolder,
                messagePublisher,
                pageRepository,
                redisTemplate
        );
    }

    @Test
    @DisplayName("Already-seen URL is skipped without fetching")
    void alreadySeenUrlIsSkipped() {
        when(deduplicationService.isAlreadySeen(anyString())).thenReturn(true);

        CrawlMessage message = new CrawlMessage("https://example.com/seen", 0, null);
        crawlService.processCrawlJob(message);

        // Should never reach the fetcher
        verifyNoInteractions(pageFetcherService);
        verifyNoInteractions(pageRepository);
    }

    @Test
    @DisplayName("URL beyond maxDepth is skipped")
    void depthLimitEnforced() {
        when(deduplicationService.isAlreadySeen(anyString())).thenReturn(false);
        when(crawlConfigHolder.getMaxDepth()).thenReturn(2);

        CrawlMessage message = new CrawlMessage("https://example.com/deep", 3, null);
        crawlService.processCrawlJob(message);

        verifyNoInteractions(pageFetcherService);
    }

    @Test
    @DisplayName("URL with domain not in allowedDomains is skipped")
    void domainFilterEnforced() {
        when(deduplicationService.isAlreadySeen(anyString())).thenReturn(false);
        when(crawlConfigHolder.getMaxDepth()).thenReturn(5);
        when(crawlConfigHolder.getAllowedDomains()).thenReturn(List.of("en.wikipedia.org"));

        CrawlMessage message = new CrawlMessage("https://evil.com/page", 0, null);
        crawlService.processCrawlJob(message);

        verifyNoInteractions(pageFetcherService);
    }

    @Test
    @DisplayName("URL is skipped when page cap is reached")
    void pageCapEnforced() {
        when(deduplicationService.isAlreadySeen(anyString())).thenReturn(false);
        when(crawlConfigHolder.getMaxDepth()).thenReturn(5);
        when(crawlConfigHolder.getAllowedDomains()).thenReturn(List.of("example.com"));
        when(crawlConfigHolder.getMaxPages()).thenReturn(100);
        when(valueOps.increment(anyString())).thenReturn(101L); // Over the cap

        CrawlMessage message = new CrawlMessage("https://example.com/over-cap", 0, null);
        crawlService.processCrawlJob(message);

        verifyNoInteractions(pageFetcherService);
        // Should decrement the counter back since we didn't process
        verify(valueOps).decrement(anyString());
    }

    @Test
    @DisplayName("Successful crawl saves page to MongoDB and enqueues child links")
    void successfulCrawlSavesAndEnqueues() throws Exception {
        when(deduplicationService.isAlreadySeen(anyString())).thenReturn(false);
        when(crawlConfigHolder.getMaxDepth()).thenReturn(3);
        when(crawlConfigHolder.getAllowedDomains()).thenReturn(List.of("example.com"));
        when(crawlConfigHolder.getMaxPages()).thenReturn(1000);
        when(valueOps.increment(anyString())).thenReturn(1L); // Under the cap

        PageFetcherService.FetchResult fetchResult = new PageFetcherService.FetchResult(
                "Example Page",
                "Some page content here",
                List.of("https://example.com/link1", "https://example.com/link2")
        );
        when(pageFetcherService.fetch(anyString())).thenReturn(fetchResult);
        when(messagePublisher.publish(any(CrawlMessage.class), anyInt())).thenReturn(true);

        CrawlMessage message = new CrawlMessage("https://example.com/start", 0, null);
        crawlService.processCrawlJob(message);

        // Should save to MongoDB
        verify(pageRepository).save(any());

        // Should enqueue child links (2 links from fetchResult)
        verify(messagePublisher, times(2)).publish(any(CrawlMessage.class), eq(1000));
    }

    @Test
    @DisplayName("Links at maxDepth are NOT enqueued (page itself is still fetched)")
    void atMaxDepthNoChildrenEnqueued() throws Exception {
        when(deduplicationService.isAlreadySeen(anyString())).thenReturn(false);
        when(crawlConfigHolder.getMaxDepth()).thenReturn(2);
        when(crawlConfigHolder.getAllowedDomains()).thenReturn(List.of("example.com"));
        when(crawlConfigHolder.getMaxPages()).thenReturn(1000);
        when(valueOps.increment(anyString())).thenReturn(1L);

        PageFetcherService.FetchResult fetchResult = new PageFetcherService.FetchResult(
                "Depth Limit Page",
                "Content at max depth",
                List.of("https://example.com/child1")
        );
        when(pageFetcherService.fetch(anyString())).thenReturn(fetchResult);

        // depth=2, maxDepth=2 → page is fetched but children are NOT enqueued
        CrawlMessage message = new CrawlMessage("https://example.com/at-limit", 2, null);
        crawlService.processCrawlJob(message);

        // Page should be saved
        verify(pageRepository).save(any());

        // But no child messages should be published
        verify(messagePublisher, never()).publish(any(CrawlMessage.class), anyInt());
    }
}
