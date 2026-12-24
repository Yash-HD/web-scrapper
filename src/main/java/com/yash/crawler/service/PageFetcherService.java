package com.yash.crawler.service;

import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.jsoup.UnsupportedMimeTypeException;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Fetches and parses web pages using Jsoup.
 * Handles retries with exponential backoff for transient failures (5xx, timeout, connection reset).
 */
@Service
public class PageFetcherService {

    private static final Logger log = LoggerFactory.getLogger(PageFetcherService.class);

    @Value("${crawler.defaults.fetch-timeout-ms}")
    private int fetchTimeoutMs;

    @Value("${crawler.defaults.max-retries}")
    private int maxRetries;

    /** The name that websites use for this crawler in robots.txt. */
    static final String USER_AGENT_NAME = "DistributedWebCrawler";

    static final String USER_AGENT = USER_AGENT_NAME + "/1.0 (Portfolio Project; +https://github.com/Yash-HD/web-scrapper)";

    /**
     * Result of a successful page fetch — title, text content, and outbound links.
     */
    public record FetchResult(String title, String textContent, List<String> outboundLinks) {
    }

    /** A failure that would happen again, so it is never retried. */
    public static class PermanentFetchException extends IOException {
        public PermanentFetchException(String message) {
            super(message);
        }
    }

    /**
     * Fetches and parses a page with retry logic.
     * Retries up to maxRetries times with exponential backoff (1s, 2s, 4s) on:
     * - 5xx server errors and 429 (too many requests)
     * - Connection timeouts
     * - Connection resets / IO errors
     *
     * Other 4xx errors, malformed URLs and non-HTML content fail at once, because trying again
     * can't change the result.
     *
     * @param url the URL to fetch
     * @return FetchResult with extracted data
     * @throws IOException if the page can't be fetched
     */
    public FetchResult fetch(String url) throws IOException {
        IOException lastException = null;

        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                if (attempt > 0) {
                    long backoffMs = (long) Math.pow(2, attempt - 1) * 1000; // 1s, 2s, 4s
                    log.info("Retry attempt {}/{} for {} (backoff {}ms)", attempt, maxRetries, url, backoffMs);
                    Thread.sleep(backoffMs);
                }

                Connection.Response response = Jsoup.connect(url)
                        .userAgent(USER_AGENT)
                        .timeout(fetchTimeoutMs)
                        .followRedirects(true)
                        .maxBodySize(5 * 1024 * 1024) // 5MB max
                        .ignoreHttpErrors(true)
                        .execute();

                int statusCode = response.statusCode();

                // 4xx errors (except 429) are not retryable — the page is gone or forbidden
                if (statusCode >= 400 && statusCode < 500 && statusCode != 429) {
                    throw new PermanentFetchException("HTTP " + statusCode + " for: " + url);
                }

                // 5xx or 429 (rate limited) — retryable
                if (statusCode >= 500 || statusCode == 429) {
                    throw new IOException("Retryable HTTP error " + statusCode + " for: " + url);
                }

                // Success — parse the document
                Document doc = response.parse();

                String title = doc.title();
                String textContent = doc.body() != null ? doc.body().text() : "";
                List<String> outboundLinks = extractLinks(doc, url);

                log.debug("Fetched: {} (title='{}', links={})", url, title, outboundLinks.size());
                return new FetchResult(title, textContent, outboundLinks);

            } catch (PermanentFetchException e) {
                throw e;
            } catch (UnsupportedMimeTypeException | IllegalArgumentException e) {
                throw new PermanentFetchException(e.getMessage());
            } catch (IOException e) {
                lastException = e;
                if (attempt < maxRetries) {
                    log.warn("Fetch failed for {} (attempt {}/{}): {}", url, attempt + 1, maxRetries + 1, e.getMessage());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Interrupted during retry backoff for: " + url, e);
            }
        }

        log.error("All {} retries exhausted for: {}", maxRetries + 1, url);
        throw lastException != null ? lastException : new IOException("Failed to fetch: " + url);
    }

    /**
     * Extracts the distinct absolute outbound links from a parsed document.
     * Filters out non-HTTP(S) links, anchors, and mailto links.
     */
    private List<String> extractLinks(Document doc, String baseUrl) {
        Set<String> links = new LinkedHashSet<>();
        Elements anchors = doc.select("a[href]");

        for (Element anchor : anchors) {
            String href = anchor.absUrl("href");
            if (href.isEmpty()) {
                continue;
            }
            // Only follow http/https links
            if (href.startsWith("http://") || href.startsWith("https://")) {
                // Strip fragment
                int fragmentIndex = href.indexOf('#');
                if (fragmentIndex > 0) {
                    href = href.substring(0, fragmentIndex);
                }
                links.add(href);
            }
        }

        return new ArrayList<>(links);
    }
}
