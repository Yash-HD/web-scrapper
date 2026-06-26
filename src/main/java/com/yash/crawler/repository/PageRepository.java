package com.yash.crawler.repository;

import com.yash.crawler.model.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.query.TextCriteria;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Spring Data MongoDB repository for crawled pages.
 * Provides text search via MongoDB's native text index and dedup-safe lookups by urlHash.
 */
@Repository
public interface PageRepository extends MongoRepository<Page, String> {

    /**
     * Find a page by its normalized URL hash — used as a belt-and-suspenders
     * dedup check alongside Redis SETNX.
     */
    Optional<Page> findByUrlHash(String urlHash);

    /**
     * Check if a page with the given URL already exists in MongoDB.
     */
    boolean existsByUrl(String url);

    /**
     * Full-text search using MongoDB's text index.
     * Results are scored and sorted by textScore (title weight 3, content weight 1).
     */
    List<Page> findAllBy(TextCriteria criteria, Pageable pageable);

    /**
     * Count total crawled pages — used for status endpoint.
     */
    long count();
}
