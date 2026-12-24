package com.yash.crawler.messaging;

import com.yash.crawler.model.CrawlMessage;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Publishes crawl messages. Every method waits until RabbitMQ confirms it has the messages and
 * throws if it does not, so callers can safely acknowledge the message they are working on.
 */
@Component
public class CrawlMessagePublisher {

    private static final long CONFIRM_TIMEOUT_MS = 10_000;

    private final RabbitTemplate rabbitTemplate;
    private final String exchangeName;
    private final String routingKey;
    private final String retryQueue;
    private final String deadLetterQueue;

    public CrawlMessagePublisher(RabbitTemplate rabbitTemplate,
                                 @Value("${messaging.exchange-name}") String exchangeName,
                                 @Value("${messaging.routing-key}") String routingKey,
                                 @Value("${messaging.retry-queue-name}") String retryQueue,
                                 @Value("${messaging.dead-letter-queue-name}") String deadLetterQueue) {
        this.rabbitTemplate = rabbitTemplate;
        this.exchangeName = exchangeName;
        this.routingKey = routingKey;
        this.retryQueue = retryQueue;
        this.deadLetterQueue = deadLetterQueue;
    }

    /** Queues messages for the workers. */
    public void publish(List<CrawlMessage> messages) {
        if (!messages.isEmpty()) {
            send(exchangeName, routingKey, messages);
        }
    }

    /** Parks a message in the retry queue, which returns it to the workers after a delay. */
    public void publishForRetry(CrawlMessage message) {
        // "" is RabbitMQ's default exchange, which routes by queue name
        send("", retryQueue, List.of(message));
    }

    /** Sets a message aside for inspection after it has failed too many times. */
    public void publishToDeadLetterQueue(CrawlMessage message) {
        send("", deadLetterQueue, List.of(message));
    }

    private void send(String exchange, String key, List<CrawlMessage> messages) {
        rabbitTemplate.invoke(operations -> {
            messages.forEach(message -> operations.convertAndSend(exchange, key, message));
            operations.waitForConfirmsOrDie(CONFIRM_TIMEOUT_MS);
            return null;
        });
    }
}
