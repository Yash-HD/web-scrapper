package com.yash.crawler.service;

/**
 * Redis key names. Everything about a crawl lives under its own crawl ID,
 * so crawls never share limits, counters or seen URLs.
 */
final class CrawlKeys {

    static final String LATEST = "crawl:latest";
    /** Counts every indexed page, to notice that PageRank is out of date. */
    static final String INDEX_VERSION = "pagerank:index-version";
    /** The INDEX_VERSION that PageRank was last calculated for. */
    static final String RANKED_VERSION = "pagerank:ranked-version";
    static final String PAGERANK_LOCK = "pagerank:lock";
    static final String WORKER_HEARTBEATS = "crawl:worker-heartbeats";

    private CrawlKeys() {
    }

    static String config(String crawlId) {
        return key(crawlId, "config");
    }

    /** Hash: state, startedAt, finishedAt, indexed, failed, blocked. */
    static String stats(String crawlId) {
        return key(crawlId, "stats");
    }

    /** Set of URL hashes that are queued or being processed. */
    static String pending(String crawlId) {
        return key(crawlId, "pending");
    }

    /** Set of URL hashes that are finished and must never be processed again. */
    static String done(String crawlId) {
        return key(crawlId, "done");
    }

    /** Set of URL hashes holding one of the crawl's maxPages slots. */
    static String reserved(String crawlId) {
        return key(crawlId, "reserved");
    }

    /** Hash: worker ID to number of pages it indexed. */
    static String workers(String crawlId) {
        return key(crawlId, "workers");
    }

    /** List of the most recently indexed pages, newest first. */
    static String recent(String crawlId) {
        return key(crawlId, "recent");
    }

    /** Short-lived marker showing which worker is processing a URL. */
    static String lease(String crawlId, String urlHash) {
        return key(crawlId, "lease:" + urlHash);
    }

    private static String key(String crawlId, String name) {
        return "crawl:" + crawlId + ":" + name;
    }
}
