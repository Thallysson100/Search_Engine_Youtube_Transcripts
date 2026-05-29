package com.elasticsearch.search.domain;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.SuggestMode;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.PhraseSuggestOption;
import co.elastic.clients.elasticsearch.core.search.Suggestion;
import co.elastic.clients.elasticsearch.core.search.Suggester;
import co.elastic.clients.elasticsearch.core.search.FieldSuggester;
import co.elastic.clients.elasticsearch.core.search.Highlight;
import co.elastic.clients.elasticsearch.core.search.PhraseSuggester;
import co.elastic.clients.elasticsearch.core.search.DirectGenerator;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.ElasticsearchTransport;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import com.fasterxml.jackson.databind.node.ObjectNode;
import nl.altindag.ssl.SSLFactory;
import org.apache.http.HttpHost;
import org.apache.http.auth.AuthScope;
import org.apache.http.auth.UsernamePasswordCredentials;
import org.apache.http.client.CredentialsProvider;
import org.apache.http.impl.client.BasicCredentialsProvider;
import org.apache.http.impl.nio.client.HttpAsyncClientBuilder;
import org.elasticsearch.client.RestClient;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.time.LocalDate;


@Component
public class EsClient {
    private ElasticsearchClient elasticsearchClient;
    private static final Logger log = LoggerFactory.getLogger(EsClient.class);
    
    public record FilterArgs(
        String channel,
        String title,
        String matchPhrase,
        Double timestampSecondsGte,
        Double timestampSecondsLte,
        LocalDate publicationDateGte,
        LocalDate publicationDateLte
     ) {};


    public EsClient() {
        createConnection();
        warmup();
    }

    // Package-private constructor for tests to inject a mock ElasticsearchClient
    EsClient(ElasticsearchClient client) {
        this.elasticsearchClient = client;
    }

    private void createConnection() {
        CredentialsProvider credentialsProvider = new BasicCredentialsProvider();

        String USER = "elastic";
        String PWD = "user123";
        credentialsProvider.setCredentials(AuthScope.ANY,
            new UsernamePasswordCredentials(USER, PWD));

        SSLFactory sslFactory = SSLFactory.builder()
            .withUnsafeTrustMaterial()
            .withUnsafeHostnameVerifier()
            .build();

        RestClient restClient = RestClient.builder(
                new HttpHost("localhost", 9200, "https"))
            .setHttpClientConfigCallback((HttpAsyncClientBuilder httpClientBuilder) -> httpClientBuilder
                .setDefaultCredentialsProvider(credentialsProvider)
                .setSSLContext(sslFactory.getSslContext())
                .setSSLHostnameVerifier(sslFactory.getHostnameVerifier())
            ).build();

        ElasticsearchTransport transport = new RestClientTransport(
            restClient,
            new JacksonJsonpMapper()
        );

        elasticsearchClient = new co.elastic.clients.elasticsearch.ElasticsearchClient(transport);
    }

    private void warmup() {
        try{
            //source false to avoid fetching actual data, just to warm up the connection and client
            elasticsearchClient.search(s -> s
                .index("youtube-transcripts")
                .size(0)
                .source(src -> src.fetch(false)),
                ObjectNode.class);
        } catch (IOException e) {
            throw new RuntimeException("Failed to warm up Elasticsearch", e);
        }
    }

    public List<Hit<ObjectNode>> hibridSearch(String query, List<Float> embedding,  Integer page, FilterArgs filterArgs) {
        Integer from = (page != null && page > 0) ? (page - 1) * 10 : 0;
        Integer size = 10;

        Query bm25Query = EsClientUtils.buildBM25Query(query, filterArgs);
        
        SearchResponse<ObjectNode> bm25Response = null;
        SearchResponse<ObjectNode> knnResponse = null;
        Highlight h = EsClientUtils.buildHighlight(filterArgs != null ? filterArgs.matchPhrase() : null);

        //No filter in text_chunk -> no highlights -> can peform knn search
        if (embedding != null) {
            Query knnQuery = EsClientUtils.buildKnnQuery(embedding, Math.max(50, from + size), 100, filterArgs);
            knnResponse = searchQuery(knnQuery, null, from, size);
        } else {
             log.info("MatchPhrase not null. Skipping KNN search.", query);
        }
        
        bm25Response = searchQuery(bm25Query, h, from, size);

        
        
        List<Hit<ObjectNode>> hybridHits = EsClientUtils.rerankHybridSearch(bm25Response, knnResponse, page != null ? page : 1, 10);
        if (hybridHits != null && !hybridHits.isEmpty()) {
             return hybridHits;
         }
        return bm25Response.hits().hits();
        
    }

    public SearchResponse<ObjectNode> searchQuery(Query query, Highlight highlight, Integer from, Integer size) {
        SearchResponse<ObjectNode> response;
        try {
            response = elasticsearchClient.search(s -> {
                s.index("youtube-transcripts").from(from).size(size);    
                s.query(query);

                if (highlight != null) {
                    s.highlight(highlight);
                }

                s.source(src -> src.filter(f -> f.includes(
                    "url","channel", "title", "publication_date", "timestamp", "text_chunk"
                )));

                return s;
            }, ObjectNode.class);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        return response;
    }


    /**
    @param text The input query text for which to get a suggestion.
    @return A highlighted suggested correction for the input text, the original text if no suggestion is found.
    */
    public String getSuggestion(String text) {
        if (text == null || text.isBlank()) return null;

        final int CHUNK_SIZE = 5;

        String[] words = text.trim().split("\\s+");
        int totalWords = words.length;

        if (totalWords <= CHUNK_SIZE) {
            String suggested = getSuggestionChunk(text);
            return suggested != null ? suggested : text;
        }

        StringBuilder result = new StringBuilder();
        // Tracks the (clean) last word to use as first word of next chunk
        String overlapWord = null;

        int i = 0;
        while (i < totalWords) {
            int end = Math.min(i + CHUNK_SIZE, totalWords);

            // Build chunk: if we have an overlap word from previous suggestion, replace words[i]
            String[] chunkWords = Arrays.copyOfRange(words, i, end);
            if (overlapWord != null) {
                chunkWords[0] = overlapWord;
            }
            String chunk = String.join(" ", chunkWords);

            String suggested = getSuggestionChunk(chunk);

            // Determine the clean version for overlap extraction
            String cleanSuggested = suggested != null ? EsClientUtils.cleanHighlights(suggested) : chunk;
            String[] cleanSuggestedWords = cleanSuggested.trim().split("\\s+");

            // The overlap word for the next chunk = last clean word of this suggestion
            overlapWord = cleanSuggestedWords[cleanSuggestedWords.length - 1];

            // Highlighted version for output (fallback to plain chunk if no suggestion)
            String outputChunk = suggested != null ? suggested : chunk;
            String[] outputWords = outputChunk.trim().split("\\s+");

            if (i == 0) {
                // First chunk: append all words
                result.append(outputChunk);
            } else {
                // Skip first word (overlap) from output — already appended by previous chunk
                if (outputWords.length > 1) {
                    result.append(" ");
                    result.append(String.join(" ", Arrays.copyOfRange(outputWords, 1, outputWords.length)));
                }
            }

            // Advance by CHUNK_SIZE - 1 (1-word overlap)
            i = end - 1;
            if (end == totalWords) break;
        }

        return result.toString().trim();
    }

    private String getSuggestionChunk(String text) {
        try {
            Map<String, FieldSuggester> suggesters = Map.of(
                "did-you-mean", FieldSuggester.of(fs -> fs
                    .phrase(PhraseSuggester.of(ps -> ps
                        .field("text_chunk.suggest")
                        .maxErrors(0.99)
                        .confidence(1.0)
                        .size(1)
                        .highlight(h -> h.preTag("<em>").postTag("</em>"))
                        .directGenerator(DirectGenerator.of(dg -> dg
                            .field("text_chunk.suggest")
                            .suggestMode(SuggestMode.Always)
                            .maxEdits(2)
                            .prefixLength(0)
                            .minWordLength(3) 
                        ))
                    ))
                )
            );

            Suggester suggester = Suggester.of(s -> s
                .suggesters(suggesters)
                .text(text)
            );

            SearchResponse<ObjectNode> response = elasticsearchClient.search(s -> s
                    .index("youtube-transcripts")
                    .suggest(suggester),
                ObjectNode.class
            );

            Map<String, List<Suggestion<ObjectNode>>> suggest = response.suggest();
            if (suggest == null) {
                return null;
            }

            List<Suggestion<ObjectNode>> entries = suggest.get("did-you-mean");
            if (entries == null || entries.isEmpty()) {
                return null;
            }

            String sugestion = entries.stream()
                .flatMap(s -> s.phrase().options().stream())
                .map(PhraseSuggestOption::highlighted)
                .findFirst()
                .orElse(null);

            return sugestion;
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}