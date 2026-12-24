package com.yash.crawler.repository;

import com.yash.crawler.model.Page;
import org.springframework.data.mongodb.core.FindAndReplaceOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/** Writes crawled pages. */
@Component
public class PageStore {

    private final MongoTemplate mongoTemplate;

    public PageStore(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    /**
     * Inserts the page, or replaces the stored copy of the same page. Saving twice leaves one
     * document, so this is safe to repeat after a redelivery and refreshes pages on a recrawl.
     */
    public void saveOrReplace(Page page) {
        mongoTemplate.findAndReplace(
                query(where("urlHash").is(page.getUrlHash())),
                page,
                FindAndReplaceOptions.options().upsert());
    }
}
