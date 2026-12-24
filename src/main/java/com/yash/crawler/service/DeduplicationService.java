package com.yash.crawler.service;

import com.yash.crawler.config.RedisScripts;
import com.yash.crawler.util.UrlNormalizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Two-layer deduplication, scoped to one crawl.
 *
 * Layer 1 (local, in-JVM): a set of URLs known to be finished. It only saves Redis
 * round-trips; it never decides that a URL is new.
 *
 * Layer 2 (distributed): Redis is the source of truth. A URL has two separate facts:
 *   - a lease (SET NX with an expiry): "a worker is processing this right now"
 *   - membership of the done set: "this is finished, never process it again"
 *
 * Why not a single "seen" marker? RabbitMQ delivers at least once. If a worker set
 * "seen" and then crashed, the redelivered message would look like a duplicate and the
 * page would be lost. With a lease, the claim of a dead worker simply expires and
 * another worker takes over.
 */
@Service
public class DeduplicationService {

    public enum Claim {
        /** The caller owns this URL and must process it. */
        CLAIMED,
        /** Another worker holds the lease, or held it when it died. Try again later. */
        BUSY,
        /** The URL is finished. */
        DONE
    }

    private static final int MAX_LOCAL_ENTRIES = 100_000;

    private final StringRedisTemplate redisTemplate;
    private final long leaseMs;
    private final Set<String> localDone = ConcurrentHashMap.newKeySet();

    public DeduplicationService(StringRedisTemplate redisTemplate,
                                @Value("${crawler.claim-lease-ms}") long leaseMs) {
        this.redisTemplate = redisTemplate;
        this.leaseMs = leaseMs;
    }

    /**
     * Tries to claim a URL.
     *
     * @param token unique to this attempt, so that only its owner can release the claim
     */
    public Claim claim(String crawlId, String url, String token) {
        String urlHash = UrlNormalizer.hash(url);
        if (localDone.contains(localKey(crawlId, urlHash))) {
            return Claim.DONE;
        }

        Claim claim = Claim.valueOf(redisTemplate.execute(
                RedisScripts.CLAIM_URL,
                List.of(CrawlKeys.done(crawlId), CrawlKeys.lease(crawlId, urlHash)),
                urlHash, token, String.valueOf(leaseMs)));

        if (claim == Claim.DONE) {
            rememberDone(crawlId, urlHash);
        }
        return claim;
    }

    /** Gives up a claim. Does nothing if the lease expired and another worker owns it now. */
    public void release(String crawlId, String url, String token) {
        redisTemplate.execute(
                RedisScripts.RELEASE_CLAIM,
                List.of(CrawlKeys.lease(crawlId, UrlNormalizer.hash(url))),
                token);
    }

    private void rememberDone(String crawlId, String urlHash) {
        // Dropping the cache is safe: the next lookup just goes to Redis
        if (localDone.size() >= MAX_LOCAL_ENTRIES) {
            localDone.clear();
        }
        localDone.add(localKey(crawlId, urlHash));
    }

    private static String localKey(String crawlId, String urlHash) {
        return crawlId + ":" + urlHash;
    }
}
