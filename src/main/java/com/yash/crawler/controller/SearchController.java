package com.yash.crawler.controller;

import com.yash.crawler.model.Ranking;
import com.yash.crawler.model.TopPage;
import com.yash.crawler.service.SearchService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * REST controller for the search API.
 * Queries the MongoDB text index over crawled pages.
 *
 * GET /search?q=<query>&limit=20 — returns ranked results with snippets.
 *     &ranking=pagerank (default) combines text relevance with PageRank, &ranking=text ignores it.
 *     Empty results return 200 OK with "results": [], not an error.
 * GET /search/top — returns the pages with the highest PageRank.
 */
@RestController
@Profile("api")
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
            @RequestParam(value = "ranking", defaultValue = "pagerank") String ranking,
            @RequestParam(value = "limit", defaultValue = "20") int limit) {

        log.info("Search request: q='{}', ranking={}, limit={}", query, ranking, limit);

        Ranking parsedRanking;
        switch (ranking.toLowerCase(Locale.ROOT)) {
            case "pagerank" -> parsedRanking = Ranking.PAGERANK;
            case "text" -> parsedRanking = Ranking.TEXT;
            default -> {
                return ResponseEntity.badRequest().body(Map.of("error", "ranking must be pagerank or text"));
            }
        }

        List<Map<String, Object>> results = searchService.search(query, parsedRanking, clamp(limit));

        Map<String, Object> response = new HashMap<>();
        response.put("query", query);
        response.put("resultCount", results.size());
        response.put("results", results);

        return ResponseEntity.ok(response);
    }

    @GetMapping("/top")
    public List<TopPage> topPages(@RequestParam(value = "limit", defaultValue = "10") int limit) {
        return searchService.topPages(clamp(limit));
    }

    private static int clamp(int limit) {
        return limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
    }
}
