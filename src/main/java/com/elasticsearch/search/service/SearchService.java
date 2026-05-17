package com.elasticsearch.search.service;

import co.elastic.clients.elasticsearch.core.search.Hit;
import com.embedding.EmbeddingEngine;
import com.elasticsearch.search.api.model.Search200Response;
import com.elasticsearch.search.api.model.Result;
import com.elasticsearch.search.domain.EsClient;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;
import java.util.List;
import java.util.stream.Collectors;


@Service
public class SearchService {
    private final EsClient esClient;
    private final EmbeddingEngine embeddingEngine;

    public SearchService(EsClient esClient, EmbeddingEngine embeddingEngine) { 
        this.esClient = esClient; 
        this.embeddingEngine = embeddingEngine;
    }

    public Search200Response submitQuery(String query, Integer page) {
        if (page == null || page < 1) { page = 1; }

        Search200Response response = new Search200Response();
        
        if (query == null || query.isBlank()) { 
            response.setResults(List.of()); return response; 
        }

        String normalizedQuery = normalizeQuery(query);
        String suggest = esClient.getSuggestion(normalizedQuery);
        String cleanSuggestion = removeHighlightTags(suggest);
        if (isValidSuggestion(normalizedQuery, cleanSuggestion)) {
            response.setSuggestion(suggest);
        }
        
        
        float[] embedding = embeddingEngine.getEmbedding(cleanSuggestion);
        List<Hit<ObjectNode>> hits = esClient.hibridSearch(cleanSuggestion, embedding, page);
        if (hits == null || hits.isEmpty()) {
            response.setResults(List.of());
            return response;
        }
        response.setResults(mapHits(hits));

        return response;  
    }
        
    private List<Result> mapHits(List<Hit<ObjectNode>> hits) {
        return hits.stream().map(h -> {
            ObjectNode source = h.source();
            return new Result()
                .text(cleanText(source.get("text_chunk").asText()))
                .title(source.get("title").asText())
                .url(source.get("url").asText())
                .timestamp(source.get("timestamp_start").asText());
        }).collect(Collectors.toList());
    }
    private String normalizeQuery(String content) {
        if (content == null) { return ""; }
        content = content.replaceAll("</?(som|math)\\d*>", "");
        content = content.replaceAll("</?em>", " ");
        content = content.replaceAll("[^\\p{L}\\p{N}\\s]+", " ");
        content = content.replaceAll("\\s+", " ").trim();
        return content;
    }
    private String cleanText(String content) {
        if (content == null) { return ""; }
        content = content.replaceAll("</?(som|math)\\d*>", "");
        content = content.replaceAll("</?em>", "");
        content = content.replaceAll("\\s+", " ").trim();
        return content;
    }
    private String removeHighlightTags(String suggestion) {
        if (suggestion == null) { return null; }
        return suggestion.replaceAll("</?em>", "").trim();
    }
    private boolean isValidSuggestion(String original, String cleanSuggestion) {
        if (cleanSuggestion == null || cleanSuggestion.isBlank()) { return false; }
        return !cleanSuggestion.equalsIgnoreCase(original);
    }
}
