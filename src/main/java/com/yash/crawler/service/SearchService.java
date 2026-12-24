package com.yash.crawler.service;

import com.yash.crawler.model.Ranking;
import com.yash.crawler.model.SearchHit;
import com.yash.crawler.model.TopPage;
import com.yash.crawler.repository.PageStore;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Search service — queries MongoDB's text index over the pages collection.
 * Results are sorted by text relevance (title matches weighted 3x body matches) and PageRank.
 *
 * Features:
 * - Snippet generation: extracts a ~200 character window around the first query term match
 * - Redis caching: search results cached for 60s to demonstrate caching with a real use case
 */
@Service
public class SearchService {

    private static final Logger log = LoggerFactory.getLogger(SearchService.class);
    private static final String CACHE_KEY_PREFIX = "cache:search:";
    private static final Duration CACHE_TTL = Duration.ofSeconds(60);
    private static final int SNIPPET_LENGTH = 200;

    private final PageStore pageStore;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public SearchService(PageStore pageStore,
                         StringRedisTemplate redisTemplate,
                         ObjectMapper objectMapper) {
        this.pageStore = pageStore;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Searches indexed pages using MongoDB text search.
     *
     * @param query   the search query string
     * @param ranking whether PageRank influences the order
     * @param limit   max number of results to return
     * @return list of search result maps with url, title, snippet, score, textScore, pageRank, domain
     */
    public List<Map<String, Object>> search(String query, Ranking ranking, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }

        String normalizedQuery = query.trim().toLowerCase();
        String cacheKey = CACHE_KEY_PREFIX + ranking + ":" + limit + ":" + normalizedQuery;

        // Check Redis cache first
        String cached = redisTemplate.opsForValue().get(cacheKey);
        if (cached != null) {
            log.debug("Cache hit for query: '{}'", normalizedQuery);
            try {
                return objectMapper.readValue(cached, new TypeReference<List<Map<String, Object>>>() {});
            } catch (JsonProcessingException e) {
                log.warn("Failed to deserialize cached search results, re-querying", e);
            }
        }

        List<SearchHit> hits = pageStore.search(query, ranking, limit);

        // Transform results with snippets
        List<Map<String, Object>> results = new ArrayList<>();
        for (SearchHit hit : hits) {
            Map<String, Object> result = new HashMap<>();
            result.put("url", hit.url());
            result.put("title", hit.title());
            result.put("snippet", generateSnippet(hit.content(), query));
            result.put("score", hit.score());
            result.put("textScore", hit.textScore());
            result.put("pageRank", hit.pageRank());
            result.put("domain", hit.domain());
            result.put("depth", hit.depth());
            result.put("crawledAt", hit.crawledAt() != null ? hit.crawledAt().toString() : null);
            results.add(result);
        }

        // Cache results in Redis
        try {
            String json = objectMapper.writeValueAsString(results);
            redisTemplate.opsForValue().set(cacheKey, json, CACHE_TTL);
            log.debug("Cached {} results for query: '{}'", results.size(), normalizedQuery);
        } catch (JsonProcessingException e) {
            log.warn("Failed to cache search results", e);
        }

        return results;
    }

    /** Returns the pages with the highest PageRank. */
    public List<TopPage> topPages(int limit) {
        return pageStore.topPages(limit);
    }

    /**
     * Generates a snippet by finding the first occurrence of any query term
     * in the content and extracting a ~200 character window around it.
     */
    private String generateSnippet(String content, String query) {
        if (content == null || content.isBlank()) {
            return "";
        }

        String lowerContent = content.toLowerCase();
        String[] queryTerms = query.toLowerCase().split("\\s+");

        // Find the earliest match position of any query term
        int bestPos = -1;
        for (String term : queryTerms) {
            int pos = lowerContent.indexOf(term);
            if (pos >= 0 && (bestPos < 0 || pos < bestPos)) {
                bestPos = pos;
            }
        }

        if (bestPos < 0) {
            // No exact match found — return the beginning of the content
            return content.substring(0, Math.min(content.length(), SNIPPET_LENGTH)) + "...";
        }

        // Extract a window around the match
        int start = Math.max(0, bestPos - SNIPPET_LENGTH / 4);
        int end = Math.min(content.length(), start + SNIPPET_LENGTH);

        String snippet = content.substring(start, end).trim();

        // Add ellipsis if truncated
        if (start > 0) snippet = "..." + snippet;
        if (end < content.length()) snippet = snippet + "...";

        return snippet;
    }
}
