package com.yash.crawler.messaging;

import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Reports how many messages are waiting in RabbitMQ. */
@Component
public class QueueMonitor {

    private final AmqpAdmin amqpAdmin;
    private final String queueName;
    private final String deadLetterQueueName;

    public QueueMonitor(AmqpAdmin amqpAdmin,
                        @Value("${messaging.queue-name}") String queueName,
                        @Value("${messaging.dead-letter-queue-name}") String deadLetterQueueName) {
        this.amqpAdmin = amqpAdmin;
        this.queueName = queueName;
        this.deadLetterQueueName = deadLetterQueueName;
    }

    /** Messages no worker has picked up yet, across all crawls. */
    public long crawlQueueDepth() {
        return depth(queueName);
    }

    public long deadLetterQueueDepth() {
        return depth(deadLetterQueueName);
    }

    private long depth(String queue) {
        QueueInformation info = amqpAdmin.getQueueInfo(queue);
        return info != null ? info.getMessageCount() : 0;
    }
}
