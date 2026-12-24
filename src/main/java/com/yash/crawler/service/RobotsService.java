package com.yash.crawler.service;

import crawlercommons.robots.BaseRobotRules;
import crawlercommons.robots.SimpleRobotRulesParser;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Checks URLs against the robots.txt of their website, following RFC 9309:
 *   - 2xx: obey the rules in the file
 *   - 4xx: the site has no rules, so everything is allowed
 *   - 5xx, 429 or no answer: the rules are unknown, so nothing may be crawled for now
 *
 * The file is cached in Redis, so that all workers together fetch it about once per site,
 * and the parsed rules are cached in memory, so that a check normally costs nothing.
 * Being so rare, these requests don't go through the rate limiter.
 */
@Service
public class RobotsService {

    private static final Logger log = LoggerFactory.getLogger(RobotsService.class);

    private static final Duration SHARED_TTL = Duration.ofHours(12);
    private static final Duration LOCAL_TTL = Duration.ofHours(1);
    private static final Duration UNREACHABLE_TTL = Duration.ofMinutes(1);
    private static final int MAX_LOCAL_SITES = 1_000;
    private static final int MAX_FILE_BYTES = 512 * 1024;
    private static final int FETCH_ATTEMPTS = 2;
    private static final long RETRY_DELAY_MS = 1_000;

    private final StringRedisTemplate redisTemplate;
    private final int fetchTimeoutMs;

    private final Map<String, CachedRules> localRules = new ConcurrentHashMap<>();

    // One lock per group of sites, so a slow site rarely holds up the others
    private final Object[] loadLocks = Stream.generate(Object::new).limit(64).toArray();

    public RobotsService(StringRedisTemplate redisTemplate,
                         @Value("${crawler.defaults.fetch-timeout-ms}") int fetchTimeoutMs) {
        this.redisTemplate = redisTemplate;
        this.fetchTimeoutMs = fetchTimeoutMs;
    }

    /**
     * Returns whether the site's robots.txt lets this crawler fetch the URL.
     *
     * @throws IOException if robots.txt can't be read, so the answer is unknown
     */
    public boolean isAllowed(String url) throws IOException, InterruptedException {
        String site = siteOf(url);
        CachedRules cached = localRules.get(site);
        if (cached == null || cached.isExpired()) {
            // Threads starting on a new site together wait here, so that only one fetches the file
            synchronized (loadLocks[Math.floorMod(site.hashCode(), loadLocks.length)]) {
                cached = load(site);
            }
        }
        return cached.rules().isAllowed(url);
    }

    private CachedRules load(String site) throws IOException, InterruptedException {
        CachedRules cached = localRules.get(site);
        if (cached != null && !cached.isExpired()) {
            return cached;
        }

        String robotsUrl = site + "/robots.txt";
        String content = redisTemplate.opsForValue().get(contentKey(site));
        if (content == null) {
            content = fetchAndShare(site, robotsUrl);
        }

        // The parser keeps state while parsing, so it can't be shared between threads
        BaseRobotRules rules = new SimpleRobotRulesParser().parseContent(
                robotsUrl, content.getBytes(StandardCharsets.UTF_8), "text/plain",
                List.of(PageFetcherService.USER_AGENT_NAME.toLowerCase(Locale.ROOT)));

        if (localRules.size() >= MAX_LOCAL_SITES) {
            localRules.clear();
        }
        CachedRules loaded = new CachedRules(rules, System.nanoTime() + LOCAL_TTL.toNanos());
        localRules.put(site, loaded);
        return loaded;
    }

    private String fetchAndShare(String site, String robotsUrl) throws IOException, InterruptedException {
        // Without this marker, every queued URL of an unreachable site would wait for the same timeouts
        if (Boolean.TRUE.equals(redisTemplate.hasKey(unreachableKey(site)))) {
            throw new IOException("Could not read " + robotsUrl + " a moment ago");
        }
        try {
            String content = fetch(robotsUrl);
            redisTemplate.opsForValue().set(contentKey(site), content, SHARED_TTL);
            return content;
        } catch (IOException e) {
            redisTemplate.opsForValue().set(unreachableKey(site), "1", UNREACHABLE_TTL);
            throw new IOException("Could not read " + robotsUrl + ": " + e.getMessage(), e);
        }
    }

    /** Returns the file's text, or an empty string if the site has none. */
    private String fetch(String robotsUrl) throws IOException, InterruptedException {
        IOException lastException = null;
        for (int attempt = 0; attempt < FETCH_ATTEMPTS; attempt++) {
            if (attempt > 0) {
                Thread.sleep(RETRY_DELAY_MS);
            }
            try {
                Connection.Response response = Jsoup.connect(robotsUrl)
                        .userAgent(PageFetcherService.USER_AGENT)
                        .timeout(fetchTimeoutMs)
                        .maxBodySize(MAX_FILE_BYTES)
                        .ignoreContentType(true)
                        .ignoreHttpErrors(true)
                        .execute();
                int status = response.statusCode();
                if (status >= 200 && status < 300) {
                    log.info("Loaded {}", robotsUrl);
                    return response.body();
                }
                if (status >= 400 && status < 500 && status != 429) {
                    log.info("No robots.txt at {} (HTTP {}), everything is allowed", robotsUrl, status);
                    return "";
                }
                lastException = new IOException("HTTP " + status);
            } catch (IOException e) {
                lastException = e;
            }
        }
        throw lastException;
    }

    /** Scheme, host and port: every combination has its own robots.txt. */
    private static String siteOf(String url) {
        URI uri = URI.create(url);
        return uri.getScheme() + "://" + uri.getRawAuthority();
    }

    private static String contentKey(String site) {
        return "robots:" + site;
    }

    private static String unreachableKey(String site) {
        return "robots-unreachable:" + site;
    }

    private record CachedRules(BaseRobotRules rules, long expiresAtNanos) {
        boolean isExpired() {
            return System.nanoTime() - expiresAtNanos >= 0;
        }
    }
}
