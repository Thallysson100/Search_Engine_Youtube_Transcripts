package com.elasticsearch.domain;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.elasticsearch.search.domain.EsClient;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import com.embedding.EmbeddingEngine;
import com.fasterxml.jackson.databind.node.ObjectNode;

public class EsClientTest {

    private static final Logger log = LoggerFactory.getLogger(EsClientTest.class);
    private static final EsClient esClient = new EsClient();


    @Test
    @DisplayName("Should test hybrid search reranking and pagination logic")
    void testRerankingAndPagination() {
        float[] embedding = null;
        String query = "What is the temperature of boilng point of water?";
        try (EmbeddingEngine embeddingEngine = new EmbeddingEngine()) {
            embedding = embeddingEngine.getEmbedding(query);
        
        } catch (Exception e) {
            log.error("Unexpected error during performance test", e);
            fail(e.getMessage());
        }
        log.info("Embedding vector size: {}", embedding != null ? embedding.length : "null");
        log.info("-------------------------------");

        int size = 50;
        int sizePage = 10;

        long start = System.nanoTime();
        SearchResponse<ObjectNode> bm25Response = esClient.simpleBM25Search(query, 0, size);
        long bm25DurationMs = (System.nanoTime() - start) / 1_000_000;
        List<Hit<ObjectNode>> bm25Hits = bm25Response.hits().hits();
        log.info("BM25 Response max score: {}", bm25Response.hits().maxScore());
        log.info("BM25 Response total hits: {}", bm25Hits.size());
        log.info("BM25 first hit: {}", bm25Hits.get(0));
        log.info("BM25 search time: {} ms", bm25DurationMs);
        log.info("------------------------------");

        start = System.nanoTime();
        SearchResponse<ObjectNode> knnResponse = esClient.simpleKnnSearch(embedding, 0, size);
        long knnDurationMs = (System.nanoTime() - start) / 1_000_000;
        List<Hit<ObjectNode>> knnHits = knnResponse.hits().hits();
        log.info("KNN Response max score: {}", knnResponse.hits().maxScore());
        log.info("KNN Response total hits: {}", knnHits.size());
        log.info("KNN first hit: {}", knnHits.get(0));
        log.info("KNN search time: {} ms", knnDurationMs);
        log.info("------------------------------");

        log.info("Total search time (BM25 + KNN): {} ms", bm25DurationMs + knnDurationMs);

        List<Hit<ObjectNode>> rrfPage = esClient.rerankHybridSearch(bm25Response, knnResponse, 1, sizePage);
        log.info("RRF Page (size={}):", rrfPage.size());
        log.info("first result: {}", rrfPage.get(0));
        log.info("------------------------------");

            
        }  

        @Test
        @DisplayName("Should test suggestion retrieval logic")
        void testSuggestion() {
            String query = "What is the teperature of boling point of wter in celcius?";
            long start = System.nanoTime();
            String suggestion = esClient.getSuggestion(query);
            long durationMs = (System.nanoTime() - start) / 1_000_000;
            log.info("Suggestion for query '{}': {}", query, suggestion);
            log.info("Suggestion request time: {} ms", durationMs);
            log.info("\n------------------------------");
        }
}
