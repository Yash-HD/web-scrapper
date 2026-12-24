package com.yash.crawler.model;

/** A page with a high PageRank. */
public record TopPage(String url, String title, String domain, double pageRank) {
}
