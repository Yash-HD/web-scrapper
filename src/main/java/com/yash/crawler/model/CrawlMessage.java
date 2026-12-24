package com.yash.crawler.model;

import java.time.Instant;

/**
 * Message published to and consumed from the RabbitMQ crawl-queue.
 * Each message represents a single URL to be crawled as part of one crawl.
 */
public class CrawlMessage {

    private String crawlId;
    private String url;
    private int depth;
    private String parentUrl;
    private Instant enqueuedAt;
    private boolean retried;
    private int failedAttempts;

    public CrawlMessage() {
    }

    public CrawlMessage(String crawlId, String url, int depth, String parentUrl) {
        this.crawlId = crawlId;
        this.url = url;
        this.depth = depth;
        this.parentUrl = parentUrl;
        this.enqueuedAt = Instant.now();
    }

    /**
     * Copies this message for another try.
     *
     * @param failed true to count a failed attempt, false if the URL only had to wait
     */
    public CrawlMessage retry(boolean failed) {
        CrawlMessage copy = new CrawlMessage(crawlId, url, depth, parentUrl);
        copy.enqueuedAt = enqueuedAt;
        copy.retried = true;
        copy.failedAttempts = failedAttempts + (failed ? 1 : 0);
        return copy;
    }

    // --- Getters and Setters ---

    public String getCrawlId() {
        return crawlId;
    }

    public void setCrawlId(String crawlId) {
        this.crawlId = crawlId;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public int getDepth() {
        return depth;
    }

    public void setDepth(int depth) {
        this.depth = depth;
    }

    public String getParentUrl() {
        return parentUrl;
    }

    public void setParentUrl(String parentUrl) {
        this.parentUrl = parentUrl;
    }

    public Instant getEnqueuedAt() {
        return enqueuedAt;
    }

    public void setEnqueuedAt(Instant enqueuedAt) {
        this.enqueuedAt = enqueuedAt;
    }

    public boolean isRetried() {
        return retried;
    }

    public void setRetried(boolean retried) {
        this.retried = retried;
    }

    public int getFailedAttempts() {
        return failedAttempts;
    }

    public void setFailedAttempts(int failedAttempts) {
        this.failedAttempts = failedAttempts;
    }

    @Override
    public String toString() {
        return "CrawlMessage{crawlId='" + crawlId + "', url='" + url + "', depth=" + depth + "}";
    }
}
