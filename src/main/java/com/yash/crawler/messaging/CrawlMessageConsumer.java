package com.yash.crawler.messaging;

import com.yash.crawler.model.CrawlMessage;
import com.yash.crawler.service.CrawlService;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.context.annotation.Profile;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * Consumes crawl messages from RabbitMQ's crawl-queue.
 * Only active in the "worker" profile.
 *
 * Each message is dispatched to the ExecutorService thread pool via CompletableFuture,
 * allowing the consumer thread to continue receiving messages without blocking on
 * individual page fetches. Manual acknowledgment ensures messages are only acked
 * after successful processing (or nacked for redelivery on failure).
 */
@Component
@Profile("worker")
public class CrawlMessageConsumer {

    private static final Logger log = LoggerFactory.getLogger(CrawlMessageConsumer.class);

    private final CrawlService crawlService;
    private final ExecutorService executorService;

    public CrawlMessageConsumer(CrawlService crawlService, ExecutorService executorService) {
        this.crawlService = crawlService;
        this.executorService = executorService;
    }

    @RabbitListener(queues = "${messaging.queue-name}", ackMode = "MANUAL")
    public void onMessage(CrawlMessage message,
                          Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag) {

        log.info("Received crawl job: url={}, depth={}", message.getUrl(), message.getDepth());

        CompletableFuture.runAsync(() -> {
            try {
                crawlService.processCrawlJob(message);
                // Acknowledge the message after successful processing
                channel.basicAck(deliveryTag, false);
                log.debug("Acked message for: {}", message.getUrl());
            } catch (Exception e) {
                log.error("Failed to process crawl job for: {}. Error: {}", message.getUrl(), e.getMessage(), e);
                try {
                    // Nack and requeue the message so another worker can try
                    channel.basicNack(deliveryTag, false, true);
                    log.warn("Nacked and requeued message for: {}", message.getUrl());
                } catch (IOException ioEx) {
                    log.error("Failed to nack message for: {}", message.getUrl(), ioEx);
                }
            }
        }, executorService);
    }
}
