package com.yash.crawler.model;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.index.TextIndexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * Represents a crawled web page stored in MongoDB.
 * Text index on title (weight 3) and content (weight 1) enables search ranking.
 */
@Document(collection = "pages")
public class Page {

    @Id
    private String id;

    @Indexed(unique = true)
    private String url;

    @Indexed
    private String urlHash;

    @TextIndexed(weight = 3)
    private String title;

    @TextIndexed(weight = 1)
    private String content;

    @Indexed
    private String domain;

    private int depth;

    private Instant crawledAt;

    private int outboundLinkCount;

    /** Importance as a multiple of the average page. Null until it is first calculated. */
    private Double pageRank;

    public Page() {
    }

    public Page(String url, String urlHash, String title, String content,
                String domain, int depth, Instant crawledAt, int outboundLinkCount) {
        this.url = url;
        this.urlHash = urlHash;
        this.title = title;
        this.content = content;
        this.domain = domain;
        this.depth = depth;
        this.crawledAt = crawledAt;
        this.outboundLinkCount = outboundLinkCount;
    }

    // --- Getters and Setters ---

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getUrlHash() {
        return urlHash;
    }

    public void setUrlHash(String urlHash) {
        this.urlHash = urlHash;
    }

    public String getTitle() {
        return title;
    }

    public void setTitle(String title) {
        this.title = title;
    }

    public String getContent() {
        return content;
    }

    public void setContent(String content) {
        this.content = content;
    }

    public String getDomain() {
        return domain;
    }

    public void setDomain(String domain) {
        this.domain = domain;
    }

    public int getDepth() {
        return depth;
    }

    public void setDepth(int depth) {
        this.depth = depth;
    }

    public Instant getCrawledAt() {
        return crawledAt;
    }

    public void setCrawledAt(Instant crawledAt) {
        this.crawledAt = crawledAt;
    }

    public int getOutboundLinkCount() {
        return outboundLinkCount;
    }

    public void setOutboundLinkCount(int outboundLinkCount) {
        this.outboundLinkCount = outboundLinkCount;
    }

    public Double getPageRank() {
        return pageRank;
    }

    public void setPageRank(Double pageRank) {
        this.pageRank = pageRank;
    }

    @Override
    public String toString() {
        return "Page{url='" + url + "', title='" + title + "', depth=" + depth + "}";
    }
}
