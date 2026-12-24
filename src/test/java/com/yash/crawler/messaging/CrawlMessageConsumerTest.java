package com.yash.crawler.messaging;

import com.yash.crawler.model.CrawlMessage;
import com.yash.crawler.service.CrawlMetrics;
import com.yash.crawler.service.CrawlService;
import com.yash.crawler.service.CrawlService.Result;
import com.yash.crawler.service.CrawlSessionService;
import com.yash.crawler.service.CrawlSessionService.Outcome;
import com.yash.crawler.service.WorkerIdentity;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;

/** Tests what happens to a message when processing it does not succeed. */
@ExtendWith(MockitoExtension.class)
class CrawlMessageConsumerTest {

    private static final int MAX_ATTEMPTS = 3;

    @Mock
    private CrawlService crawlService;
    @Mock
    private CrawlSessionService sessionService;
    @Mock
    private CrawlMessagePublisher publisher;

    private CrawlMessageConsumer consumer;
    private final CrawlMessage message = new CrawlMessage("crawl1", "https://example.com/", 0, null);

    @BeforeEach
    void setUp() {
        consumer = new CrawlMessageConsumer(
                crawlService, sessionService, publisher, null, new WorkerIdentity("worker-1"),
                new CrawlMetrics(new SimpleMeterRegistry()), MAX_ATTEMPTS);
    }

    @Test
    @DisplayName("A URL that has to wait is retried without counting a failure")
    void waitingIsNotAFailure() throws Exception {
        when(crawlService.processCrawlJob(any(), anyBoolean())).thenReturn(Result.RETRY_LATER);

        consumer.handle(message, false);

        CrawlMessage retry = retriedMessage();
        assertEquals(0, retry.getFailedAttempts());
        assertTrue(retry.isRetried());
    }

    @Test
    @DisplayName("A failure is retried and counted")
    void failureIsCounted() throws Exception {
        when(crawlService.processCrawlJob(any(), anyBoolean())).thenThrow(new IllegalStateException("boom"));

        consumer.handle(message, false);

        assertEquals(1, retriedMessage().getFailedAttempts());
    }

    @Test
    @DisplayName("After the last attempt the message goes to the dead-letter queue and the crawl moves on")
    void lastFailureGoesToDeadLetterQueue() throws Exception {
        message.setFailedAttempts(MAX_ATTEMPTS - 1);
        when(crawlService.processCrawlJob(any(), anyBoolean())).thenThrow(new IllegalStateException("boom"));

        consumer.handle(message, true);

        verify(publisher).publishToDeadLetterQueue(any());
        verify(publisher, never()).publishForRetry(any());
        verify(sessionService).finishWithoutPage("crawl1", "https://example.com/", Outcome.FAILED);
    }

    @Test
    @DisplayName("An outage of Redis never sends messages to the dead-letter queue")
    void outageDoesNotUseUpAttempts() throws Exception {
        message.setFailedAttempts(MAX_ATTEMPTS - 1);
        when(crawlService.processCrawlJob(any(), anyBoolean()))
                .thenThrow(new RedisConnectionFailureException("down"));

        consumer.handle(message, true);

        assertEquals(MAX_ATTEMPTS - 1, retriedMessage().getFailedAttempts());
        verify(publisher, never()).publishToDeadLetterQueue(any());
    }

    private CrawlMessage retriedMessage() {
        ArgumentCaptor<CrawlMessage> retry = ArgumentCaptor.forClass(CrawlMessage.class);
        verify(publisher).publishForRetry(retry.capture());
        return retry.getValue();
    }
}
