package com.yash.crawler.controller;

import com.yash.crawler.service.SearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * REST controller for the search API.
 * Queries the MongoDB text index over crawled pages.
 *
 * GET /search?q=<query>&limit=20 — returns ranked results with snippets.
 * Empty results return 200 OK with "results": [], not an error.
 */
@RestController
@RequestMapping("/search")
public class SearchController {

    private static final Logger log = LoggerFactory.getLogger(SearchController.class);
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;

    private final SearchService searchService;

    public SearchController(SearchService searchService) {
        this.searchService = searchService;
    }

    @GetMapping
    public ResponseEntity<Map<String, Object>> search(
            @RequestParam("q") String query,
            @RequestParam(value = "limit", defaultValue = "20") int limit) {

        log.info("Search request: q='{}', limit={}", query, limit);

        // Clamp limit to valid range
        if (limit <= 0) limit = DEFAULT_LIMIT;
        if (limit > MAX_LIMIT) limit = MAX_LIMIT;

        List<Map<String, Object>> results = searchService.search(query, limit);

        Map<String, Object> response = new HashMap<>();
        response.put("query", query);
        response.put("resultCount", results.size());
        response.put("results", results);

        return ResponseEntity.ok(response);
    }
}
