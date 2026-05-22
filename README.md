# Elasticsearch Search API (in progress)

Spring Boot project that exposes an API to search and work with transcripts indexed in Elasticsearch.

**Summary:**
- `GET /search` — REST API to search passages (field `text_chunk`).
- **Current features**:
    - **Hybrid search:** combination of BM25 (text) + KNN (embedding) with reranking (score normalization).
    - **Suggestions (did-you-mean):** phrase suggestion mechanism using `PhraseSuggester` (highlighted with `<em>`).
    - **Local embeddings:** generation of embeddings with the `all-MiniLM-L6-v2` model (ONNX/tokenizer files in `models/all-MiniLM-L6-v2/`) via `EmbeddingEngine` (DJL + OnnxRuntime).
    - **Pagination:** 10 results per page.
    - **KNN search:** vector search on the `embedding` field (k-NN) using cosine similarity for semantic similarity.
    - **Local infra via Docker:** `ElasticSearch/docker-compose.yml` to bring up a development ES cluster (with self-signed certificates).
    

**Technologies:** Java 17, Spring Boot 3.x, Elasticsearch Java Client (8.x), DJL (OnnxRuntime) for embeddings, Maven.

**Prerequisites**
- Java 17 installed
- The onnx model for `all-MiniLM-L6-v2`  (download [here](https://huggingface.co/onnx-models/all-MiniLM-L6-v2-onnx)) in `models/all-MiniLM-L6-v2/`.
- Elastic Search cluster with configuration:
    - Host: `https://localhost:9200`
    - User: `elastic`
    - Password: `user123`
    - Index: `youtube_transcripts` with identical mapping to [index.txt](ElasticSearch/index.txt).

 Note: the client configuration in [EsClient.java](src/main/java/com/elasticsearch/search/domain/EsClient.java) ignores certificates to ease local development. Do not use in production.

**Running locally**

* 1. (Optional) Start Elasticsearch via Docker (there is a `docker-compose.yml` inside the `ElasticSearch/` folder):

```bash
cd ElasticSearch
docker-compose up -d
```

**Note**: the data used in this project is not current included in the Docker setup. You can either index your own data or modify the code to work with a different dataset.
The data will be available in the final version of the project.



2. Build and run the Spring Boot application:

```bash
./mvnw compile
./mvnw spring-boot:run
```

The application responds at `http://localhost:8080` by default.

**Main endpoint**
- `GET /search` — parameters:
    - `query` (string, required): term to search in the `content` field.
    - `page` (int, optional): results page (default 1). `EsClient` calculates `from = (page - 1) * 10`.

Example:

```bash
curl "http://localhost:8080/search?query=boiling+point+of+water&page=1"
```
