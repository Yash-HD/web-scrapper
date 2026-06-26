package com.yash.crawler.messaging;

import com.yash.crawler.model.CrawlMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Publishes crawl messages (URLs to be crawled) to the RabbitMQ crawl-queue.
 * Checks the Redis page counter against maxPages before publishing to enforce the page cap.
 */
@Component
public class CrawlMessagePublisher {

    private static final Logger log = LoggerFactory.getLogger(CrawlMessagePublisher.class);

    private final RabbitTemplate rabbitTemplate;
    private final StringRedisTemplate redisTemplate;

    @Value("${messaging.exchange-name}")
    private String exchangeName;

    @Value("${messaging.routing-key}")
    private String routingKey;

    private static final String PAGE_COUNT_KEY = "count:totalPages";

    public CrawlMessagePublisher(RabbitTemplate rabbitTemplate, StringRedisTemplate redisTemplate) {
        this.rabbitTemplate = rabbitTemplate;
        this.redisTemplate = redisTemplate;
    }

    /**
     * Publishes a crawl message to the queue if the page cap has not been reached.
     *
     * @param message  the crawl message to publish
     * @param maxPages the maximum number of pages allowed for this crawl session
     * @return true if the message was published, false if page cap was reached
     */
    public boolean publish(CrawlMessage message, int maxPages) {
        // Check page cap before publishing
        String countStr = redisTemplate.opsForValue().get(PAGE_COUNT_KEY);
        long currentCount = countStr != null ? Long.parseLong(countStr) : 0;

        if (currentCount >= maxPages) {
            log.info("Page cap reached ({}/{}). Skipping enqueue for: {}", currentCount, maxPages, message.getUrl());
            return false;
        }

        rabbitTemplate.convertAndSend(exchangeName, routingKey, message);
        log.debug("Published to crawl-queue: {}", message.getUrl());
        return true;
    }

    /**
     * Publishes a seed message without checking the page cap (seeds always go through).
     */
    public void publishSeed(CrawlMessage message) {
        rabbitTemplate.convertAndSend(exchangeName, routingKey, message);
        log.info("Published seed URL to crawl-queue: {}", message.getUrl());
    }
}
