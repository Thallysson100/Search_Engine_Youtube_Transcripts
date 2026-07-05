package com.elasticsearch.domain;

import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;
import java.util.ArrayList;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.elasticsearch.search.domain.EsClient;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.embedding.EmbeddingEngine;
import com.fasterxml.jackson.databind.node.ObjectNode;

public class EsClientTest {

    private static final Logger log = LoggerFactory.getLogger(EsClientTest.class);
    private static final EsClient esClient = new EsClient();


    @Test
    @DisplayName("Should test hybrid search reranking and pagination logic")
    void testRerankingAndPagination() {
        List<Float> embedding = null;
        String query = "What is the temperature of boiling point of water?";
        try (EmbeddingEngine embeddingEngine = new EmbeddingEngine()) {
            embedding = embeddingEngine.getEmbedding(query);
        
        } catch (Exception e) {
            log.error("Unexpected error during performance test", e);
            fail(e.getMessage());
        }
        log.info("Embedding vector size: {}", embedding != null ? embedding.size() : "null");
        log.info("-------------------------------");

        EsClient.FilterArgs filterArgs = new EsClient.FilterArgs(
            null, 
            null, 
            new ArrayList<>(List.of("temperature", "boiling", "water")),
            null,
            null, 
            null,
            null);

        List<Hit<ObjectNode>> hitsPage1 = esClient.hibridSearch(query, embedding, 1, filterArgs);
        List<Hit<ObjectNode>> hitsPage2 = esClient.hibridSearch(query, embedding, 2, filterArgs);
        log.info("First result page 1: {}", hitsPage1 != null ? (hitsPage1.isEmpty() ? "empty" : hitsPage1.get(0)) : "null");
        log.info("First result page 2: {}", hitsPage2 != null ? (hitsPage2.isEmpty() ? "empty" : hitsPage2.get(0)) : "null");
        log.info("-------------------------------");

        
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
