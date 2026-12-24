package com.yash.crawler.messaging;

import com.rabbitmq.client.Channel;
import com.yash.crawler.model.CrawlMessage;
import com.yash.crawler.service.CrawlMetrics;
import com.yash.crawler.service.CrawlService;
import com.yash.crawler.service.CrawlSessionService;
import com.yash.crawler.service.CrawlSessionService.Outcome;
import com.yash.crawler.service.WorkerIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;

/**
 * Consumes crawl messages. Only active in the "worker" profile.
 *
 * Each message is handed to the thread pool so the consumer thread never blocks on a page fetch.
 * A message is acknowledged only after its work is finished, or after a copy of it is safely in
 * the retry or dead-letter queue. If the worker dies before that, RabbitMQ delivers it again.
 */
@Component
@Profile("worker")
public class CrawlMessageConsumer {

    private static final Logger log = LoggerFactory.getLogger(CrawlMessageConsumer.class);

    private final CrawlService crawlService;
    private final CrawlSessionService sessionService;
    private final CrawlMessagePublisher publisher;
    private final ExecutorService executorService;
    private final WorkerIdentity workerIdentity;
    private final CrawlMetrics metrics;
    private final int maxAttempts;

    public CrawlMessageConsumer(CrawlService crawlService,
                                CrawlSessionService sessionService,
                                CrawlMessagePublisher publisher,
                                ExecutorService executorService,
                                WorkerIdentity workerIdentity,
                                CrawlMetrics metrics,
                                @Value("${messaging.max-attempts}") int maxAttempts) {
        this.crawlService = crawlService;
        this.sessionService = sessionService;
        this.publisher = publisher;
        this.executorService = executorService;
        this.workerIdentity = workerIdentity;
        this.metrics = metrics;
        this.maxAttempts = maxAttempts;
    }

    @RabbitListener(queues = "${messaging.queue-name}", ackMode = "MANUAL")
    public void onMessage(CrawlMessage message,
                          Channel channel,
                          @Header(AmqpHeaders.DELIVERY_TAG) long deliveryTag,
                          @Header(name = AmqpHeaders.REDELIVERED, defaultValue = "false") boolean redelivered) {
        CompletableFuture.runAsync(() -> {
            MDC.put("workerId", workerIdentity.id());
            try {
                handle(message, redelivered || message.isRetried());
                channel.basicAck(deliveryTag, false);
            } catch (Exception e) {
                log.error("Could not settle {}, returning it to the queue", message, e);
                returnToQueue(channel, deliveryTag);
            } finally {
                MDC.clear();
            }
        }, executorService);
    }

    /** Returns normally once it is safe to acknowledge the message. */
    void handle(CrawlMessage message, boolean redelivered) {
        try {
            if (crawlService.processCrawlJob(message, redelivered) == CrawlService.Result.RETRY_LATER) {
                retryLater(message.retry(false));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Worker is shutting down", e);
        } catch (Exception e) {
            handleFailure(message, e);
        }
    }

    private void handleFailure(CrawlMessage message, Exception e) {
        if (isInfrastructureProblem(e)) {
            // Redis, MongoDB or RabbitMQ is unavailable. That is not the message's fault,
            // so wait for as long as it takes without using up an attempt.
            log.warn("Service unavailable, retrying {} later: {}", message, e.getMessage());
            retryLater(message.retry(false));
            return;
        }

        CrawlMessage failed = message.retry(true);
        if (failed.getFailedAttempts() < maxAttempts) {
            log.warn("Attempt {}/{} failed for {}", failed.getFailedAttempts(), maxAttempts, message, e);
            retryLater(failed);
        } else {
            log.error("Giving up after {} attempts, moving to the dead-letter queue: {}", maxAttempts, message, e);
            publisher.publishToDeadLetterQueue(failed);
            metrics.messageDeadLettered();
            sessionService.finishWithoutPage(message.getCrawlId(), message.getUrl(), Outcome.FAILED);
        }
    }

    private void retryLater(CrawlMessage message) {
        publisher.publishForRetry(message);
        metrics.messageRetried();
    }

    private static boolean isInfrastructureProblem(Exception e) {
        return e instanceof DataAccessResourceFailureException
                || e instanceof QueryTimeoutException
                || e instanceof AmqpException;
    }

    private void returnToQueue(Channel channel, long deliveryTag) {
        try {
            channel.basicNack(deliveryTag, false, true);
        } catch (IOException | RuntimeException e) {
            // The channel is closed, so RabbitMQ already treats the message as undelivered
            log.warn("Could not return message, RabbitMQ will redeliver it: {}", e.getMessage());
        }
    }
}
