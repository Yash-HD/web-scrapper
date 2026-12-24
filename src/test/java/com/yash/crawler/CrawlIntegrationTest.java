package com.yash.crawler;

import com.sun.net.httpserver.HttpServer;
import com.yash.crawler.messaging.CrawlMessagePublisher;
import com.yash.crawler.messaging.QueueMonitor;
import com.yash.crawler.model.CrawlConfig;
import com.yash.crawler.model.CrawlMessage;
import com.yash.crawler.model.Page;
import com.yash.crawler.model.Ranking;
import com.yash.crawler.model.SearchHit;
import com.yash.crawler.model.TopPage;
import com.yash.crawler.repository.LinkGraphStore;
import com.yash.crawler.repository.PageStore;
import com.yash.crawler.service.CrawlSessionService;
import com.yash.crawler.service.CrawlSessionService.Progress;
import com.yash.crawler.service.DeduplicationService;
import com.yash.crawler.service.DeduplicationService.Claim;
import com.yash.crawler.service.RateLimiterService;
import com.yash.crawler.util.UrlNormalizer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MongoDBContainer;
import org.testcontainers.containers.RabbitMQContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Runs a real worker against real RabbitMQ, Redis and MongoDB, crawling a small local site.
 * Skipped when Docker is not running.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "crawler.claim-lease-ms=2000",
        "crawler.defaults.rate-limit-per-domain=1000",
        "crawler.pagerank-check-interval-ms=300",
        "messaging.retry-delay-ms=300"
})
@ActiveProfiles("worker")
@DirtiesContext  // closes the application before the containers stop
class CrawlIntegrationTest {

    @Container
    @ServiceConnection
    static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:3-management");

    @Container
    @ServiceConnection
    static final MongoDBContainer MONGODB = new MongoDBContainer("mongo:7");

    @Container
    @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @Autowired
    private CrawlSessionService sessionService;
    @Autowired
    private DeduplicationService deduplicationService;
    @Autowired
    private RateLimiterService rateLimiterService;
    @Autowired
    private CrawlMessagePublisher publisher;
    @Autowired
    private QueueMonitor queueMonitor;
    @Autowired
    private RabbitTemplate rabbitTemplate;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private PageStore pageStore;
    @Autowired
    private LinkGraphStore linkGraphStore;
    @Autowired
    private MongoTemplate mongoTemplate;

    private final Map<String, AtomicInteger> requests = new ConcurrentHashMap<>();
    private final AtomicInteger robotsRequests = new AtomicInteger();
    private HttpServer site;

    /** A site of 31 pages: every page links to "/", /page/1-30 and /private/, which robots.txt disallows. */
    @BeforeEach
    void startSite() throws IOException {
        mongoTemplate.remove(new Query(), "pages");
        mongoTemplate.remove(new Query(), "page_links");
        site = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        site.setExecutor(Executors.newFixedThreadPool(10));
        site.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.computeIfAbsent(path, p -> new AtomicInteger()).incrementAndGet();
            String links = IntStream.rangeClosed(1, 30)
                    .mapToObj(i -> "<a href='/page/" + i + "'>" + i + "</a>")
                    .collect(Collectors.joining());
            byte[] body = ("<title>Page " + path + "</title><a href='/'>Home</a><a href='/private/'>Private</a>" + links)
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        site.createContext("/robots.txt", exchange -> {
            robotsRequests.incrementAndGet();
            byte[] body = "User-agent: *\nDisallow: /private/".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        site.start();
    }

    @AfterEach
    void stopSite() {
        site.stop(0);
    }

    @Test
    @DisplayName("Every page is fetched exactly once, although pages link to each other hundreds of times")
    void crawlsEachPageOnce() {
        Progress progress = awaitCompleted(start(500));

        assertEquals(31, progress.indexed());
        assertEquals(1, progress.blocked());
        assertEquals(31, storedPages());
        assertEquals(31, requests.size());
        assertEquals(1, robotsRequests.get());
        requests.forEach((path, count) -> assertEquals(1, count.get(), path));
    }

    @Test
    @DisplayName("Crawling the same site again fetches it again and keeps one document per page")
    void repeatCrawlWorks() {
        awaitCompleted(start(500));
        Progress second = awaitCompleted(start(500));

        assertEquals(31, second.indexed());
        assertEquals(31, storedPages());
    }

    @Test
    @DisplayName("Parallel workers never exceed maxPages")
    void pageCapIsExact() {
        Progress progress = awaitCompleted(start(12));

        assertEquals(12, progress.indexed());
        assertEquals(12, storedPages());
    }

    @Test
    @DisplayName("A URL claimed by a worker that died is processed by another one after the lease expires")
    void recoversFromCrashedWorker() {
        CrawlConfig config = new CrawlConfig(List.of(url("/")), 0, List.of(), 500);
        String crawlId = sessionService.create(config);
        sessionService.addPending(crawlId, config.getSeedUrls(), false);

        // The dead worker had claimed the URL but never finished it, so RabbitMQ redelivers the message
        assertEquals(Claim.CLAIMED, deduplicationService.claim(crawlId, url("/"), "dead-worker"));
        publisher.publish(List.of(new CrawlMessage(crawlId, url("/"), 0, null)));

        Progress progress = awaitCompleted(crawlId);
        assertEquals(1, progress.indexed());
        assertEquals(1, requests.get("/").get());
    }

    @Test
    @DisplayName("If a worker died after marking links as pending but before queueing them, they are queued again")
    void recoversUnqueuedLinks() {
        CrawlConfig config = new CrawlConfig(List.of(url("/")), 1, List.of(), 500);
        String crawlId = sessionService.create(config);
        sessionService.addPending(crawlId, List.of(url("/"), url("/page/1"), url("/page/2")), false);

        publisher.publish(List.of(new CrawlMessage(crawlId, url("/"), 0, null).retry(false)));

        assertEquals(31, awaitCompleted(crawlId).indexed());
    }

    @Test
    @DisplayName("The same message delivered twice is indexed once")
    void duplicateMessageIsHarmless() {
        CrawlConfig config = new CrawlConfig(List.of(url("/")), 0, List.of(), 500);
        String crawlId = sessionService.create(config);
        sessionService.addPending(crawlId, config.getSeedUrls(), false);
        CrawlMessage message = new CrawlMessage(crawlId, url("/"), 0, null);

        publisher.publish(List.of(message, message, message));

        awaitCompleted(crawlId);
        await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertEquals(1, sessionService.progress(crawlId).indexed());
            assertEquals(1, requests.get("/").get());
            assertEquals(1, storedPages());
        });
    }

    @Test
    @DisplayName("A message that can't be read goes to the dead-letter queue instead of blocking the worker")
    void unreadableMessageIsDeadLettered() {
        long before = queueMonitor.deadLetterQueueDepth();

        rabbitTemplate.send(MessageBuilder.withBody("{ not json".getBytes(StandardCharsets.UTF_8))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON).build());

        await().atMost(Duration.ofSeconds(10))
                .until(() -> queueMonitor.deadLetterQueueDepth() == before + 1);
    }

    @Test
    @DisplayName("The rate limit holds across parallel threads")
    void rateLimitHolds() throws Exception {
        RateLimiterService limiter = new RateLimiterService(redisTemplate, 5);
        List<Long> permitTimes = new CopyOnWriteArrayList<>();
        ExecutorService threads = Executors.newFixedThreadPool(15);
        for (int i = 0; i < 15; i++) {
            threads.submit(() -> {
                assertTrue(limiter.acquirePermit("limited.example"));
                permitTimes.add(System.nanoTime());
                return null;
            });
        }
        threads.shutdown();
        assertTrue(threads.awaitTermination(15, TimeUnit.SECONDS));

        // 15 requests at 5 per second need two full extra windows
        List<Long> sorted = permitTimes.stream().sorted().toList();
        assertEquals(15, sorted.size());
        long elapsedMs = Duration.ofNanos(sorted.get(14) - sorted.get(0)).toMillis();
        assertTrue(elapsedMs >= 1900, "15 permits were granted within " + elapsedMs + " ms");
    }

    @Test
    @DisplayName("After a crawl, every page gets a PageRank without anyone asking for it")
    void pageRankFollowsCrawl() {
        awaitCompleted(start(500));

        await().atMost(Duration.ofSeconds(10)).until(() -> pageStore.topPages(100).size() == 31);
        double sum = pageStore.topPages(100).stream().mapToDouble(TopPage::pageRank).sum();
        assertEquals(31, sum, 0.01, "Ranks are multiples of the average, so the average is 1");
    }

    @Test
    @DisplayName("Between pages with the same text, search puts the one with more links to it first")
    void searchUsesPageRank() {
        savePage("https://a.example/", "https://hub.example/");
        savePage("https://b.example/", "https://hub.example/", "https://not-crawled.example/");
        savePage("https://hub.example/", "https://a.example/");
        redisTemplate.opsForValue().increment("pagerank:index-version");

        await().atMost(Duration.ofSeconds(10)).until(() -> pageStore.topPages(10).size() == 3);

        List<SearchHit> ranked = pageStore.search("apples", Ranking.PAGERANK, 10);
        assertEquals(List.of("https://hub.example/", "https://a.example/", "https://b.example/"),
                ranked.stream().map(SearchHit::url).toList());

        List<SearchHit> textOnly = pageStore.search("apples", Ranking.TEXT, 10);
        assertEquals(1, textOnly.stream().map(SearchHit::score).distinct().count());
    }

    @Test
    @DisplayName("The API runs without the worker's parts and answers searches")
    void apiAnswersSearches() {
        savePage("https://a.example/");

        try (ConfigurableApplicationContext api = new SpringApplicationBuilder(WebCrawlerApplication.class)
                .profiles("api")
                .run("--server.port=0",
                        "--spring.rabbitmq.host=" + RABBITMQ.getHost(),
                        "--spring.rabbitmq.port=" + RABBITMQ.getAmqpPort(),
                        "--spring.data.mongodb.uri=" + MONGODB.getReplicaSetUrl(),
                        "--spring.data.redis.host=" + REDIS.getHost(),
                        "--spring.data.redis.port=" + REDIS.getMappedPort(6379))) {
            String search = "http://localhost:" + api.getEnvironment().getProperty("local.server.port")
                    + "/search?q={text}&ranking={ranking}";
            RestTemplate http = new RestTemplate();

            assertEquals(1, http.getForObject(search, Map.class, "apples", "pagerank").get("resultCount"));
            assertThrows(HttpClientErrorException.BadRequest.class,
                    () -> http.getForObject(search, Map.class, "apples", "unknown"));
        }
    }

    private void savePage(String url, String... links) {
        pageStore.save(new Page(url, UrlNormalizer.hash(url), "Fruit", "All about apples",
                "example", 0, Instant.now(), links.length));
        linkGraphStore.saveLinks(UrlNormalizer.hash(url),
                Stream.of(links).map(UrlNormalizer::hash).toList());
    }

    private long storedPages() {
        return mongoTemplate.count(new Query(), "pages");
    }

    private String start(int maxPages) {
        CrawlConfig config = new CrawlConfig(List.of(url("/")), 2, List.of("127.0.0.1"), maxPages);
        String crawlId = sessionService.create(config);
        publisher.publish(sessionService.addPending(crawlId, config.getSeedUrls(), false).stream()
                .map(url -> new CrawlMessage(crawlId, url, 0, null))
                .toList());
        return crawlId;
    }

    private Progress awaitCompleted(String crawlId) {
        await().atMost(Duration.ofSeconds(20))
                .until(() -> sessionService.progress(crawlId).state().equals("COMPLETED"));
        return sessionService.progress(crawlId);
    }

    private String url(String path) {
        return "http://127.0.0.1:" + site.getAddress().getPort() + path;
    }
}
