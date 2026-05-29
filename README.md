# Elasticsearch Search API

> Spring Boot API for searching and analyzing transcript data indexed in Elasticsearch.

## Features

### Hybrid Search

Combines:

* **BM25** full-text search
* **k-NN vector search** using embeddings
* **Score normalization + reranking**

This enables both keyword relevance and semantic similarity.

### Semantic Embeddings

Local embedding generation using:

* `all-MiniLM-L6-v2`
* DJL + ONNX Runtime
* Local ONNX model execution

Model files are stored in:

```text
models/all-MiniLM-L6-v2/
```

### Additional Features

* Phrase suggestions ("Did you mean?")
* Result highlighting
* Metadata filters
* Exact phrase matching
* Pagination support
* Local Elasticsearch infrastructure via Docker

---

# Tech Stack

* Java 17
* Spring Boot 3.x
* Elasticsearch Java Client 8.x
* DJL (Deep Java Library)
* ONNX Runtime
* Maven

---

# API Overview

## Endpoint

```http
GET /v1/search
```

### Query Parameters

| Parameter | Type    | Required | Description                        |
| --------- | ------- | -------- | ---------------------------------- |
| `query`   | string  | Yes      | Search query with optional filters |
| `page`    | int     | No       | Results page (default: `1`)        |
| `suggest` | boolean | No       | Enables "did-you-mean" suggestions |

### Pagination

* 10 results per page
* Elasticsearch offset is calculated as:

```java
from = (page - 1) * 10
```

---

# Search Capabilities

## 1. Full Text Search

Searches transcript content using BM25 ranking.

---

## 2. Semantic Search (k-NN)

Vector similarity search using cosine similarity on the `embedding` field.

---

## 3. Exact Phrase Matching

Use quotes to enforce exact phrase matches:

```text
"boiling point"
```

---

## 4. Metadata Filters

Supported filters inside the `query` parameter:

| Filter     | Example                                  |
| ---------- | ---------------------------------------- |
| Channel    | `channel:"Khan Academy"`                 |
| Title      | `title:"Introduction to Thermodynamics"` |
| Time Range | `time:>=00:02:00`                        |
| Date Range | `date:>=2014-01-01`                      |

### Combined Example

```text
boiling point "water" channel:"Khan Academy" \
date:>=2014-01-01 date:<=2014-12-31 \
time:>=00:02:00 time:<=00:06:00
```

---

# Suggestions ("Did You Mean")

The API includes phrase suggestions using Elasticsearch `PhraseSuggester`.

Suggestions:

* detect misspellings
* return corrected phrases
* highlight corrections using `<em>`

Example:

```json
{
  "suggestion": "boiling <em>point</em>"
}
```

---

# Highlighting

Matching terms are automatically highlighted in:

* `title`
* `text_chunk`

---

# Prerequisites

## Java

Install:

* Java 17+

---

## Elasticsearch

Expected configuration:

| Setting  | Value                    |
| -------- | ------------------------ |
| Host     | `https://localhost:9200` |
| User     | `elastic`                |
| Password | `user123`                |
| Index    | `youtube_transcripts`    |

The index mapping must match:

```text
ElasticSearch/index.txt
```

---

## Embedding Model

Download the ONNX model:

* `all-MiniLM-L6-v2`

From:

```text
https://huggingface.co/onnx-models/all-MiniLM-L6-v2-onnx
```

Place the files inside:

```text
models/all-MiniLM-L6-v2/
```

---

# Local Development

## 1. Start Elasticsearch (Optional)

A Docker setup is included:

```bash
cd ElasticSearch
docker-compose up -d
```

### Notes

* The dataset is not currently bundled with the Docker setup.
* You can:

  * index your own data
  * adapt the project to another dataset

Dataset support will be added in future versions.

---

## 2. Run the Application

Compile and start the project:

```bash
./mvnw compile
./mvnw spring-boot:run
```

Application URL:

```text
http://localhost:8080
```

---

# Example Requests

## Using Python Script

```bash
python3 test_query.py \
'boiling point \"water\" channel:\"Khan Academy\" \
date:>=2014-01-01 date:<=2014-12-31 \
time:>=00:02:00 time:<=00:06:00' \
1 true
```

---

## Using cURL

```bash
curl -G "http://localhost:8080/v1/search" \
  --data-urlencode 'query="boiling point" channel:"Khan Academy" time:>=01:00' \
  --data-urlencode "page=1" \
  --data-urlencode "suggest=true"
```

---

# Security Notice

> `EsClient.java` currently ignores SSL certificates to simplify local development.

Do **not** use this configuration in production environments.

Location:

```text
src/main/java/com/elasticsearch/search/domain/EsClient.java
```

---

# Project Status

> This project is currently in progress.
