package com.yash.crawler.model;

import java.io.Serializable;
import java.time.Instant;

/**
 * Message published to and consumed from the RabbitMQ crawl-queue.
 * Each message represents a single URL to be crawled.
 */
public class CrawlMessage implements Serializable {

    private String url;
    private int depth;
    private String parentUrl;
    private Instant enqueuedAt;

    public CrawlMessage() {
    }

    public CrawlMessage(String url, int depth, String parentUrl) {
        this.url = url;
        this.depth = depth;
        this.parentUrl = parentUrl;
        this.enqueuedAt = Instant.now();
    }

    // --- Getters and Setters ---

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

    @Override
    public String toString() {
        return "CrawlMessage{url='" + url + "', depth=" + depth + ", parentUrl='" + parentUrl + "'}";
    }
}
