package com.yash.crawler.model;

import java.time.Instant;

/**
 * A page that matched a search.
 *
 * @param textScore how well the text matches, from MongoDB
 * @param pageRank  importance as a multiple of the average page, or null if not calculated yet
 * @param score     the value that results are sorted by
 */
public record SearchHit(String url, String title, String content, String domain, int depth,
                        Instant crawledAt, double textScore, Double pageRank, double score) {
}
