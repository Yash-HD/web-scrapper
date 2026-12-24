package com.yash.crawler.service;

import com.yash.crawler.messaging.CrawlMessagePublisher;
import com.yash.crawler.model.CrawlConfig;
import com.yash.crawler.model.CrawlMessage;
import com.yash.crawler.model.Page;
import com.yash.crawler.repository.PageStore;
import com.yash.crawler.service.CrawlSessionService.Outcome;
import com.yash.crawler.service.DeduplicationService.Claim;
import com.yash.crawler.util.UrlNormalizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates the crawl pipeline for a single URL:
 *
 * 1. Drop the URL if its crawl was stopped or has expired
 * 2. Claim the URL (dedup) so no other worker processes it at the same time
 * 3. Check depth, domain and page cap
 * 4. Check the website's robots.txt
 * 5. Wait for the domain's rate limit
 * 6. Fetch the page
 * 7. Save it to MongoDB
 * 8. Queue its links
 * 9. Mark the URL as done
 *
 * The order of 7, 8 and 9 matters. A URL is only marked done once its page and links are safe,
 * so a crash at any point leaves it unfinished and another worker repeats it. Every step can be
 * repeated without creating duplicates.
 */
@Service
public class CrawlService {

    private static final Logger log = LoggerFactory.getLogger(CrawlService.class);

    public enum Result {
        /** Nothing more to do for this message. */
        FINISHED,
        /** The URL can't be processed right now. Deliver the message again later. */
        RETRY_LATER
    }

    private final DeduplicationService deduplicationService;
    private final RobotsService robotsService;
    private final PageFetcherService pageFetcherService;
    private final RateLimiterService rateLimiterService;
    private final CrawlSessionService sessionService;
    private final CrawlMessagePublisher messagePublisher;
    private final PageStore pageStore;
    private final WorkerIdentity workerIdentity;

    public CrawlService(DeduplicationService deduplicationService,
                        RobotsService robotsService,
                        PageFetcherService pageFetcherService,
                        RateLimiterService rateLimiterService,
                        CrawlSessionService sessionService,
                        CrawlMessagePublisher messagePublisher,
                        PageStore pageStore,
                        WorkerIdentity workerIdentity) {
        this.deduplicationService = deduplicationService;
        this.robotsService = robotsService;
        this.pageFetcherService = pageFetcherService;
        this.rateLimiterService = rateLimiterService;
        this.sessionService = sessionService;
        this.messagePublisher = messagePublisher;
        this.pageStore = pageStore;
        this.workerIdentity = workerIdentity;
    }

    /**
     * Processes one crawl job from the queue.
     *
     * @param redelivered true if this message may have been partly processed before
     */
    public Result processCrawlJob(CrawlMessage message, boolean redelivered) throws InterruptedException {
        String crawlId = message.getCrawlId();
        String url = UrlNormalizer.normalize(message.getUrl());

        Optional<CrawlConfig> config = crawlId == null ? Optional.empty() : sessionService.findConfig(crawlId);
        if (config.isEmpty()) {
            log.info("Dropping message for unknown or expired crawl {}: {}", crawlId, url);
            return Result.FINISHED;
        }
        if (sessionService.isStopped(crawlId)) {
            sessionService.finishWithoutPage(crawlId, url, Outcome.SKIPPED);
            return Result.FINISHED;
        }

        String token = UUID.randomUUID().toString();
        Claim claim = deduplicationService.claim(crawlId, url, token);
        if (claim == Claim.DONE) {
            log.debug("Skipping (already done): {}", url);
            return Result.FINISHED;
        }
        if (claim == Claim.BUSY) {
            log.debug("Another worker holds {}, checking again later", url);
            return Result.RETRY_LATER;
        }

        try {
            return crawl(crawlId, config.get(), url, message.getDepth(), redelivered);
        } finally {
            deduplicationService.release(crawlId, url, token);
        }
    }

    private Result crawl(String crawlId, CrawlConfig config, String url, int depth, boolean redelivered)
            throws InterruptedException {
        String domain = UrlNormalizer.extractDomain(url);

        if (depth > config.getMaxDepth() || !config.allowsDomain(domain)) {
            log.info("Skipping (outside crawl limits): {}", url);
            sessionService.finishWithoutPage(crawlId, url, Outcome.SKIPPED);
            return Result.FINISHED;
        }
        if (!sessionService.reservePage(crawlId, url, config.getMaxPages())) {
            log.debug("Skipping (page cap reached): {}", url);
            sessionService.finishWithoutPage(crawlId, url, Outcome.SKIPPED);
            return Result.FINISHED;
        }

        PageFetcherService.FetchResult fetched;
        try {
            if (!robotsService.isAllowed(url)) {
                log.info("Skipping (blocked by robots.txt): {}", url);
                sessionService.finishWithoutPage(crawlId, url, Outcome.BLOCKED);
                return Result.FINISHED;
            }
            if (!rateLimiterService.acquirePermit(domain)) {
                log.info("Rate limit for {} is busy, retrying later: {}", domain, url);
                return Result.RETRY_LATER;
            }
            fetched = pageFetcherService.fetch(url);
        } catch (IOException e) {
            log.warn("Could not fetch {}: {}", url, e.getMessage());
            sessionService.finishWithoutPage(crawlId, url, Outcome.FAILED);
            return Result.FINISHED;
        }

        Page page = new Page(url, UrlNormalizer.hash(url), fetched.title(), fetched.textContent(),
                domain, depth, Instant.now(), fetched.outboundLinks().size());
        pageStore.saveOrReplace(page);

        int queued = depth < config.getMaxDepth()
                ? queueLinks(crawlId, config, url, depth, fetched.outboundLinks(), redelivered)
                : 0;

        sessionService.finishIndexed(crawlId, page, workerIdentity.id());
        log.info("Indexed {} (depth={}, title='{}', queued {} links)", url, depth, fetched.title(), queued);
        return Result.FINISHED;
    }

    private int queueLinks(String crawlId, CrawlConfig config, String parentUrl, int parentDepth,
                           List<String> links, boolean redelivered) {
        if (sessionService.isCapReached(crawlId, config.getMaxPages())) {
            return 0;
        }
        List<String> candidates = links.stream()
                .map(UrlNormalizer::normalize)
                .filter(link -> config.allowsDomain(UrlNormalizer.extractDomain(link)))
                .distinct()
                .toList();

        List<CrawlMessage> messages = sessionService.addPending(crawlId, candidates, redelivered).stream()
                .map(link -> new CrawlMessage(crawlId, link, parentDepth + 1, parentUrl))
                .toList();
        messagePublisher.publish(messages);
        return messages.size();
    }
}
