package com.yash.crawler.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.TextIndexDefinition;

/**
 * MongoDB configuration.
 * Ensures required indexes are created at startup:
 * - Text index on title (weight 3) and content (weight 1) for search ranking
 * - Unique index on url for belt-and-suspenders dedup
 * - Index on urlHash for fast lookups
 * - Index on pageRank to list the top pages
 */
@Configuration
public class MongoConfig {

    private static final Logger log = LoggerFactory.getLogger(MongoConfig.class);

    @Bean
    public CommandLineRunner createMongoIndexes(MongoTemplate mongoTemplate) {
        return args -> {
            log.info("Ensuring MongoDB indexes on 'pages' collection...");

            // Text index: title (weight 3) + content (weight 1) for search ranking
            TextIndexDefinition textIndex = new TextIndexDefinition.TextIndexDefinitionBuilder()
                    .onField("title", 3F)
                    .onField("content", 1F)
                    .build();
            mongoTemplate.indexOps("pages").ensureIndex(textIndex);

            // Unique index on url (belt-and-suspenders dedup)
            mongoTemplate.indexOps("pages").ensureIndex(
                    new Index().on("url", Sort.Direction.ASC).unique()
            );

            // Index on urlHash for fast lookups
            mongoTemplate.indexOps("pages").ensureIndex(
                    new Index().on("urlHash", Sort.Direction.ASC)
            );

            mongoTemplate.indexOps("pages").ensureIndex(
                    new Index().on("pageRank", Sort.Direction.DESC)
            );

            log.info("MongoDB indexes ensured successfully");
        };
    }
}
