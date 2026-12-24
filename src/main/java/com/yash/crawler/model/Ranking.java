package com.yash.crawler.model;

/** How search results are ordered. */
public enum Ranking {
    /** Text relevance combined with PageRank. */
    PAGERANK,
    /** Text relevance only. */
    TEXT
}
