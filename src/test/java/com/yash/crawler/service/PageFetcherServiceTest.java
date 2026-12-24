package com.yash.crawler.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for the PageFetcherService against a local HTTP server, so they need no internet access
 * and can count how many requests were really sent.
 */
class PageFetcherServiceTest {

    private final AtomicInteger requests = new AtomicInteger();
    private PageFetcherService pageFetcherService;
    private HttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        pageFetcherService = new PageFetcherService();
        ReflectionTestUtils.setField(pageFetcherService, "fetchTimeoutMs", 5000);
        ReflectionTestUtils.setField(pageFetcherService, "maxRetries", 1);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    @DisplayName("Extracts title, text and distinct http(s) links")
    void fetchValidPage() throws IOException {
        respond("/page", "text/html", """
                <title>Hello</title><body>Some text
                <a href="/a">A</a> <a href="/a#section">A again</a>
                <a href="https://other.com/b">B</a> <a href="mailto:me@example.com">Mail</a>""", 200);

        PageFetcherService.FetchResult result = pageFetcherService.fetch(url("/page"));

        assertEquals("Hello", result.title());
        assertTrue(result.textContent().contains("Some text"));
        assertEquals(List.of(url("/a"), "https://other.com/b"), result.outboundLinks());
    }

    @Test
    @DisplayName("404 fails at once, without retries")
    void notFoundIsNotRetried() {
        respond("/missing", "text/html", "", 404);

        assertThrows(IOException.class, () -> pageFetcherService.fetch(url("/missing")));

        assertEquals(1, requests.get());
    }

    @Test
    @DisplayName("A non-HTML file fails at once, without retries")
    void nonHtmlIsNotRetried() {
        respond("/image", "image/png", "not really a png", 200);

        assertThrows(IOException.class, () -> pageFetcherService.fetch(url("/image")));

        assertEquals(1, requests.get());
    }

    @Test
    @DisplayName("503 is retried and can succeed on a later attempt")
    void serverErrorIsRetried() throws IOException {
        respond("/flaky", "text/html", "<title>Recovered</title>", 503, 200);

        assertEquals("Recovered", pageFetcherService.fetch(url("/flaky")).title());

        assertEquals(2, requests.get());
    }

    @Test
    @DisplayName("A malformed URL is reported as an IOException")
    void malformedUrl() {
        assertThrows(IOException.class, () -> pageFetcherService.fetch("not-a-valid-url"));
    }

    /** Serves the given status codes in order, repeating the last one. */
    private void respond(String path, String contentType, String body, int... statuses) {
        server.createContext(path, exchange -> {
            int status = statuses[Math.min(requests.getAndIncrement(), statuses.length - 1)];
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", contentType);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }
}
