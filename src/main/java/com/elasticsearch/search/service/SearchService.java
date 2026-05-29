package com.elasticsearch.search.service;

import co.elastic.clients.elasticsearch.core.search.Hit;

import com.embedding.EmbeddingEngine;
import com.elasticsearch.search.api.model.Search200Response;
import com.elasticsearch.search.api.model.Result;
import com.elasticsearch.search.domain.EsClient;
import com.elasticsearch.search.domain.EsClient.FilterArgs;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.Arrays;


@Service
public class SearchService {
    private final EsClient esClient;
    private final EmbeddingEngine embeddingEngine;
    private static final Logger log = LoggerFactory.getLogger(SearchService.class);

    private static final Pattern QUOTED_PATTERN = Pattern.compile("\"([^\"]*)\"");

    private static final Pattern CHANNEL_PATTERN = Pattern.compile("\\bchannel:\"([^\"]*)\"");
    private static final Pattern TITLE_PATTERN = Pattern.compile("\\btitle:\"([^\"]*)\"");

    private static final Pattern TIME_GTE_PATTERN = Pattern.compile("\\btime:>=([^\\s]+)");
    private static final Pattern TIME_LTE_PATTERN = Pattern.compile("\\btime:<=([^\\s]+)");

    private static final Pattern DATE_GTE_PATTERN = Pattern.compile("\\bdate:>=([^\\s]+)");
    private static final Pattern DATE_LTE_PATTERN = Pattern.compile("\\bdate:<=([^\\s]+)");

    SearchService(EsClient esClient, EmbeddingEngine embeddingEngine) {
        this.esClient = esClient;
        this.embeddingEngine = embeddingEngine;
    }

    public Search200Response submitQuery(String query, Integer page, Boolean suggest) {

        if (page == null || page < 1) {
            page = 1;
        }

        if (suggest == null) {
            suggest = false;
        }

        Search200Response response = new Search200Response();

        if (query == null || query.isBlank()) {
            response.setResults(List.of());
            return response;
        }

        String originalQuery = query;
        log.info("Received search query: '{}'", originalQuery);

        // gets only the first match
        String channel = firstMatch(originalQuery, CHANNEL_PATTERN);
        String title = firstMatch(originalQuery, TITLE_PATTERN);

        Double timeGte = parseDouble(firstMatch(originalQuery, TIME_GTE_PATTERN));
        Double timeLte = parseDouble(firstMatch(originalQuery, TIME_LTE_PATTERN));

        LocalDate dateGte = parseDate(firstMatch(originalQuery, DATE_GTE_PATTERN));
        LocalDate dateLte = parseDate(firstMatch(originalQuery, DATE_LTE_PATTERN));
        
        // remove filters and special characters, but keep quoted text and normalize whitespace
        String queryWithoutFilters = originalQuery
                .replaceAll(CHANNEL_PATTERN.pattern(), " ")
                .replaceAll(TITLE_PATTERN.pattern(), " ")
                .replaceAll(TIME_GTE_PATTERN.pattern(), " ")
                .replaceAll(TIME_LTE_PATTERN.pattern(), " ")
                .replaceAll(DATE_GTE_PATTERN.pattern(), " ")
                .replaceAll(DATE_LTE_PATTERN.pattern(), " ")
                .replaceAll("</?(som|math|em)\\d*>", "")
                .replaceAll("[^\\p{L}\\p{N}\\s\"]+", " ")
                .replaceAll("\\s+", " ");

        log.info("Query without filters: '{}'", queryWithoutFilters);

        String normalizedQuery = queryWithoutFilters.replaceAll("\"", " ").replaceAll("\\s+", " ").trim();
            
        if (suggest) {
            // get suggestion from elasticsearch
            String suggestion = esClient.getSuggestion(normalizedQuery);
            String cleanSuggestion = removeHighlightTags(suggestion);

            if (isValidSuggestion(normalizedQuery, cleanSuggestion)) {
                response.setSuggestion(reconstructQuery(queryWithoutFilters, suggestion));
                normalizedQuery = cleanSuggestion;

                queryWithoutFilters = reconstructQuery(queryWithoutFilters, cleanSuggestion);
                log.info("Reconstructed query with suggestion: '{}'", queryWithoutFilters);
            }
        }
        
        // extract quoted text chunks
        List<String> quoted = new ArrayList<>();
        Matcher quotedMatcher = QUOTED_PATTERN.matcher(queryWithoutFilters);

        while (quotedMatcher.find()) {
            quoted.add(quotedMatcher.group(1).trim());
        }
        
        FilterArgs filterArgs = new FilterArgs(
                emptyToNull(channel),
                emptyToNull(title),
                emptyToNull(String.join(" ", quoted).trim()),
                timeGte,
                timeLte,
                dateGte,
                dateLte
        );
        log.info("Extracted filter args: {}", filterArgs);
        log.info("Final normalized query for search: '{}'", normalizedQuery);

        List<Float> embedding = null;
        if (filterArgs.matchPhrase() == null || filterArgs.matchPhrase().isBlank()) {
            embedding = embeddingEngine.getEmbedding(normalizedQuery);
        }

        if (normalizedQuery.isBlank()) {
            response.setResults(List.of());
            return response;
        }

        List<Hit<ObjectNode>> hits =
                esClient.hibridSearch(normalizedQuery, embedding, page, filterArgs);

        if (hits == null || hits.isEmpty()) {
            response.setResults(List.of());
            return response;
        }

        response.setTotal(hits.size());
        response.setResults(mapHits(hits));

        return response;
    }


    /* 
    Example:
    Original query: word1 word2 "exact phrase" "word3"
    Clean suggestion: word4 word5 exact phrase2 word3
    Resulting query: word4 word5 "exact phrase2" "word3"
    */
    private String reconstructQuery(String queryWithQuotes, String cleanSuggestion) {
        String[] originalQueryArray = queryWithQuotes.replaceAll("\"", " \" ").split("\\s+");
        originalQueryArray = Arrays.stream(originalQueryArray).filter(s -> !s.isBlank()).toArray(String[]::new);
        String[] cleanSggestionArray = cleanSuggestion.split("\\s+");
        
        StringBuilder resultBuilder = new StringBuilder();
        boolean inQuotes = false;
        int i = 0, j = 0;
        try {
            while (i < originalQueryArray.length) {
                if (originalQueryArray[i].equals("\"")) {
                    if (inQuotes) {
                        resultBuilder.append("\" ");
                    } else {
                        resultBuilder.append(" \"");
                    }
                    inQuotes = !inQuotes;
                    i++;
                } else {
                    resultBuilder.append(cleanSggestionArray[j]);
                    if (i < originalQueryArray.length - 1 && !originalQueryArray[i + 1].equals("\"")) {
                        resultBuilder.append(" ");
                    }
                    i++;
                    j++;          
                }
            }
        } catch (Exception e) {
            log.warn("Error reconstructing query suggestion. Using original query instead: ", e);
            return queryWithQuotes;
        }
        return resultBuilder.toString().trim();
    }

    private static String firstMatch(String input, Pattern pattern) {
        Matcher matcher = pattern.matcher(input);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static Double parseDouble(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            String[] parseValue  = value.split(":");
            //hh:mm:ss or mm:ss to seconds
            int seconds = 0;
            for (String part : parseValue) {
                seconds = seconds * 60 + Integer.parseInt(part.trim());
            }
            return (double) seconds;
        } catch (NumberFormatException e) {
            log.warn("Invalid number format for value '{}': {}", value, e.getMessage());
            return null;
        }
    }

    private static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        try {
            return LocalDate.parse(value);
        } catch (Exception e) { 
            log.warn("Invalid date format for value '{}': {}", value, e.getMessage());
            return null;
        }
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank()
                ? null
                : value.trim();
    }

    private static String normalizeQuery(String content) {
        if (content == null) { return ""; }

        content = content
            .replaceAll("</?(som|math|em)\\d*>", "")
            .replaceAll("[^\\p{L}\\p{N}\\s\"]+", " ")
            .replaceAll("\\s+", " ")
            .trim();
        return content;
    }

    private static String removeHighlightTags(String suggestion) {
        if (suggestion == null) { return null; }
        return suggestion.replaceAll("</?em>", "").trim();
    }

    private static boolean isValidSuggestion(String original, String cleanSuggestion) {
        if (cleanSuggestion == null || cleanSuggestion.isBlank()) { return false; }
        return !cleanSuggestion.equalsIgnoreCase(original);
    }
      
    private static List<Result> mapHits(List<Hit<ObjectNode>> hits) {
        try {
            return hits.stream().map(h -> {

                ObjectNode source = h.source();

                Map<String, List<String>> highlight = h.highlight();

                String channel = getHighlightValue(highlight, "channel",
                source.get("channel").asText());

                String title = getHighlightValue(highlight, "title",
                source.get("title").asText());

                String textChunk = getHighlightValue(highlight, "text_chunk",
                source.get("text_chunk").asText());

                return new Result()
                        .url(source.get("url").asText())
                        .channel(channel)
                        .title(title)
                        .publicationDate(source.get("publication_date").asText())
                        .timestamp(source.get("timestamp").asText())
                        .text(textChunk);

            }).collect(Collectors.toList());
        } catch (Exception e) {
            log.error("Error mapping search hits to results: ", e);
            return List.of();
        }
    }

    private static String getHighlightValue(
            Map<String, List<String>> highlight,
            String field,
            String fallback
    ) {

        if (highlight == null) {
            return fallback;
        }
        List<String> values = highlight.get(field);

        if (values == null || values.isEmpty()) {
            return fallback;
        }

        return values.get(0);
    }
}
