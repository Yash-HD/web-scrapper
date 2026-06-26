package com.yash.crawler.controller;

import com.yash.crawler.messaging.CrawlMessagePublisher;
import com.yash.crawler.model.CrawlConfig;
import com.yash.crawler.model.CrawlMessage;
import com.yash.crawler.service.CrawlConfigHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.Map;

/**
 * REST controller for crawl lifecycle management.
 * Active only in the "api" profile.
 *
 * POST /crawl/start — kicks off a new crawl session with seed URLs and config
 * GET  /crawl/status — returns current crawl progress (page count, config)
 */
@RestController
@RequestMapping("/crawl")
public class CrawlController {

    private static final Logger log = LoggerFactory.getLogger(CrawlController.class);
    private static final String PAGE_COUNT_KEY = "count:totalPages";

    private final CrawlMessagePublisher messagePublisher;
    private final CrawlConfigHolder crawlConfigHolder;
    private final StringRedisTemplate redisTemplate;

    public CrawlController(CrawlMessagePublisher messagePublisher,
                           CrawlConfigHolder crawlConfigHolder,
                           StringRedisTemplate redisTemplate) {
        this.messagePublisher = messagePublisher;
        this.crawlConfigHolder = crawlConfigHolder;
        this.redisTemplate = redisTemplate;
    }

    /**
     * Starts a new crawl session.
     * Stores the config in Redis (so workers can read it), resets the page counter,
     * and publishes each seed URL as a message to the crawl-queue.
     */
    @PostMapping("/start")
    public ResponseEntity<Map<String, Object>> startCrawl(@RequestBody CrawlConfig config) {
        log.info("Starting crawl with config: {}", config);

        // Validate input
        if (config.getSeedUrls() == null || config.getSeedUrls().isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of(
                    "error", "seedUrls must not be empty"
            ));
        }

        // Apply defaults for any missing config values
        if (config.getMaxDepth() <= 0) config.setMaxDepth(2);
        if (config.getMaxPages() <= 0) config.setMaxPages(500);

        // Store config in Redis for workers to read
        crawlConfigHolder.setConfig(config);

        // Reset the page counter for the new session
        redisTemplate.opsForValue().set(PAGE_COUNT_KEY, "0");

        // Publish each seed URL to the crawl queue
        int seedCount = 0;
        for (String seedUrl : config.getSeedUrls()) {
            CrawlMessage seedMessage = new CrawlMessage(seedUrl, 0, null);
            messagePublisher.publishSeed(seedMessage);
            seedCount++;
        }

        Map<String, Object> response = new HashMap<>();
        response.put("status", "STARTED");
        response.put("seedsPublished", seedCount);
        response.put("maxDepth", config.getMaxDepth());
        response.put("maxPages", config.getMaxPages());
        response.put("allowedDomains", config.getAllowedDomains());

        log.info("Crawl started: {} seed(s) published", seedCount);
        return ResponseEntity.ok(response);
    }

    /**
     * Returns the current status of the crawl.
     * Includes page count from Redis and active config.
     */
    @GetMapping("/status")
    public ResponseEntity<Map<String, Object>> getCrawlStatus() {
        String countStr = redisTemplate.opsForValue().get(PAGE_COUNT_KEY);
        long pageCount = countStr != null ? Long.parseLong(countStr) : 0;

        CrawlConfig config = crawlConfigHolder.getConfig();

        Map<String, Object> status = new HashMap<>();
        status.put("pagesIndexed", pageCount);
        status.put("maxPages", config.getMaxPages());
        status.put("maxDepth", config.getMaxDepth());
        status.put("allowedDomains", config.getAllowedDomains());
        status.put("capReached", pageCount >= config.getMaxPages());

        return ResponseEntity.ok(status);
    }
}
