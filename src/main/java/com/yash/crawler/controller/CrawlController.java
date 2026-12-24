package com.yash.crawler.controller;

import com.yash.crawler.messaging.CrawlMessagePublisher;
import com.yash.crawler.messaging.QueueMonitor;
import com.yash.crawler.model.CrawlConfig;
import com.yash.crawler.model.CrawlMessage;
import com.yash.crawler.service.CrawlSessionService;
import com.yash.crawler.service.CrawlSessionService.Progress;
import com.yash.crawler.service.WorkerRegistry;
import com.yash.crawler.util.UrlNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * REST controller for the crawl lifecycle.
 *
 * POST /crawl/start  — starts a crawl and returns its crawlId
 * GET  /crawl/status — progress of a crawl (the latest one by default)
 * POST /crawl/stop   — stops a crawl (the latest one by default)
 */
@RestController
@Profile("api")
@RequestMapping("/crawl")
public class CrawlController {

    private static final Logger log = LoggerFactory.getLogger(CrawlController.class);

    private final CrawlMessagePublisher messagePublisher;
    private final CrawlSessionService sessionService;
    private final WorkerRegistry workerRegistry;
    private final QueueMonitor queueMonitor;
    private final int defaultMaxDepth;
    private final int defaultMaxPages;

    public CrawlController(CrawlMessagePublisher messagePublisher,
                           CrawlSessionService sessionService,
                           WorkerRegistry workerRegistry,
                           QueueMonitor queueMonitor,
                           @Value("${crawler.defaults.max-depth}") int defaultMaxDepth,
                           @Value("${crawler.defaults.max-pages}") int defaultMaxPages) {
        this.messagePublisher = messagePublisher;
        this.sessionService = sessionService;
        this.workerRegistry = workerRegistry;
        this.queueMonitor = queueMonitor;
        this.defaultMaxDepth = defaultMaxDepth;
        this.defaultMaxPages = defaultMaxPages;
    }

    @PostMapping("/start")
    public ResponseEntity<Map<String, Object>> startCrawl(@RequestBody CrawlConfig request) {
        CrawlConfig config = withDefaults(request);
        String error = validate(config);
        if (error != null) {
            return ResponseEntity.badRequest().body(Map.of("error", error));
        }

        String crawlId = sessionService.create(config);
        List<CrawlMessage> seeds = sessionService.addPending(crawlId, config.getSeedUrls(), false).stream()
                .map(url -> new CrawlMessage(crawlId, url, 0, null))
                .toList();
        try {
            messagePublisher.publish(seeds);
        } catch (RuntimeException e) {
            // Otherwise the crawl would show as running forever with nothing queued
            sessionService.stop(crawlId);
            throw e;
        }
        log.info("Started crawl {} with {}", crawlId, config);

        Map<String, Object> response = new LinkedHashMap<>();
        response.put("crawlId", crawlId);
        response.put("status", "STARTED");
        response.put("seedsPublished", seeds.size());
        response.put("maxDepth", config.getMaxDepth());
        response.put("maxPages", config.getMaxPages());
        response.put("allowedDomains", config.getAllowedDomains());
        return ResponseEntity.ok(response);
    }

    @GetMapping("/status")
    public Map<String, Object> getCrawlStatus(@RequestParam(required = false) String crawlId) {
        Map<String, Object> status = new LinkedHashMap<>();
        Set<String> onlineWorkers = workerRegistry.onlineWorkers();

        String id = crawlId != null ? crawlId : sessionService.latestCrawlId().orElse(null);
        CrawlConfig config = id == null ? null : sessionService.findConfig(id).orElse(null);
        if (config == null) {
            if (crawlId != null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown crawl: " + crawlId);
            }
            status.put("state", "IDLE");
            status.put("workers", workers(Map.of(), onlineWorkers));
            return status;
        }

        Progress progress = sessionService.progress(id);
        status.put("crawlId", id);
        status.put("state", progress.state());
        status.put("startedAt", progress.startedAt());
        status.put("finishedAt", progress.finishedAt());
        status.put("pagesIndexed", progress.indexed());
        status.put("pagesFailed", progress.failed());
        status.put("pagesBlockedByRobots", progress.blocked());
        status.put("urlsPending", progress.pending());
        status.put("capReached", progress.indexed() >= config.getMaxPages());
        status.put("seedUrls", config.getSeedUrls());
        status.put("maxPages", config.getMaxPages());
        status.put("maxDepth", config.getMaxDepth());
        status.put("allowedDomains", config.getAllowedDomains());
        status.put("queueDepth", queueMonitor.crawlQueueDepth());
        status.put("deadLetterDepth", queueMonitor.deadLetterQueueDepth());
        status.put("workers", workers(progress.pagesByWorker(), onlineWorkers));
        status.put("recentPages", progress.recentPages());
        return status;
    }

    @PostMapping("/stop")
    public Map<String, Object> stopCrawl(@RequestParam(required = false) String crawlId) {
        String id = crawlId != null ? crawlId : sessionService.latestCrawlId().orElse(null);
        if (id == null || sessionService.findConfig(id).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No crawl to stop");
        }
        sessionService.stop(id);
        return Map.of("crawlId", id, "state", sessionService.progress(id).state());
    }

    private CrawlConfig withDefaults(CrawlConfig request) {
        return new CrawlConfig(
                clean(request.getSeedUrls()).stream().map(UrlNormalizer::normalize).distinct().toList(),
                request.getMaxDepth() != null ? request.getMaxDepth() : Integer.valueOf(defaultMaxDepth),
                clean(request.getAllowedDomains()).stream().map(String::toLowerCase).distinct().toList(),
                request.getMaxPages() != null ? request.getMaxPages() : Integer.valueOf(defaultMaxPages));
    }

    private static List<String> clean(List<String> values) {
        return values == null ? List.of()
                : values.stream().filter(value -> value != null && !value.isBlank()).map(String::trim).toList();
    }

    /** Returns what is wrong with the config, or null if it is valid. */
    private static String validate(CrawlConfig config) {
        if (config.getSeedUrls().isEmpty()) {
            return "seedUrls must not be empty";
        }
        if (config.getMaxDepth() < 0) {
            return "maxDepth must be 0 or more";
        }
        if (config.getMaxPages() < 1) {
            return "maxPages must be 1 or more";
        }
        for (String seed : config.getSeedUrls()) {
            String domain = UrlNormalizer.extractDomain(seed);
            if (domain.isEmpty() || !(seed.startsWith("http://") || seed.startsWith("https://"))) {
                return "Not a valid http(s) URL: " + seed;
            }
            if (!config.allowsDomain(domain)) {
                return "The seed URL's domain '" + domain + "' is not in allowedDomains";
            }
        }
        return null;
    }

    private static List<Map<String, Object>> workers(Map<String, String> pagesByWorker, Set<String> online) {
        Set<String> ids = new TreeSet<>(online);
        ids.addAll(pagesByWorker.keySet());

        List<Map<String, Object>> workers = new ArrayList<>();
        for (String id : ids) {
            workers.add(Map.of(
                    "id", id,
                    "online", online.contains(id),
                    "pagesIndexed", Long.parseLong(pagesByWorker.getOrDefault(id, "0"))));
        }
        return workers;
    }
}
