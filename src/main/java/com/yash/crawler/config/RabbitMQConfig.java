package com.yash.crawler.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * RabbitMQ infrastructure: declares the crawl queue, exchange, binding,
 * and configures Jackson JSON message converter so CrawlMessage objects
 * are automatically serialized/deserialized.
 */
@Configuration
public class RabbitMQConfig {

    @Value("${messaging.queue-name}")
    private String queueName;

    @Value("${messaging.exchange-name}")
    private String exchangeName;

    @Value("${messaging.routing-key}")
    private String routingKey;

    @Bean
    public Queue crawlQueue() {
        // durable=true so messages survive broker restart
        return new Queue(queueName, true);
    }

    @Bean
    public DirectExchange crawlExchange() {
        return new DirectExchange(exchangeName);
    }

    @Bean
    public Binding crawlBinding(Queue crawlQueue, DirectExchange crawlExchange) {
        return BindingBuilder.bind(crawlQueue).to(crawlExchange).with(routingKey);
    }

    @Bean
    public MessageConverter jsonMessageConverter() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        return new Jackson2JsonMessageConverter(mapper);
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory,
                                         MessageConverter jsonMessageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setExchange(exchangeName);
        template.setRoutingKey(routingKey);
        template.setMessageConverter(jsonMessageConverter);
        return template;
    }
}
