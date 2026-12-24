package com.yash.crawler.config;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.script.RedisScript;

import java.util.List;

/**
 * Lua scripts, loaded from resources/redis. Redis runs each script atomically,
 * so no other worker can act between the check and the update inside it.
 */
public final class RedisScripts {

    public static final RedisScript<String> CLAIM_URL = load("claim_url", String.class);
    public static final RedisScript<Long> RELEASE_CLAIM = load("release_claim", Long.class);
    public static final RedisScript<Long> RESERVE_PAGE = load("reserve_page", Long.class);
    @SuppressWarnings("rawtypes")
    public static final RedisScript<List> FILTER_NEW_URLS = load("filter_new_urls", List.class);
    public static final RedisScript<Long> FINISH_URL = load("finish_url", Long.class);
    public static final RedisScript<Long> RATE_LIMIT = load("rate_limit", Long.class);

    private RedisScripts() {
    }

    private static <T> RedisScript<T> load(String name, Class<T> resultType) {
        return RedisScript.of(new ClassPathResource("redis/" + name + ".lua"), resultType);
    }
}
