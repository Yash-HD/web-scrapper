package com.yash.crawler.model;

import java.util.List;

/**
 * Configuration for one crawl, provided via POST /crawl/start.
 * Defines the seed URLs and all limits. maxDepth and maxPages are null until defaults are applied.
 */
public class CrawlConfig {

    private List<String> seedUrls;
    private Integer maxDepth;
    private List<String> allowedDomains;
    private Integer maxPages;

    public CrawlConfig() {
    }

    public CrawlConfig(List<String> seedUrls, Integer maxDepth, List<String> allowedDomains, Integer maxPages) {
        this.seedUrls = seedUrls;
        this.maxDepth = maxDepth;
        this.allowedDomains = allowedDomains;
        this.maxPages = maxPages;
    }

    /** True if the domain may be crawled. An empty list allows every domain, but never a missing one. */
    public boolean allowsDomain(String domain) {
        if (domain == null || domain.isEmpty()) {
            return false;
        }
        return allowedDomains == null || allowedDomains.isEmpty() || allowedDomains.contains(domain);
    }

    // --- Getters and Setters ---

    public List<String> getSeedUrls() {
        return seedUrls;
    }

    public void setSeedUrls(List<String> seedUrls) {
        this.seedUrls = seedUrls;
    }

    public Integer getMaxDepth() {
        return maxDepth;
    }

    public void setMaxDepth(Integer maxDepth) {
        this.maxDepth = maxDepth;
    }

    public List<String> getAllowedDomains() {
        return allowedDomains;
    }

    public void setAllowedDomains(List<String> allowedDomains) {
        this.allowedDomains = allowedDomains;
    }

    public Integer getMaxPages() {
        return maxPages;
    }

    public void setMaxPages(Integer maxPages) {
        this.maxPages = maxPages;
    }

    @Override
    public String toString() {
        return "CrawlConfig{seedUrls=" + seedUrls + ", maxDepth=" + maxDepth +
               ", allowedDomains=" + allowedDomains + ", maxPages=" + maxPages + "}";
    }
}
