package com.yash.crawler.service;

import com.yash.crawler.model.Page;
import com.yash.crawler.repository.PageRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.query.TextCriteria;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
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
    private PageRepository pageRepository;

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
        searchService = new SearchService(pageRepository, redisTemplate, objectMapper);
    }

    @Test
    @DisplayName("Search with matching results returns ranked list with snippets")
    void searchWithResults() {
        // Set up a mock page result
        Page page = new Page(
                "https://example.com/test",
                "abc123hash",
                "Test Page Title",
                "This is some test content about web crawlers and search engines.",
                "example.com",
                1,
                Instant.now(),
                5
        );
        page.setScore(1.5f);

        when(valueOps.get(anyString())).thenReturn(null); // No cache hit
        when(pageRepository.findAllBy(any(TextCriteria.class), any(Pageable.class)))
                .thenReturn(List.of(page));

        List<Map<String, Object>> results = searchService.search("web crawlers", 10);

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
        List<Map<String, Object>> results = searchService.search("", 10);
        assertTrue(results.isEmpty());

        results = searchService.search(null, 10);
        assertTrue(results.isEmpty());
    }

    @Test
    @DisplayName("Search with no matches returns empty list (not an error)")
    void noMatchesReturnsEmptyList() {
        when(valueOps.get(anyString())).thenReturn(null);
        when(pageRepository.findAllBy(any(TextCriteria.class), any(Pageable.class)))
                .thenReturn(List.of());

        List<Map<String, Object>> results = searchService.search("nonexistent term", 10);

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

        List<Map<String, Object>> results = searchService.search("cached query", 10);

        assertNotNull(results);
        assertEquals(1, results.size());
        assertEquals("https://cached.com", results.get(0).get("url"));

        // MongoDB should NOT be called when cache hits
        verify(pageRepository, never()).findAllBy(any(TextCriteria.class), any(Pageable.class));
    }

    @Test
    @DisplayName("Searches with different limits are cached separately")
    void cacheKeyIncludesLimit() {
        when(pageRepository.findAllBy(any(TextCriteria.class), any(Pageable.class))).thenReturn(List.of());

        searchService.search("crawler", 5);
        searchService.search("crawler", 20);

        verify(valueOps).set(eq("cache:search:5:crawler"), anyString(), any(Duration.class));
        verify(valueOps).set(eq("cache:search:20:crawler"), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("Snippet generation finds query term and extracts surrounding context")
    void snippetContainsQueryContext() {
        Page page = new Page(
                "https://example.com",
                "hash",
                "Title",
                "The quick brown fox jumps over the lazy dog. Web crawlers are fascinating pieces of software.",
                "example.com",
                0,
                Instant.now(),
                0
        );
        page.setScore(1.0f);

        when(valueOps.get(anyString())).thenReturn(null);
        when(pageRepository.findAllBy(any(TextCriteria.class), any(Pageable.class)))
                .thenReturn(List.of(page));

        List<Map<String, Object>> results = searchService.search("crawlers", 10);

        String snippet = results.get(0).get("snippet").toString();
        assertTrue(snippet.contains("crawlers"), "Snippet should contain the query term");
    }
}
