package com.elasticsearch.search.domain;

import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.elasticsearch.core.search.Highlight;

import java.util.AbstractMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.ArrayList;


import com.fasterxml.jackson.databind.node.ObjectNode;

public class EsClientUtils {

    private static List<Query> buildStructuredClauses(
        EsClient.FilterArgs args,
        boolean ignoreTextChunk
    ){

        List<Query> clauses = new ArrayList<>();

        if (args == null) {
            return clauses;
        }

        String title = args.title();
        String channel = args.channel();
        List<String> matchPhrases = args.matchPhrases();

        // TITLE -> keyword
        if (title != null && !title.isBlank()) {

            clauses.add(Query.of(q -> q.term(t -> t
                    .field("title.keyword")
                    .value(title)
            )));
        }

        // CHANNEL -> keyword
        if (channel != null && !channel.isBlank()) {

            clauses.add(Query.of(q -> q.term(t -> t
                    .field("channel.keyword")
                    .value(channel)
            )));
        }

        // TEXT CHUNK -> match_phrase with slop for every phrase in the array
        if (!ignoreTextChunk && matchPhrases != null) {
            matchPhrases.stream()
                    .filter(phrase -> phrase != null && !phrase.isEmpty())
                    .forEach(phrase -> clauses.add(Query.of(q -> q.matchPhrase(m -> m
                            .field("text_chunk")
                            .query(phrase)
                            .slop(2)
                    ))));
        }

        

        // TIMESTAMP RANGE
        if (args.timestampSecondsGte() != null
                || args.timestampSecondsLte() != null) {

            clauses.add(Query.of(q -> q.range(r -> r.number(n -> {

                n.field("timestamp_seconds");

                if (args.timestampSecondsGte() != null) {
                    n.gte(args.timestampSecondsGte());
                }

                if (args.timestampSecondsLte() != null) {
                    n.lte(args.timestampSecondsLte());
                }

                return n;

            }))));
        }

        // PUBLICATION DATE RANGE
        if (args.publicationDateGte() != null
                || args.publicationDateLte() != null) {

            clauses.add(Query.of(q -> q.range(r -> r.date(d -> {

                d.field("publication_date");

                if (args.publicationDateGte() != null) {
                    d.gte(args.publicationDateGte().toString());
                }

                if (args.publicationDateLte() != null) {
                    d.lte(args.publicationDateLte().toString());
                }

                return d;

            }))));
        }

        return clauses;
    }

    /**
     * Query BM25
     */
    public static Query buildBM25Query(
            String correctedQuery,
            EsClient.FilterArgs args
    ) {

        List<Query> clauses = buildStructuredClauses(args, false);

        return Query.of(q -> q.bool(b -> {

            if (!clauses.isEmpty()) {
                b.must(clauses);
            }

            b.should(sh -> sh.multiMatch(mm -> mm
                    .query(correctedQuery)
                    .fields(
                            "title",
                            "text_chunk"
                    )
            )); 

            return b;

        }));
    }

    public static Query buildKnnQuery(
            List<Float> queryVector,
            Integer k,
            Integer numCandidates,
            EsClient.FilterArgs args
    ) 
    {
        List<Query> clauses = buildStructuredClauses(args, true);

        Query filterQuery = Query.of(q -> q.bool(b -> {
            if (!clauses.isEmpty()) {
                b.filter(clauses);
            }
            return b;
        }));

        return Query.of(q -> q.knn(knn -> knn
                .field("embedding")
                .queryVector(queryVector)
                .k(k != null ? k : 20)
                .numCandidates(numCandidates != null ? numCandidates : 100)
                .filter(filterQuery)
        ));
    }

public static Highlight buildHighlight(List<String> textChunk) {
    if (textChunk == null) {
        return null;
    }

    // 1. Transforms the list of strings into a list of 'match_phrase' queries for the text_chunk field
    List<Query> textChunkQueries = textChunk.stream()
            .filter(frase -> frase != null && !frase.trim().isEmpty())
            .map(frase -> Query.of(q -> q.matchPhrase(m -> m
                    .field("text_chunk")
                    .query(frase)
                    .slop(2)
            )))
            .collect(Collectors.toList());

    // 2. Transforms the list of strings into a list of 'match' queries for the title field
    List<Query> titleQueries = textChunk.stream()
            .filter(frase -> frase != null && !frase.trim().isEmpty())
            .map(frase -> Query.of(q -> q.match(m -> m
                    .field("title")
                    .query(frase)
            )))
            .collect(Collectors.toList());

    // 3. If both lists are empty, return null
    if (textChunkQueries.isEmpty()) {
        return null;
    }

    // 3. Monta o Highlight final agrupando as subqueries em um bloco bool.should
    return Highlight.of(h -> h
            .preTags("<em>")
            .postTags("</em>")
            .fields("text_chunk", hf -> hf
                .fragmentSize(400)
                .numberOfFragments(3)
                .highlightQuery(hq -> hq.bool(b -> b.should(textChunkQueries)))
            )
            .fields("title", hf -> hf
                .fragmentSize(150)
                .numberOfFragments(3)
                .highlightQuery(hq -> hq.bool(b -> b.should(titleQueries)))
            ));
}



    /** Removes <em> and </em> tags from a highlighted suggestion string. */
    public static String cleanHighlights(String text) {
        if (text == null) return null;
        return text.replaceAll("</?em>", "");
    }

    
    // Reranking method using Normalized scores
    public static List<Hit<ObjectNode>> rerankHybridSearch(SearchResponse<ObjectNode> bm25Response,
                                       SearchResponse<ObjectNode> knnResponse,
                                       int sizePage) {


        List<Hit<ObjectNode>> bm25Hits = (bm25Response != null) ? bm25Response.hits().hits() : List.of();
        List<Hit<ObjectNode>> knnHits = (knnResponse != null) ? knnResponse.hits().hits() : List.of();


        if (bm25Hits.isEmpty()){
            return knnHits;
        }
        if (knnHits.isEmpty()){
            return bm25Hits;
        }

        Map<String, Hit<ObjectNode>> bm25ById = bm25Hits.stream()
                .collect(Collectors.toMap(Hit::id, Function.identity(), (a, b) -> a));

        Map<String, Hit<ObjectNode>> knnById = knnHits.stream()
                .collect(Collectors.toMap(Hit::id, Function.identity(), (a, b) -> a));

        Map<String, Double> bm25Scores = EsClientUtils.normalize(bm25ById);
        Map<String, Double> knnScores = EsClientUtils.normalize(knnById);

        List<Hit<ObjectNode>> rerankResults = Stream.concat(bm25ById.keySet().stream(), knnById.keySet().stream())
                .distinct()
                .map(id -> new AbstractMap.SimpleEntry<>(
                        id,
                        bm25Scores.getOrDefault(id, 0.0) + knnScores.getOrDefault(id, 0.0)
                ))
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(sizePage)
                .map(entry -> bm25ById.getOrDefault(entry.getKey(), knnById.get(entry.getKey())))
                .filter(Objects::nonNull)
                .collect(Collectors.toList());

        return rerankResults;
    }

    public static Map<String, Double> normalize(Map<String, Hit<ObjectNode>> hitsById) {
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