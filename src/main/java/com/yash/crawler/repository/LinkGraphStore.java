package com.yash.crawler.repository;

import com.mongodb.client.model.BulkWriteOptions;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.WriteModel;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Stores which pages link to each other, and the PageRank calculated from that.
 *
 * Links are kept in their own collection, page_links, because a page can have hundreds of them and
 * search never needs them. Pages are identified by their URL hash.
 */
@Component
public class LinkGraphStore {

    private static final int BATCH_SIZE = 1_000;

    private final MongoTemplate mongoTemplate;

    public LinkGraphStore(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    /**
     * The crawled pages and the links between them.
     *
     * @param links links[i] holds the indexes of the pages that page i links to
     */
    public record LinkGraph(List<String> urlHashes, int[][] links) {
    }

    /** Stores a page's links, replacing those from an earlier crawl. */
    public void saveLinks(String urlHash, List<String> linkedUrlHashes) {
        mongoTemplate.save(new Document("_id", urlHash).append("links", linkedUrlHashes), "page_links");
    }

    /** Loads all pages and the links between them. Links to pages that were never crawled are left out. */
    public LinkGraph loadGraph() {
        List<String> urlHashes = new ArrayList<>();
        Map<String, Integer> indexes = new HashMap<>();
        for (Document page : mongoTemplate.getCollection("pages").find()
                .projection(new Document("urlHash", 1).append("_id", 0))) {
            String urlHash = page.getString("urlHash");
            if (urlHash != null && indexes.putIfAbsent(urlHash, urlHashes.size()) == null) {
                urlHashes.add(urlHash);
            }
        }

        int[][] links = new int[urlHashes.size()][0];
        for (Document entry : mongoTemplate.getCollection("page_links").find()) {
            Integer from = indexes.get(entry.getString("_id"));
            if (from != null) {
                links[from] = toIndexes(entry.getList("links", String.class).stream(), from, indexes);
            }
        }
        return new LinkGraph(urlHashes, links);
    }

    private static int[] toIndexes(Stream<String> urlHashes, int from, Map<String, Integer> indexes) {
        return urlHashes.map(indexes::get)
                .filter(Objects::nonNull)
                .mapToInt(Integer::intValue)
                .filter(to -> to != from) // a page can't vote for itself
                .distinct()
                .toArray();
    }

    /** Stores the rank of every page. */
    public void savePageRanks(List<String> urlHashes, double[] pageRanks) {
        List<WriteModel<Document>> batch = new ArrayList<>(BATCH_SIZE);
        for (int i = 0; i < pageRanks.length; i++) {
            batch.add(new UpdateOneModel<>(
                    new Document("urlHash", urlHashes.get(i)),
                    new Document("$set", new Document("pageRank", pageRanks[i]))));
            if (batch.size() == BATCH_SIZE || i == pageRanks.length - 1) {
                mongoTemplate.getCollection("pages").bulkWrite(batch, new BulkWriteOptions().ordered(false));
                batch.clear();
            }
        }
    }
}
