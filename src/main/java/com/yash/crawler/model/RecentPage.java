package com.yash.crawler.model;

import java.time.Instant;

/** A recently indexed page, as shown on the dashboard. */
public record RecentPage(String url, String title, int depth, String workerId, Instant crawledAt) {
}
