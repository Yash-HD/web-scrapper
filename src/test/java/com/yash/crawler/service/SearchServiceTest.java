package com.yash.crawler.service;

import com.yash.crawler.model.Ranking;
import com.yash.crawler.model.SearchHit;
import com.yash.crawler.repository.PageStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * Tests for the SearchService.
 * Verifies text search, snippet generation, Redis caching, and empty results.
 */
@ExtendWith(MockitoExtension.class)
class SearchServiceTest {

    @Mock
    private PageStore pageStore;

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    private SearchService searchService;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        searchService = new SearchService(pageStore, redisTemplate, objectMapper);
    }

    @Test
    @DisplayName("Search with matching results returns ranked list with snippets")
    void searchWithResults() {
        // Set up a mock page result
        SearchHit hit = new SearchHit(
                "https://example.com/test",
                "Test Page Title",
                "This is some test content about web crawlers and search engines.",
                "example.com",
                1,
                Instant.now(),
                1.5, 2.0, 2.2
        );

        when(valueOps.get(anyString())).thenReturn(null); // No cache hit
        when(pageStore.search(anyString(), any(Ranking.class), anyInt()))
                .thenReturn(List.of(hit));

        List<Map<String, Object>> results = searchService.search("web crawlers", Ranking.PAGERANK, 10);

        assertNotNull(results);
        assertEquals(1, results.size());
        assertEquals("https://example.com/test", results.get(0).get("url"));
        assertEquals("Test Page Title", results.get(0).get("title"));
        assertNotNull(results.get(0).get("snippet"));
        assertTrue(results.get(0).get("snippet").toString().length() > 0);
    }

    @Test
    @DisplayName("Empty query returns empty results list")
    void emptyQueryReturnsEmpty() {
        List<Map<String, Object>> results = searchService.search("", Ranking.PAGERANK, 10);
        assertTrue(results.isEmpty());

        results = searchService.search(null, Ranking.PAGERANK, 10);
        assertTrue(results.isEmpty());
    }

    @Test
    @DisplayName("Search with no matches returns empty list (not an error)")
    void noMatchesReturnsEmptyList() {
        when(valueOps.get(anyString())).thenReturn(null);
        when(pageStore.search(anyString(), any(Ranking.class), anyInt()))
                .thenReturn(List.of());

        List<Map<String, Object>> results = searchService.search("nonexistent term", Ranking.PAGERANK, 10);

        assertNotNull(results);
        assertTrue(results.isEmpty());
    }

    @Test
    @DisplayName("Cached results are returned from Redis without querying MongoDB")
    void cachedResultsSkipMongo() throws Exception {
        String cachedJson = objectMapper.writeValueAsString(List.of(
                Map.of("url", "https://cached.com", "title", "Cached Result")
        ));
        when(valueOps.get(anyString())).thenReturn(cachedJson);

        List<Map<String, Object>> results = searchService.search("cached query", Ranking.PAGERANK, 10);

        assertNotNull(results);
        assertEquals(1, results.size());
        assertEquals("https://cached.com", results.get(0).get("url"));

        // MongoDB should NOT be called when cache hits
        verifyNoInteractions(pageStore);
    }

    @Test
    @DisplayName("Searches with different limits or rankings are cached separately")
    void cacheKeyIncludesLimitAndRanking() {
        when(pageStore.search(anyString(), any(Ranking.class), anyInt())).thenReturn(List.of());

        searchService.search("crawler", Ranking.PAGERANK, 5);
        searchService.search("crawler", Ranking.PAGERANK, 20);
        searchService.search("crawler", Ranking.TEXT, 20);

        verify(valueOps).set(eq("cache:search:PAGERANK:5:crawler"), anyString(), any(Duration.class));
        verify(valueOps).set(eq("cache:search:PAGERANK:20:crawler"), anyString(), any(Duration.class));
        verify(valueOps).set(eq("cache:search:TEXT:20:crawler"), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("Snippet generation finds query term and extracts surrounding context")
    void snippetContainsQueryContext() {
        SearchHit hit = new SearchHit(
                "https://example.com",
                "Title",
                "The quick brown fox jumps over the lazy dog. Web crawlers are fascinating pieces of software.",
                "example.com",
                0,
                Instant.now(),
                1.0, null, 1.0
        );

        when(valueOps.get(anyString())).thenReturn(null);
        when(pageStore.search(anyString(), any(Ranking.class), anyInt()))
                .thenReturn(List.of(hit));

        List<Map<String, Object>> results = searchService.search("crawlers", Ranking.PAGERANK, 10);

        String snippet = results.get(0).get("snippet").toString();
        assertTrue(snippet.contains("crawlers"), "Snippet should contain the query term");
    }
}
