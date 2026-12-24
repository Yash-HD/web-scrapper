package com.yash.crawler.service;

import com.yash.crawler.messaging.CrawlMessagePublisher;
import com.yash.crawler.model.CrawlConfig;
import com.yash.crawler.model.CrawlMessage;
import com.yash.crawler.model.Page;
import com.yash.crawler.repository.LinkGraphStore;
import com.yash.crawler.repository.PageStore;
import com.yash.crawler.service.CrawlService.Result;
import com.yash.crawler.service.CrawlSessionService.Outcome;
import com.yash.crawler.service.DeduplicationService.Claim;
import com.yash.crawler.util.UrlNormalizer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Tests for the crawl pipeline: limits, retries, and the order of steps that makes it crash-safe.
 */
@ExtendWith(MockitoExtension.class)
class CrawlServiceTest {

    private static final String CRAWL = "crawl1";
    private static final String URL = "https://example.com/start";

    @Mock
    private DeduplicationService deduplicationService;
    @Mock
    private RobotsService robotsService;
    @Mock
    private PageFetcherService pageFetcherService;
    @Mock
    private RateLimiterService rateLimiterService;
    @Mock
    private CrawlSessionService sessionService;
    @Mock
    private CrawlMessagePublisher messagePublisher;
    @Mock
    private PageStore pageStore;
    @Mock
    private LinkGraphStore linkGraphStore;

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private CrawlService crawlService;

    @BeforeEach
    void setUp() throws Exception {
        crawlService = new CrawlService(deduplicationService, robotsService, pageFetcherService,
                rateLimiterService, sessionService, messagePublisher, pageStore, linkGraphStore,
                new WorkerIdentity("worker-1"), new CrawlMetrics(meterRegistry));

        CrawlConfig config = new CrawlConfig(List.of(URL), 2, List.of("example.com"), 100);
        lenient().when(sessionService.findConfig(CRAWL)).thenReturn(Optional.of(config));
        lenient().when(deduplicationService.claim(eq(CRAWL), anyString(), anyString())).thenReturn(Claim.CLAIMED);
        lenient().when(sessionService.reservePage(eq(CRAWL), anyString(), eq(100))).thenReturn(true);
        lenient().when(robotsService.isAllowed(anyString())).thenReturn(true);
        lenient().when(rateLimiterService.acquirePermit("example.com")).thenReturn(true);
        lenient().when(sessionService.addPending(eq(CRAWL), anyList(), anyBoolean()))
                .thenAnswer(call -> call.getArgument(1));
    }

    @Test
    @DisplayName("A finished URL is skipped without fetching")
    void doneUrlIsSkipped() throws Exception {
        when(deduplicationService.claim(eq(CRAWL), anyString(), anyString())).thenReturn(Claim.DONE);

        assertEquals(Result.FINISHED, process(URL, 0));

        verifyNoInteractions(pageFetcherService, pageStore);
    }

    @Test
    @DisplayName("A URL held by another worker is retried later, not dropped")
    void busyUrlIsRetriedLater() throws Exception {
        when(deduplicationService.claim(eq(CRAWL), anyString(), anyString())).thenReturn(Claim.BUSY);

        assertEquals(Result.RETRY_LATER, process(URL, 0));

        verifyNoInteractions(pageFetcherService, pageStore);
        verify(sessionService, never()).finishWithoutPage(any(), any(), any());
    }

    @Test
    @DisplayName("URL beyond maxDepth is skipped")
    void depthLimitEnforced() throws Exception {
        assertEquals(Result.FINISHED, process(URL, 3));

        verifyNoInteractions(pageFetcherService);
        verify(sessionService).finishWithoutPage(CRAWL, URL, Outcome.SKIPPED);
    }

    @Test
    @DisplayName("URL with domain not in allowedDomains is skipped")
    void domainFilterEnforced() throws Exception {
        assertEquals(Result.FINISHED, process("https://evil.com/page", 0));

        verifyNoInteractions(pageFetcherService);
    }

    @Test
    @DisplayName("URL is skipped when every page slot is taken")
    void pageCapEnforced() throws Exception {
        when(sessionService.reservePage(eq(CRAWL), anyString(), eq(100))).thenReturn(false);

        assertEquals(Result.FINISHED, process(URL, 0));

        verifyNoInteractions(pageFetcherService);
        verify(sessionService).finishWithoutPage(CRAWL, URL, Outcome.SKIPPED);
    }

    @Test
    @DisplayName("A page that robots.txt disallows is counted as blocked and never requested")
    void robotsTxtIsObeyed() throws Exception {
        when(robotsService.isAllowed(URL)).thenReturn(false);

        assertEquals(Result.FINISHED, process(URL, 0));

        verify(sessionService).finishWithoutPage(CRAWL, URL, Outcome.BLOCKED);
        verifyNoInteractions(pageFetcherService, rateLimiterService);
    }

    @Test
    @DisplayName("A page is not requested when robots.txt can't be read")
    void unreadableRobotsTxtBlocksThePage() throws Exception {
        when(robotsService.isAllowed(URL)).thenThrow(new IOException("HTTP 503"));

        assertEquals(Result.FINISHED, process(URL, 0));

        verify(sessionService).finishWithoutPage(CRAWL, URL, Outcome.FAILED);
        verifyNoInteractions(pageFetcherService);
    }

    @Test
    @DisplayName("No request is sent when the rate limiter refuses a permit")
    void rateLimitIsNeverBypassed() throws Exception {
        when(rateLimiterService.acquirePermit("example.com")).thenReturn(false);

        assertEquals(Result.RETRY_LATER, process(URL, 0));

        verifyNoInteractions(pageFetcherService);
    }

    @Test
    @DisplayName("URLs of a stopped crawl are discarded")
    void stoppedCrawlIsDiscarded() throws Exception {
        when(sessionService.isStopped(CRAWL)).thenReturn(true);

        assertEquals(Result.FINISHED, process(URL, 0));

        verifyNoInteractions(pageFetcherService, deduplicationService);
    }

    @Test
    @DisplayName("Page is saved, then links are queued, and only then is the URL marked done")
    void urlIsMarkedDoneLast() throws Exception {
        fetchReturnsLinks("https://example.com/a", "https://example.com/b", "https://other.com/c");

        assertEquals(Result.FINISHED, process(URL, 0));

        InOrder order = inOrder(pageStore, linkGraphStore, messagePublisher, sessionService);
        order.verify(pageStore).save(any(Page.class));
        // Links to other sites aren't crawled, but they do count for PageRank
        order.verify(linkGraphStore).saveLinks(UrlNormalizer.hash(URL), List.of(
                UrlNormalizer.hash("https://example.com/a"),
                UrlNormalizer.hash("https://example.com/b"),
                UrlNormalizer.hash("https://other.com/c")));
        order.verify(messagePublisher).publish(argThat(messages ->
                messages.stream().map(CrawlMessage::getUrl).toList()
                        .equals(List.of("https://example.com/a", "https://example.com/b"))
                        && messages.stream().allMatch(m -> m.getDepth() == 1)));
        order.verify(sessionService).finishIndexed(eq(CRAWL), any(Page.class), anyString());
        assertEquals(1, meterRegistry.get("crawler.urls").tag("outcome", "indexed").counter().count());
    }

    @Test
    @DisplayName("If a step fails, the URL is not marked done and its claim is released")
    void failureLeavesUrlUnfinished() throws Exception {
        fetchReturnsLinks();
        doThrow(new IllegalStateException("boom")).when(pageStore).save(any());

        assertThrows(IllegalStateException.class, () -> process(URL, 0));

        verify(sessionService, never()).finishIndexed(any(), any(), any());
        verify(deduplicationService).release(eq(CRAWL), eq(URL), anyString());
    }

    @Test
    @DisplayName("A page that can't be fetched is marked as failed")
    void fetchFailureIsRecorded() throws Exception {
        when(pageFetcherService.fetch(URL)).thenThrow(new IOException("HTTP 404"));

        assertEquals(Result.FINISHED, process(URL, 0));

        verify(sessionService).finishWithoutPage(CRAWL, URL, Outcome.FAILED);
        verifyNoInteractions(pageStore);
    }

    @Test
    @DisplayName("Links at maxDepth are NOT queued (page itself is still fetched)")
    void atMaxDepthNoLinksQueued() throws Exception {
        fetchReturnsLinks("https://example.com/a");

        assertEquals(Result.FINISHED, process(URL, 2));

        verify(pageStore).save(any(Page.class));
        verifyNoInteractions(messagePublisher);
    }

    private Result process(String url, int depth) throws InterruptedException {
        return crawlService.processCrawlJob(new CrawlMessage(CRAWL, url, depth, null), false);
    }

    private void fetchReturnsLinks(String... links) throws IOException {
        when(pageFetcherService.fetch(URL))
                .thenReturn(new PageFetcherService.FetchResult("Title", "Content", List.of(links)));
    }
}
