package com.yash.crawler.model;

import java.util.List;

/**
 * Configuration for a crawl session, provided via POST /crawl/start.
 * Defines the seed URLs and all bounding constraints for the crawl.
 */
public class CrawlConfig {

    private List<String> seedUrls;
    private int maxDepth;
    private List<String> allowedDomains;
    private int maxPages;

    public CrawlConfig() {
    }

    public CrawlConfig(List<String> seedUrls, int maxDepth, List<String> allowedDomains, int maxPages) {
        this.seedUrls = seedUrls;
        this.maxDepth = maxDepth;
        this.allowedDomains = allowedDomains;
        this.maxPages = maxPages;
    }

    // --- Getters and Setters ---

    public List<String> getSeedUrls() {
        return seedUrls;
    }

    public void setSeedUrls(List<String> seedUrls) {
        this.seedUrls = seedUrls;
    }

    public int getMaxDepth() {
        return maxDepth;
    }

    public void setMaxDepth(int maxDepth) {
        this.maxDepth = maxDepth;
    }

    public List<String> getAllowedDomains() {
        return allowedDomains;
    }

    public void setAllowedDomains(List<String> allowedDomains) {
        this.allowedDomains = allowedDomains;
    }

    public int getMaxPages() {
        return maxPages;
    }

    public void setMaxPages(int maxPages) {
        this.maxPages = maxPages;
    }

    @Override
    public String toString() {
        return "CrawlConfig{seedUrls=" + seedUrls + ", maxDepth=" + maxDepth +
               ", allowedDomains=" + allowedDomains + ", maxPages=" + maxPages + "}";
    }
}
