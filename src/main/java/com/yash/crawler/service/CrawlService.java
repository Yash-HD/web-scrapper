package com.yash.crawler.service;

import com.yash.crawler.messaging.CrawlMessagePublisher;
import com.yash.crawler.model.CrawlMessage;
import com.yash.crawler.model.Page;
import com.yash.crawler.repository.PageRepository;
import com.yash.crawler.util.UrlNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

/**
 * Orchestrates the full crawl pipeline for a single URL:
 *
 * 1. Dedup check (local + Redis) → skip if already seen
 * 2. Depth check → skip if beyond maxDepth
 * 3. Domain check → skip if not in allowedDomains
 * 4. Page cap check (Redis INCR) → skip if cap reached
 * 5. Rate limit → wait if domain is throttled
 * 6. Fetch page via Jsoup → extract title, content, links
 * 7. Save Page document to MongoDB
 * 8. Enqueue outbound links back to crawl-queue (with depth + 1)
 *
 * This class is the heart of the worker — every step above is a deliberate
 * design decision with failure-mode implications (see PRD Section 5).
 */
@Service
public class CrawlService {

    private static final Logger log = LoggerFactory.getLogger(CrawlService.class);
    private static final String PAGE_COUNT_KEY = "count:totalPages";

    private final DeduplicationService deduplicationService;
    private final PageFetcherService pageFetcherService;
    private final RateLimiterService rateLimiterService;
    private final CrawlConfigHolder crawlConfigHolder;
    private final CrawlMessagePublisher messagePublisher;
    private final PageRepository pageRepository;
    private final StringRedisTemplate redisTemplate;

    public CrawlService(DeduplicationService deduplicationService,
                        PageFetcherService pageFetcherService,
                        RateLimiterService rateLimiterService,
                        CrawlConfigHolder crawlConfigHolder,
                        CrawlMessagePublisher messagePublisher,
                        PageRepository pageRepository,
                        StringRedisTemplate redisTemplate) {
        this.deduplicationService = deduplicationService;
        this.pageFetcherService = pageFetcherService;
        this.rateLimiterService = rateLimiterService;
        this.crawlConfigHolder = crawlConfigHolder;
        this.messagePublisher = messagePublisher;
        this.pageRepository = pageRepository;
        this.redisTemplate = redisTemplate;
    }

    /**
     * Processes a single crawl job from the queue.
     * This is the method called by the CrawlMessageConsumer for each message.
     */
    public void processCrawlJob(CrawlMessage message) {
        String url = UrlNormalizer.normalize(message.getUrl());
        int depth = message.getDepth();
        String workerId = getWorkerId();

        log.info("[{}] Processing: url={}, depth={}", workerId, url, depth);

        // Step 1: Dedup check
        if (deduplicationService.isAlreadySeen(url)) {
            log.info("[{}] Skipping (already seen): {}", workerId, url);
            return;
        }

        // Step 2: Depth check
        int maxDepth = crawlConfigHolder.getMaxDepth();
        if (depth > maxDepth) {
            log.info("[{}] Skipping (depth {} > maxDepth {}): {}", workerId, depth, maxDepth, url);
            return;
        }

        // Step 3: Domain check
        String domain = UrlNormalizer.extractDomain(url);
        List<String> allowedDomains = crawlConfigHolder.getAllowedDomains();
        if (allowedDomains != null && !allowedDomains.isEmpty() && !allowedDomains.contains(domain)) {
            log.info("[{}] Skipping (domain '{}' not in allowedDomains): {}", workerId, domain, url);
            return;
        }

        // Step 4: Page cap check
        int maxPages = crawlConfigHolder.getMaxPages();
        Long pageCount = redisTemplate.opsForValue().increment(PAGE_COUNT_KEY);
        if (pageCount != null && pageCount > maxPages) {
            log.info("[{}] Page cap reached ({}/{}). Skipping: {}", workerId, pageCount, maxPages, url);
            // Decrement since we're not actually processing this page
            redisTemplate.opsForValue().decrement(PAGE_COUNT_KEY);
            return;
        }

        // Step 5: Rate limit
        rateLimiterService.acquirePermit(domain);

        // Step 6: Fetch the page
        PageFetcherService.FetchResult fetchResult;
        try {
            fetchResult = pageFetcherService.fetch(url);
        } catch (IOException e) {
            log.error("[{}] Failed to fetch (all retries exhausted): {} — {}", workerId, url, e.getMessage());
            // Decrement page count since we didn't actually index this page
            redisTemplate.opsForValue().decrement(PAGE_COUNT_KEY);
            return;
        }

        // Step 7: Save to MongoDB
        String urlHash = UrlNormalizer.hash(url);
        Page page = new Page(
                url,
                urlHash,
                fetchResult.title(),
                fetchResult.textContent(),
                domain,
                depth,
                Instant.now(),
                fetchResult.outboundLinks().size()
        );

        try {
            pageRepository.save(page);
            log.info("[{}] Saved page: {} (title='{}', links={})",
                    workerId, url, fetchResult.title(), fetchResult.outboundLinks().size());
        } catch (Exception e) {
            // Duplicate key exception is expected and safe (belt-and-suspenders with dedup)
            if (e.getMessage() != null && e.getMessage().contains("duplicate key")) {
                log.info("[{}] Duplicate page in MongoDB (dedup race, safe to ignore): {}", workerId, url);
            } else {
                log.error("[{}] Failed to save page: {} — {}", workerId, url, e.getMessage(), e);
            }
            return;
        }

        // Step 8: Enqueue outbound links (only if not at max depth)
        if (depth < maxDepth) {
            int enqueued = 0;
            for (String link : fetchResult.outboundLinks()) {
                String normalizedLink = UrlNormalizer.normalize(link);
                String linkDomain = UrlNormalizer.extractDomain(normalizedLink);

                // Domain filter for outbound links
                if (allowedDomains != null && !allowedDomains.isEmpty() && !allowedDomains.contains(linkDomain)) {
                    continue;
                }

                CrawlMessage childMessage = new CrawlMessage(normalizedLink, depth + 1, url);
                if (messagePublisher.publish(childMessage, maxPages)) {
                    enqueued++;
                }
            }
            log.info("[{}] Enqueued {} child links from: {}", workerId, enqueued, url);
        }
    }

    /**
     * Returns a short worker identifier for logging.
     * Uses hostname or a random ID to distinguish workers in logs.
     */
    private String getWorkerId() {
        try {
            return java.net.InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "worker-" + ProcessHandle.current().pid();
        }
    }
}
