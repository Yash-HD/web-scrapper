package com.yash.crawler.repository;

import com.yash.crawler.model.Page;
import com.yash.crawler.model.Ranking;
import com.yash.crawler.model.SearchHit;
import com.yash.crawler.model.TopPage;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.AggregationOperation;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.TextCriteria;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import java.util.List;

import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

/** Reads and writes crawled pages. */
@Component
public class PageStore {

    private final MongoTemplate mongoTemplate;

    public PageStore(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    /**
     * Inserts the page, or updates the stored copy of the same page. Saving twice leaves one
     * document, so this is safe to repeat after a redelivery and refreshes pages on a recrawl.
     * The page keeps its PageRank until the next calculation.
     */
    public void save(Page page) {
        mongoTemplate.upsert(
                query(where("urlHash").is(page.getUrlHash())),
                new Update()
                        .set("url", page.getUrl())
                        .set("title", page.getTitle())
                        .set("content", page.getContent())
                        .set("domain", page.getDomain())
                        .set("depth", page.getDepth())
                        .set("crawledAt", page.getCrawledAt())
                        .set("outboundLinkCount", page.getOutboundLinkCount()),
                Page.class);
    }

    /**
     * Finds the pages that match a search, best first.
     *
     * With Ranking.PAGERANK the text score is multiplied by 1 + log10(1 + pageRank). The logarithm
     * keeps very popular pages from drowning out better text matches: an average page gets a factor
     * of 1.3, and a page 100 times as important gets 3.0.
     */
    public List<SearchHit> search(String text, Ranking ranking, int limit) {
        Object score = ranking == Ranking.TEXT ? "$textScore" : Document.parse("""
                { $multiply: ["$textScore",
                              { $add: [1, { $log10: { $add: [1, { $ifNull: ["$pageRank", 0] }] } }] }] }
                """);
        return mongoTemplate.aggregate(Aggregation.newAggregation(
                Aggregation.match(TextCriteria.forDefaultLanguage().matching(text)),
                set("textScore", new Document("$meta", "textScore")),
                set("score", score),
                Aggregation.sort(Sort.Direction.DESC, "score"),
                Aggregation.limit(limit)
        ), "pages", SearchHit.class).getMappedResults();
    }

    /** Returns the pages with the highest PageRank. */
    public List<TopPage> topPages(int limit) {
        Query query = query(where("pageRank").exists(true))
                .with(Sort.by(Sort.Direction.DESC, "pageRank"))
                .limit(limit);
        query.fields().include("url", "title", "domain", "pageRank");
        return mongoTemplate.find(query, TopPage.class, "pages");
    }

    private static AggregationOperation set(String field, Object value) {
        return context -> new Document("$set", new Document(field, value));
    }
}
