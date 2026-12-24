package com.yash.crawler.service;

import com.yash.crawler.model.Page;
import com.yash.crawler.repository.PageRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.query.TextCriteria;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Search service — queries MongoDB's text index over the pages collection.
 * Results are sorted by textScore (title matches weighted 3x body matches).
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

    private final PageRepository pageRepository;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    public SearchService(PageRepository pageRepository,
                         StringRedisTemplate redisTemplate,
                         ObjectMapper objectMapper) {
        this.pageRepository = pageRepository;
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * Searches indexed pages using MongoDB text search.
     *
     * @param query the search query string
     * @param limit max number of results to return
     * @return list of search result maps with url, title, snippet, score, domain
     */
    public List<Map<String, Object>> search(String query, int limit) {
        if (query == null || query.isBlank()) {
            return List.of();
        }

        String normalizedQuery = query.trim().toLowerCase();
        String cacheKey = CACHE_KEY_PREFIX + limit + ":" + normalizedQuery;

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

        // Query MongoDB text index
        TextCriteria criteria = TextCriteria.forDefaultLanguage().matching(query);
        PageRequest pageRequest = PageRequest.of(0, limit, Sort.by(Sort.Direction.DESC, "score"));

        List<Page> pages = pageRepository.findAllBy(criteria, pageRequest);

        // Transform results with snippets
        List<Map<String, Object>> results = new ArrayList<>();
        for (Page page : pages) {
            Map<String, Object> result = new HashMap<>();
            result.put("url", page.getUrl());
            result.put("title", page.getTitle());
            result.put("snippet", generateSnippet(page.getContent(), query));
            result.put("score", page.getScore());
            result.put("domain", page.getDomain());
            result.put("depth", page.getDepth());
            result.put("crawledAt", page.getCrawledAt() != null ? page.getCrawledAt().toString() : null);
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
