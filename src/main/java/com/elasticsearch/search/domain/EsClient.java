package com.elasticsearch.search.domain;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.SuggestMode;
import co.elastic.clients.elasticsearch._types.query_dsl.MatchQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.PhraseSuggestOption;
import co.elastic.clients.elasticsearch.core.search.Suggestion;
import co.elastic.clients.elasticsearch.core.search.Suggester;
import co.elastic.clients.elasticsearch.core.search.FieldSuggester;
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

import java.io.IOException;
import java.util.AbstractMap;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.function.Function;
import java.util.stream.Stream;

@Component
public class EsClient {
    private ElasticsearchClient elasticsearchClient;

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
            String cleanSuggested = suggested != null ? cleanHighlights(suggested) : chunk;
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


    /** Removes <em> and </em> tags from a highlighted suggestion string. */
    private String cleanHighlights(String text) {
        if (text == null) return null;
        return text.replaceAll("</?em>", "");
    }

    private String getSuggestionChunk(String text) {
        try {
            Map<String, FieldSuggester> suggesters = Map.of(
                "did-you-mean", FieldSuggester.of(fs -> fs
                    .phrase(PhraseSuggester.of(ps -> ps
                        .field("text_chunk.suggest")
                        .maxErrors(0.5)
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

    public List<Hit<ObjectNode>> hibridSearch(String query, float[] embedding,  Integer page) {
        SearchResponse<ObjectNode> knnResponse = simpleKnnSearch(embedding, ((page != null ? page : 1) - 1) * 10, 10);
        SearchResponse<ObjectNode> bm25Response = simpleBM25Search(query, ((page != null ? page : 1) - 1) * 10, 10);
        List<Hit<ObjectNode>> hybridHits = rerankHybridSearch(bm25Response, knnResponse, page != null ? page : 1, 10);
        if (hybridHits != null && !hybridHits.isEmpty()) {
            return hybridHits;
        }
        return List.of();
        
    }


    public SearchResponse<ObjectNode> searchQuery(Query query, Integer from, Integer size) {
        int pageSize = size != null ? size : 10;
        int fromValue = from != null ? from : 0;

        SearchResponse<ObjectNode> response;
        try {
            response = elasticsearchClient.search(s -> s
                .index("youtube-transcripts").from(fromValue).size(pageSize)    
                .query(query)
                .source(src -> src.filter(f -> f.includes("url", "title", "timestamp_start", "text_chunk"))),
                ObjectNode.class);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }

        return response;
    }


    public List<Hit<ObjectNode>> search(String query, Integer page) {
        int pageSize = 10;
        int from = ((page != null ? page : 1) - 1) * pageSize;
        Query matchQuery = MatchQuery.of(q -> q.field("text_chunk").query(query))._toQuery();

        SearchResponse<ObjectNode> response = searchQuery(matchQuery, from, pageSize);
        return response.hits().hits();
    }

    

            


    
    // Simple bm25 search method for testing purposes
    public SearchResponse<ObjectNode> simpleBM25Search(String query, Integer from, Integer size) {
        Query matchQuery = MatchQuery.of(q -> q.field("text_chunk").query(query))._toQuery();

        return searchQuery(matchQuery, from, size);
    }

    // Simple knn search method for testing purposes
    public SearchResponse<ObjectNode> simpleKnnSearch(float[] embedding, Integer from, Integer size) {
        

        List<Float> embeddingList = new java.util.ArrayList<>(embedding.length);
        for (float f : embedding) {embeddingList.add(f);}

        Query knnQuery = Query.of(q -> q
            .knn(k -> k
                .field("embedding")
                .queryVector(embeddingList)
                .k(size+from)
            )
        );

        return searchQuery(knnQuery, from, size);
    }

    // Reranking method using Normalized scores
    public List<Hit<ObjectNode>> rerankHybridSearch(SearchResponse<ObjectNode> bm25Response,
                                       SearchResponse<ObjectNode> knnResponse,
                                      int page,
                                      int sizePage) {
        if (bm25Response == null || knnResponse == null) {
            throw new IllegalArgumentException("Both BM25 and KNN responses must be provided for reranking.");
        }
        if (page < 1 || sizePage < 1) {
            throw new IllegalArgumentException("Page and sizePage must be greater than 0.");
        }


        List<Hit<ObjectNode>> bm25Hits = bm25Response.hits().hits();
        List<Hit<ObjectNode>> knnHits = knnResponse.hits().hits();
        
        if (bm25Hits.isEmpty()){
            return knnHits.stream()
                    .skip((long) (page - 1) * sizePage)
                    .limit(sizePage)
                    .collect(Collectors.toList());
        }
        if (knnHits.isEmpty()){
            return bm25Hits.stream()
                    .skip((long) (page - 1) * sizePage)
                    .limit(sizePage)
                    .collect(Collectors.toList());
        }

        Map<String, Hit<ObjectNode>> bm25ById = bm25Hits.stream()
                .collect(Collectors.toMap(Hit::id, Function.identity(), (a, b) -> a));

        Map<String, Hit<ObjectNode>> knnById = knnHits.stream()
                .collect(Collectors.toMap(Hit::id, Function.identity(), (a, b) -> a));

        Map<String, Double> bm25Scores = normalize(bm25ById);
        Map<String, Double> knnScores = normalize(knnById);

        List<Hit<ObjectNode>> rerankResults = Stream.concat(bm25ById.keySet().stream(), knnById.keySet().stream())
                .distinct()
                .map(id -> new AbstractMap.SimpleEntry<>(
                        id,
                        bm25Scores.getOrDefault(id, 0.0) + knnScores.getOrDefault(id, 0.0)
                ))
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .skip((long) (page - 1) * sizePage)
                .limit(sizePage)
                .map(entry -> bm25ById.getOrDefault(entry.getKey(), knnById.get(entry.getKey())))
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

        return rerankResults;
    }

    private Map<String, Double> normalize(Map<String, Hit<ObjectNode>> hitsById) {
        Map<String, Double> scores = hitsById.entrySet().stream()
                .collect(Collectors.toMap(
                        Map.Entry::getKey,
                        e -> e.getValue().score(),
                        (a, b) -> a
                ));

        double mean = scores.values().stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double std = Math.sqrt(scores.values().stream()
                .mapToDouble(s -> {
                    double d = s - mean;
                    return d * d;
                })
                .average()
                .orElse(0.0));

        if (std == 0.0) {
            scores.replaceAll((k, v) -> 0.0);
            return scores;
        }

        scores.replaceAll((k, v) -> (v - mean) / std);
        return scores;
    }
}