# Benchmark

Reproducible evaluation of the search engine: retrieval quality (BM25 vs. k-NN vs. hybrid), spelling correction, latency, throughput and bulk ingestion.

Full numbers: [`results/REPORT.md`](results/REPORT.md) (raw data in [`results/results.json`](results/results.json) and [`results/ingestion.json`](results/ingestion.json)).

## Headline results

Measured on 2026-12-26, laptop with an Intel Core i5-10210U (4 cores / 8 threads), 7.6 GB RAM, Elasticsearch 8.17.2 (2 Docker nodes, 1 GB each) and API on the same machine. These numbers include the dynamic sequence length optimization described below.

| Area | Result |
| --- | --- |
| Corpus | 17,778 transcript chunks · 427 videos · 6 channels · ~68 h of transcripts · 1.03 M words |
| Quality, all 200 queries | Hybrid **Recall@10 90.0%** vs. BM25 86.0% vs. k-NN 77.5%; **nDCG@10 0.757** vs. 0.738 vs. 0.578 |
| Quality, paraphrased queries | Hybrid vs. BM25: Recall@10 **80% vs. 72%** (+8 pp), MRR@10 **0.516 vs. 0.447** (+15%), nDCG@10 0.585 vs. 0.513 (+14%) |
| Quality, keyword queries | BM25 Recall@10 100%, Recall@1 90%; hybrid 100% / 82%; k-NN 75% / 44% |
| Right video in top 10 | Hybrid 98% of queries (BM25 96.5%, k-NN 88.5%) |
| Spelling correction | ~65–70% of misspelled words fixed, 7–8% of correct words wrongly changed; on paraphrases, Recall@10 under typos goes from 70% back to 77% (clean: 80%) |
| Latency, single client | `/v1/search` **p50 26 ms, p95 49 ms** (suggest off); Elasticsearch time: BM25 p50 6 ms, k-NN p50 4 ms |
| Throughput | **~98 req/s** at saturation (16+ concurrent clients), 0 errors up to 32 clients |
| Ingestion | 17,778 docs (97 MB with vectors) in 20.5 s: **~866 docs/s**, 0 errors |

## Optimization: dynamic sequence length for the query embedding

The first benchmark run showed that the query embedding took ~45 ms of the API's ~83 ms median latency, while Elasticsearch needed under 10 ms. `EmbeddingEngine` padded every query to 256 tokens, even though a typical query has ~15. Padded positions are masked out of attention and of mean pooling, so they never change the result. They still went through all 6 transformer layers, which is ~94% wasted work.

The fix (`EmbeddingEngine.processInput`/`processOutput`) sends only the real tokens, capped at 256. The ONNX model declares `sequence_length` as a dynamic axis, so no other change was needed.

**Correctness.** For the unit-test query, the Java embedding is bit-for-bit identical before and after the change (max absolute difference 0.0 over the 384 dimensions). The hybrid API's retrieval metrics are unchanged; nDCG@10 on paraphrases moved 0.584 → 0.585, within tie-breaking noise.

| Measure | Before (pad to 256) | After (dynamic) | Change |
| --- | --- | --- | --- |
| Embedding, Java unit test, warm | ~44 ms | ~4 ms | **~11× faster** |
| API latency p50 (single client) | 82.6 ms | 26.2 ms | **3.2× faster** |
| API latency p95 | 136.1 ms | 48.7 ms | **2.8× faster** |
| API latency p99 | 207.1 ms | 98.8 ms | 2.1× faster |
| Max throughput | 19.7 req/s | 98.3 req/s | **5.0× higher** |
| p95 at 16 concurrent clients | 1,016 ms | 245 ms | 4.1× faster |
| Retrieval quality (hybrid) | Recall@10 90.0%, nDCG@10 0.757 | Recall@10 90.0%, nDCG@10 0.757 | unchanged |

Pre-optimization results are kept in [`results/before_dynamic_seq_len/`](results/before_dynamic_seq_len/).

### Takeaways

- **The hybrid wins overall, not on every query type.** On paraphrased queries the hybrid beats BM25 on every metric, and its Recall@1 (38%) beats k-NN's (34%). On exact-keyword queries BM25 alone is best: fusing in the k-NN scores costs 8 pp of Recall@1, though Recall@10 stays at 100%.
- **Measuring first paid off.** The latency breakdown pointed straight at the embedding step. A ~10-line change made the API 3× faster and multiplied throughput by 5 without touching search quality.
- **The suggester helps, but it is aggressive.** It returns a suggestion for every misspelled query and fixes about two thirds of the bad words. It also alters 7–8% of correct words (`fossils` → `fossil`, `lever` → `lower`). That is why Recall@10 recovers only part of what typos cost.

## Methodology

**Known-item retrieval.** `sample_chunks.py` samples 100 chunks with at least 35 words, using a fixed seed (42). Each chunk gets two queries, and the only relevant answer to each is the chunk it came from:

| Set | How it is built |
| --- | --- |
| `paraphrase` | Hand-written ([`data/paraphrases.txt`](data/paraphrases.txt)), phrased like a student's question, reusing as few of the chunk's words as possible. Technical terms with no common synonym are kept (e.g. *Rydberg*, *VSEPR*). |
| `keyword` | Generated automatically: the chunk's 5 highest-IDF non-stopword terms, in their original order. |
| typo variants | Both sets with synthetic typos (swap, drop, replace or double a letter) in up to 2 words of 5+ letters each, with a fixed seed. |

The generated query set is saved to [`data/queries.json`](data/queries.json).

**Modes compared on the same queries:**

| Mode | How it runs |
| --- | --- |
| `bm25` | Sent directly to Elasticsearch, same `multi_match` on `title` + `text_chunk` as `EsClientUtils.buildBM25Query` |
| `knn` | Sent directly to Elasticsearch, same k-NN parameters as `buildKnnQuery` (k = 50, num_candidates = 100). The query is embedded by a Python mirror of `EmbeddingEngine.java`: same model and tokenizer, dynamic sequence length capped at 256, mean pooling, L2 norm. Its output matches the model's own `sentence_embedding` output. |
| `hybrid` | The real API, `GET /v1/search?suggest=false`, i.e. the production code path |

**Metrics.** Recall@1/5/10, MRR@10, nDCG@10 (one relevant document per query), and *Video Recall@10* (any chunk from the right video in the top 10). Latency is measured on the client over 600 requests after a warm-up. Throughput uses 1, 4, 8, 16 and 32 concurrent clients for 20 s each.

**Ingestion.** `ingestion_benchmark.py` creates a temporary index (`youtube-transcripts-bench`) with the mapping from `ElasticSearch/index.txt`. It sends the 36 batches sequentially to `_bulk`, as `inject_data.sh` does, then measures and deletes the index. The main index is never touched.

### Limitations

- The paraphrases were written with the help of an AI assistant, not by independent annotators. They are versioned so they can be inspected and replaced.
- Only the source chunk counts as relevant. Neighbouring chunks of the same video that answer the query just as well count as misses, so absolute recall is underestimated. *Video Recall@10* gives a looser view.
- The corpus vectors were computed from *title + text*, while queries are embedded alone. This is the production behaviour and is measured as is.
- Everything ran on one laptop (Elasticsearch, API and load generator share the CPU), so throughput numbers are a lower bound.

## How to run

With Elasticsearch loaded and the API running (see the main README):

```bash
python3 -m venv .venv && . .venv/bin/activate
pip install -r benchmark/requirements.txt
python benchmark/ingestion_benchmark.py   # optional, ~30 s
python benchmark/run_benchmark.py         # ~6 min, writes results/ and data/queries.json
```

- `python benchmark/run_benchmark.py typos` re-runs only the given sections (`quality`, `typos`, `latency`, `throughput`).
- `python benchmark/run_benchmark.py report` only rebuilds `REPORT.md`.
- `python benchmark/sample_chunks.py` regenerates the sample (same seed, same chunks).
