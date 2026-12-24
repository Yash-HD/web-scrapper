package com.yash.crawler.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.*;

/** Tests robots.txt handling against a local HTTP server. */
@ExtendWith(MockitoExtension.class)
class RobotsServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOps;

    private final AtomicInteger requests = new AtomicInteger();
    private RobotsService robotsService;
    private HttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        robotsService = new RobotsService(redisTemplate, 2000);
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    @DisplayName("Obeys Disallow, and the more specific Allow inside it")
    void obeysRules() throws Exception {
        robotsTxtIs(200, """
                User-agent: *
                Disallow: /admin/
                Allow: /admin/help
                Disallow: /*?action=edit
                """);

        assertTrue(robotsService.isAllowed(url("/")));
        assertFalse(robotsService.isAllowed(url("/admin/users")));
        assertTrue(robotsService.isAllowed(url("/admin/help")));
        assertFalse(robotsService.isAllowed(url("/page?action=edit")));
    }

    @Test
    @DisplayName("Rules written for this crawler by name replace the general ones")
    void obeysRulesForThisCrawler() throws Exception {
        robotsTxtIs(200, """
                User-agent: *
                Disallow: /

                User-agent: DistributedWebCrawler
                Disallow: /secret/
                """);

        assertTrue(robotsService.isAllowed(url("/page")));
        assertFalse(robotsService.isAllowed(url("/secret/page")));
    }

    @Test
    @DisplayName("Everything is allowed when the site has no robots.txt")
    void missingFileAllowsEverything() throws Exception {
        robotsTxtIs(404, "Not found");

        assertTrue(robotsService.isAllowed(url("/anything")));
    }

    @Test
    @DisplayName("Nothing is allowed while the server can't deliver robots.txt")
    void serverErrorAllowsNothing() {
        robotsTxtIs(503, "Down");

        assertThrows(IOException.class, () -> robotsService.isAllowed(url("/anything")));

        verify(valueOps).set(startsWith("robots-unreachable:"), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("The file is fetched once per site and shared through Redis")
    void fileIsFetchedOnce() throws Exception {
        robotsTxtIs(200, "User-agent: *\nDisallow: /admin/");

        for (int i = 0; i < 10; i++) {
            robotsService.isAllowed(url("/page/" + i));
        }

        assertEquals(1, requests.get());
        verify(valueOps).set(startsWith("robots:"), anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("Rules another worker already stored in Redis are used without a request")
    void usesRulesFromRedis() throws Exception {
        when(valueOps.get(startsWith("robots:"))).thenReturn("User-agent: *\nDisallow: /admin/");

        assertFalse(robotsService.isAllowed(url("/admin/")));

        assertEquals(0, requests.get());
    }

    private void robotsTxtIs(int status, String body) {
        server.createContext("/robots.txt", exchange -> {
            requests.incrementAndGet();
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    private String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }
}
