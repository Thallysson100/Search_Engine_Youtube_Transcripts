# YouTube Transcripts Search Engine

> Hybrid (lexical + semantic) search engine over YouTube video transcripts, built with Spring Boot, Elasticsearch and a local ONNX embedding model.

The repository ships **everything needed to run the project end to end**: the Elasticsearch infrastructure (Docker), the index mapping, the **ready-to-index dataset with pre-computed embeddings**, the **embedding model**, the REST API and a web front end.

---

## Table of Contents

- [Features](#features)
- [Repository Contents](#repository-contents)
  - [Dataset (`ElasticSearch/data_batches/`)](#dataset-elasticsearchdata_batches)
  - [Embedding model (`models/all-MiniLM-L6-v2/`)](#embedding-model-modelsall-minilm-l6-v2)
- [Tech Stack](#tech-stack)
- [How to Run](#how-to-run)
- [API Reference](#api-reference)
- [Query Syntax](#query-syntax)
- [How the Search Works](#how-the-search-works)
- [Benchmark](#benchmark)
- [Tests](#tests)
- [Credits & Acknowledgements](#credits--acknowledgements)
- [Security Notice](#security-notice)

---

## Features

| Feature | Description |
| --- | --- |
| **Hybrid search** | Runs a BM25 full-text query and a k-NN vector query in parallel, normalizes both score sets (z-score) and reranks the merged results. |
| **Semantic embeddings** | Queries are embedded locally with `all-MiniLM-L6-v2` (384 dims) through DJL + ONNX Runtime — no external API calls. |
| **"Did you mean?" suggestions** | Spelling correction via Elasticsearch `PhraseSuggester` on a shingle-analyzed field. Long queries are processed in overlapping 5-word chunks. Corrected words come wrapped in `<em>`. |
| **Exact phrase matching** | Text inside double quotes becomes a `match_phrase` clause (k-NN is skipped in this case). |
| **Metadata filters** | Filter by channel, video title, publication date range and timestamp range inside the video. |
| **Highlighting** | Matching terms are highlighted in `title` and `text_chunk`. |
| **Pagination** | 10 results per page. |
| **Web front end** | Static page (`static/`) with search box, filter panel, suggestion box ("Showing results for… / Search instead for…") and paginated results linking to the exact moment in the video. |
| **OpenAPI contract** | API interfaces and models are generated from `src/main/resources/api.yml`; Swagger UI is available at runtime. |
| **Local infrastructure** | Docker Compose with a 2-node Elasticsearch 8.17.2 cluster (TLS enabled) + Kibana. |

---

## Repository Contents

```text
.
├── ElasticSearch/
│   ├── data_batches/            # Dataset ready to be injected (NDJSON, with embeddings)
│   ├── docker-compose.yml       # 2-node Elasticsearch cluster + Kibana
│   ├── .env.example             # Environment variables for docker-compose
│   ├── index.txt                # Index settings + mapping (youtube-transcripts)
│   ├── inject_data.sh           # Bulk-loads every file in data_batches/
│   ├── docker-stop.sh           # Stops all running containers
│   ├── docker-commands.txt      # Handy docker commands
│   └── elastic_querys_for_testing.txt  # Sample queries for Kibana Dev Tools
├── models/
│   └── all-MiniLM-L6-v2/
│       ├── model.onnx           # Embedding model (ONNX)
│       └── tokenizer.json       # HuggingFace tokenizer
├── src/main/java/com/
│   ├── elasticsearch/search/
│   │   ├── controller/SearchController.java   # GET /v1/search
│   │   ├── service/SearchService.java         # Query parsing, filters, suggestions
│   │   └── domain/EsClient*.java              # Elasticsearch queries + hybrid rerank
│   └── embedding/EmbeddingEngine.java         # ONNX inference + mean pooling + L2 norm
├── src/main/resources/
│   ├── api.yml                  # OpenAPI spec (code generation source)
│   └── application.yml          # Server port and context path
├── benchmark/                   # Quality / latency / throughput / ingestion benchmark
├── static/                      # Front end (index.html, app.js, style.css)
└── test_query.py                # CLI helper to call the API
```

### Dataset (`ElasticSearch/data_batches/`)

The dataset is versioned in this repository and is ready to be indexed with the Elasticsearch `_bulk` API.

- **36 files**, named by document id range: `(0-499).json`, `(500-999).json`, …, `(17500-17777).json`
- **17,778 documents** (transcript chunks), ~98 MB in total
- Format: **NDJSON** (action line + document line), e.g.:

```json
{"index": {"_id": 0}}
{"url": "https://www.youtube.com/watch?v=...&t=1", "title": "...", "channel": "Khan Academy Organic Chemistry", "text_chunk": "...", "publication_date": "2013-12-31", "chunk_word_count": 43, "timestamp_seconds": 1, "timestamp": "0:01", "embedding": [-0.049, -0.023, ...]}
```

Each document already contains its **384-dimension embedding**, generated with the same `all-MiniLM-L6-v2` model used by the API, so no embedding step is needed before indexing. The fields match the mapping in `ElasticSearch/index.txt`:

| Field | Type | Description |
| --- | --- | --- |
| `title` | text (+ keyword) | Video title |
| `channel` | text (+ keyword) | Channel name |
| `url` | keyword (not indexed) | Video URL pointing to the chunk's start time |
| `text_chunk` | text (+ `suggest` shingle subfield) | Transcript excerpt |
| `timestamp` / `timestamp_seconds` | keyword / integer | Start time of the chunk in the video |
| `publication_date` | date (`yyyy-MM-dd`) | Video publication date |
| `chunk_word_count` | integer | Number of words in the chunk |
| `embedding` | dense_vector (384, cosine) | Semantic vector of `text_chunk` |

### Embedding model (`models/all-MiniLM-L6-v2/`)

The ONNX export ([`onnx-models/all-MiniLM-L6-v2-onnx`](https://huggingface.co/onnx-models/all-MiniLM-L6-v2-onnx)) of [`sentence-transformers/all-MiniLM-L6-v2`](https://huggingface.co/sentence-transformers/all-MiniLM-L6-v2) is versioned in this repository. The model is **not** the work of this project's author — see [Credits](#credits--acknowledgements) for authorship, license and citation.

| File | Size | Purpose |
| --- | --- | --- |
| `model.onnx` | ~86 MB | Transformer weights, run with ONNX Runtime via DJL |
| `tokenizer.json` | ~0.7 MB | HuggingFace tokenizer |

`EmbeddingEngine` loads these files from the relative path `models/all-MiniLM-L6-v2/`, so **the application must be started from the project root**. Only the real tokens of the query are fed to the model (dynamic sequence length, capped at 256), then mean pooling and L2 normalization produce a 384-dimension vector.

---

## Tech Stack

- Java 17, Spring Boot 3.3, Maven (wrapper included)
- Elasticsearch 8.17.2 + Elasticsearch Java Client
- DJL (Deep Java Library) + ONNX Runtime + HuggingFace Tokenizers
- OpenAPI Generator + springdoc (Swagger UI)
- Docker / Docker Compose
- Vanilla HTML/CSS/JS front end

---

## How to Run

### Prerequisites

- **Java 17+**
- **Docker** and **Docker Compose**
- `curl` (to load the data)
- ~2 GB of free RAM for the Elasticsearch nodes (1 GB each, configurable in `.env`)
- *(optional)* Python 3 to use `test_query.py`

### 1. Clone the repository

```bash
git clone https://github.com/Thallysson100/Search_Engine_Youtube_Transcripts.git
cd Search_Engine_Youtube_Transcripts
```

The dataset and the model come with the clone — no extra download is required.

### 2. Start Elasticsearch and Kibana

```bash
cd ElasticSearch
cp .env.example .env
docker compose up -d
```

Wait until the containers are healthy (`docker compose ps`). Default settings from `.env.example`:

| Setting | Value |
| --- | --- |
| Elasticsearch | `https://localhost:9200` |
| Kibana | `http://localhost:5601` |
| User | `elastic` |
| Password | `user123` |

> The API has these credentials hard-coded in `EsClient.java`. If you change the password in `.env`, update `EsClient.java` as well.

### 3. Create the index

Open Kibana → **Dev Tools** (`http://localhost:5601/app/dev_tools#/console`), paste the full content of `ElasticSearch/index.txt` and run it. It creates the `youtube-transcripts` index with the custom analyzers and the `dense_vector` mapping.

Alternatively, with `curl` (skip the first line, `PUT /youtube-transcripts`):

```bash
tail -n +2 index.txt | curl -k -u elastic:user123 -H "Content-Type: application/json" -X PUT "https://localhost:9200/youtube-transcripts" --data-binary @-
```

### 4. Inject the data

Still inside `ElasticSearch/`:

```bash
bash inject_data.sh
```

The script sends each file in `data_batches/` to the `_bulk` endpoint in order. To check the result:

```bash
curl -k -u elastic:user123 "https://localhost:9200/youtube-transcripts/_count"
```

It should report `17778` documents.

### 5. Run the API

Back at the project root:

```bash
cd ..
./mvnw spring-boot:run
```

The first build generates the API interfaces from `api.yml`. The application starts on `http://localhost:8080` with context path `/v1`. On startup it warms up the Elasticsearch connection, so Elasticsearch must already be running.

- Search endpoint: `http://localhost:8080/v1/search`
- Swagger UI: `http://localhost:8080/v1/swagger-ui.html`

### 6. Open the front end

Open `static/index.html` in a browser (double-click or `xdg-open static/index.html`). It calls the API at `http://localhost:8080/v1/search` (CORS is enabled).

### Stopping

```bash
cd ElasticSearch
docker compose down
```

(`docker-stop.sh` stops **all** running containers on the machine.)

---

## API Reference

```http
GET /v1/search
```

| Parameter | Type | Required | Description |
| --- | --- | --- | --- |
| `query` | string | Yes | Search text, optionally with quotes and filters |
| `page` | int | No | Results page (default `1`, 10 results per page) |
| `suggest` | boolean | No | Enables "did you mean" correction (treated as `false` when omitted) |

### Response

```json
{
  "suggestion": "boiling <em>point</em>",
  "total": 10,
  "results": [
    {
      "url": "https://www.youtube.com/watch?v=...&t=125",
      "channel": "Khan Academy",
      "title": "...",
      "publication_date": "2014-03-10",
      "timestamp": "00:02:05",
      "text": "... the <em>boiling</em> <em>point</em> of water ..."
    }
  ]
}
```

When a suggestion is accepted, the search is executed with the corrected query and `suggestion` contains the corrected text with the changed words in `<em>`.

### Examples

cURL:

```bash
curl -G "http://localhost:8080/v1/search" \
  --data-urlencode 'query="boiling point" channel:"Khan Academy" time:>=01:00' \
  --data-urlencode "page=1" \
  --data-urlencode "suggest=true"
```

Python helper (`test_query.py <query> [page] [suggest]`):

```bash
python3 test_query.py 'boiling point "water" channel:"Khan Academy" date:>=2014-01-01 date:<=2014-12-31 time:>=00:02:00 time:<=00:06:00' 1 true
```

---

## Query Syntax

| Syntax | Example | Effect |
| --- | --- | --- |
| Free text | `boiling point of water` | BM25 on `title` + `text_chunk` and k-NN on `embedding` |
| `"..."` | `"boiling point"` | Exact phrase (`match_phrase`); disables k-NN |
| `channel:"..."` | `channel:"Khan Academy"` | Filter by channel |
| `title:"..."` | `title:"Introduction to Thermodynamics"` | Filter by video title |
| `date:>=` / `date:<=` | `date:>=2014-01-01 date:<=2014-12-31` | Publication date range (`yyyy-MM-dd`) |
| `time:>=` / `time:<=` | `time:>=00:02:00 time:<=00:06:00` | Position in the video (`hh:mm:ss` or `mm:ss`) |

Filters can be combined freely with free text and quoted phrases:

```text
boiling point "water" channel:"Khan Academy" date:>=2014-01-01 time:<=00:06:00
```

---

## How the Search Works

1. **Parsing** (`SearchService`): filters are extracted with regex, removed from the text, and the query is normalized.
2. **Suggestion** (optional): the normalized text goes through the `PhraseSuggester` on `text_chunk.suggest`; if a different correction is found, it replaces the query (quotes are preserved).
3. **Embedding**: if there are no quoted phrases, `EmbeddingEngine` generates the query vector.
4. **Retrieval** (`EsClient.hibridSearch`):
   - BM25 `multi_match` over `title` and `text_chunk`, with filters and highlight;
   - k-NN on `embedding` (`k = max(50, from + size)`, `num_candidates = 100`) with the same filters.
5. **Rerank** (`EsClientUtils.rerankHybridSearch`): each result set is z-score normalized, scores of the same document are summed, and the top 10 are returned. If one side is empty, the other is returned as is.

---

## Benchmark

A reproducible benchmark (`benchmark/`) evaluates the engine on 200 known-item queries: 100 hand-written paraphrases plus 100 keyword queries. It compares BM25, k-NN and the hybrid API, and also measures spelling correction, latency, throughput and ingestion. Methodology and limitations are in [`benchmark/README.md`](benchmark/README.md), and the full numbers in [`benchmark/results/REPORT.md`](benchmark/results/REPORT.md).

| Metric (all queries) | BM25 | k-NN | **Hybrid** |
| --- | --- | --- | --- |
| Recall@10 | 86.0% | 77.5% | **90.0%** |
| nDCG@10 | 0.738 | 0.578 | **0.757** |
| MRR@10 | 0.698 | 0.515 | **0.711** |
| Right video in top 10 | 96.5% | 88.5% | **98.0%** |

- **Paraphrased queries:** the hybrid beats BM25 by +8 pp Recall@10 (80% vs. 72%) and +15% MRR@10. On exact-keyword queries BM25 alone stays slightly ahead at the top position.
- **Latency and throughput:** `/v1/search` p50 26 ms, p95 49 ms and ~98 req/s on a laptop CPU (i5-10210U).
- **Optimization:** the benchmark showed the query embedding was the bottleneck, because every query was padded to 256 tokens. Switching to dynamic sequence length made the embedding ~11× faster, cut API p50 latency 3.2× (83 → 26 ms) and raised max throughput 5× (19.7 → 98.3 req/s). The embedding is bit-for-bit identical and search quality is unchanged. See [`benchmark/README.md`](benchmark/README.md#optimization-dynamic-sequence-length-for-the-query-embedding).
- **Ingestion:** 17,778 documents with vectors in 20.5 s (~866 docs/s), with 0 errors.

---

## Tests

```bash
./mvnw test
```

Tests cover the embedding engine, the Elasticsearch client (with mocks), query reconstruction and the Spring context. `EmbeddingEngineTest` requires the model files; `SearchApplicationTests` requires Elasticsearch to be running.

---

## Credits & Acknowledgements

### Embedding model: all-MiniLM-L6-v2

The file `models/all-MiniLM-L6-v2/model.onnx` and its `tokenizer.json` are redistributed here unmodified for convenience. All credit goes to their original authors:

| | |
| --- | --- |
| **Model** | [`sentence-transformers/all-MiniLM-L6-v2`](https://huggingface.co/sentence-transformers/all-MiniLM-L6-v2) |
| **Authors** | The [Sentence Transformers](https://sbert.net/) team (`sentence-transformers` organization on Hugging Face). Developed during the *Community week using JAX/Flax for NLP & CV* organized by Hugging Face, in the project *"Train the Best Sentence Embedding Model Ever with 1B Training Pairs"*, with compute (7 TPU v3-8) and support from Google's Flax, JAX and Cloud teams. |
| **Base model** | [`nreimers/MiniLM-L6-H384-uncased`](https://huggingface.co/nreimers/MiniLM-L6-H384-uncased), a 6-layer version of Microsoft's [MiniLM](https://github.com/microsoft/unilm/tree/master/minilm) |
| **Training** | Contrastive fine-tuning on more than 1 billion sentence pairs (Reddit, S2ORC, WikiAnswers, and ~30 other datasets) |
| **License** | [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| **ONNX export** | [`onnx-models/all-MiniLM-L6-v2-onnx`](https://huggingface.co/onnx-models/all-MiniLM-L6-v2-onnx), by Binh Nguyen / the `onnx-models` organization on Hugging Face |

If you use this model in academic work, please cite the Sentence-BERT paper, as recommended by the Sentence Transformers authors:

```bibtex
@inproceedings{reimers-2019-sentence-bert,
    title = "Sentence-BERT: Sentence Embeddings using Siamese BERT-Networks",
    author = "Reimers, Nils and Gurevych, Iryna",
    booktitle = "Proceedings of the 2019 Conference on Empirical Methods in Natural Language Processing",
    month = "11",
    year = "2019",
    publisher = "Association for Computational Linguistics",
    url = "https://arxiv.org/abs/1908.10084",
}
```

and the MiniLM paper, on which the base model is built:

```bibtex
@article{wang2020minilm,
    title = {MiniLM: Deep Self-Attention Distillation for Task-Agnostic Compression of Pre-Trained Transformers},
    author = {Wang, Wenhui and Wei, Furu and Dong, Li and Bao, Hangbo and Yang, Nan and Zhou, Ming},
    journal = {arXiv preprint arXiv:2002.10957},
    year = {2020},
    url = {https://arxiv.org/abs/2002.10957}
}
```

### Other open-source software

- [Elasticsearch & Kibana](https://www.elastic.co/) (Elastic)
- [Deep Java Library (DJL)](https://djl.ai/) and [ONNX Runtime](https://onnxruntime.ai/)
- [Hugging Face Tokenizers](https://github.com/huggingface/tokenizers)
- [Spring Boot](https://spring.io/projects/spring-boot), [OpenAPI Generator](https://openapi-generator.tech/), [springdoc-openapi](https://springdoc.org/)

---

## Security Notice

> This setup is intended for **local development only**.

- `EsClient.java` trusts any SSL certificate and hostname (`withUnsafeTrustMaterial`) and has hard-coded credentials.
- `inject_data.sh` uses `curl --insecure`.

Do **not** use this configuration in production.

---

## Project Status

Work in progress.
