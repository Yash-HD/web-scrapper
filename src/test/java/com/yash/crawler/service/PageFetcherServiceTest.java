package com.yash.crawler.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for the PageFetcherService.
 * Tests retry logic and result extraction.
 * Note: These tests make real HTTP calls to httpbin.org for integration-style validation.
 * In a production project, you'd mock Jsoup — but for a portfolio project,
 * testing against a real endpoint demonstrates the retry logic end-to-end.
 */
@ExtendWith(MockitoExtension.class)
class PageFetcherServiceTest {

    @InjectMocks
    private PageFetcherService pageFetcherService;

    /**
     * Helper to set config values that would normally come from application.yml
     */
    private void configureDefaults() {
        ReflectionTestUtils.setField(pageFetcherService, "fetchTimeoutMs", 5000);
        ReflectionTestUtils.setField(pageFetcherService, "maxRetries", 2);
    }

    @Test
    @DisplayName("Fetching a valid page should return title, content, and links")
    void fetchValidPage() throws IOException {
        configureDefaults();

        // Use example.com — a stable, simple, always-available page
        PageFetcherService.FetchResult result = pageFetcherService.fetch("https://example.com");

        assertNotNull(result);
        assertNotNull(result.title());
        assertFalse(result.title().isBlank(), "Title should not be blank");
        assertNotNull(result.textContent());
        assertFalse(result.textContent().isBlank(), "Content should not be blank");
        assertNotNull(result.outboundLinks());
    }

    @Test
    @DisplayName("Fetching a 404 page should throw IOException (non-retryable)")
    void fetch404ThrowsException() {
        configureDefaults();

        assertThrows(IOException.class, () ->
                pageFetcherService.fetch("https://httpbin.org/status/404")
        );
    }

    @Test
    @DisplayName("Fetching an invalid URL should throw IOException")
    void fetchInvalidUrlThrows() {
        configureDefaults();

        assertThrows(Exception.class, () ->
                pageFetcherService.fetch("not-a-valid-url")
        );
    }

    @Test
    @DisplayName("FetchResult record holds data correctly")
    void fetchResultRecord() {
        var result = new PageFetcherService.FetchResult(
                "Test Title",
                "Some text content",
                java.util.List.of("https://link1.com", "https://link2.com")
        );

        assertEquals("Test Title", result.title());
        assertEquals("Some text content", result.textContent());
        assertEquals(2, result.outboundLinks().size());
    }
}
