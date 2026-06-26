package com.yash.crawler.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis configuration.
 * StringRedisTemplate is used throughout the application for:
 * - Dedup markers (SETNX)
 * - Page count (INCR)
 * - Rate limiting (sliding window counters)
 * - Search result caching
 * - Crawl config storage
 */
@Configuration
public class RedisConfig {

    @Bean
    public StringRedisTemplate stringRedisTemplate(RedisConnectionFactory connectionFactory) {
        return new StringRedisTemplate(connectionFactory);
    }
}
