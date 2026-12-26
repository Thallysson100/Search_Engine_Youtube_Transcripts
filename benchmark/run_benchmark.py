"""Search quality, latency, throughput and spelling-correction benchmark.

Prerequisites: Elasticsearch running with the `youtube-transcripts` index loaded and the
Spring Boot API running on http://localhost:8080 (see README "How to Run").

    python benchmark/run_benchmark.py

Outputs benchmark/results/results.json and benchmark/results/REPORT.md.

Methodology (known-item retrieval)
----------------------------------
100 transcript chunks were sampled with a fixed seed (sample_chunks.py). For each one there
are two queries whose single relevant answer is that source chunk:

* paraphrase - hand-written, mostly different wording (data/paraphrases.txt);
* keyword    - the 5 rarest (highest IDF) non-stopword terms of the chunk, generated here.

Both sets are also corrupted with synthetic typos to evaluate the "did you mean" feature.

Retrieval modes compared on exactly the same queries:

* bm25   - the same multi_match query the API builds (EsClientUtils.buildBM25Query);
* knn    - the same k-NN query the API builds, with the query embedded by the same ONNX model,
           tokenizer, padding (256), mean pooling and L2 normalisation as EmbeddingEngine.java;
* hybrid - the real API (GET /v1/search), i.e. BM25 + k-NN + z-score fusion.
"""
import glob
import json
import math
import os
import platform
import random
import re
import statistics
import subprocess
import threading
import time
from collections import Counter
from concurrent.futures import ThreadPoolExecutor

import numpy as np
import onnxruntime as ort
import requests
import urllib3
from tokenizers import Tokenizer

urllib3.disable_warnings()

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BENCH = os.path.join(ROOT, "benchmark")
ES_URL = "https://localhost:9200/youtube-transcripts"
ES_AUTH = ("elastic", "user123")
API_URL = "http://localhost:8080/v1/search"
K = 10
SEED = 42
MAX_SEQ = 256

STOPWORDS = set("""a about above after again against all also am an and any are as at be because been before
being below between both but by can could did do does doing down during each few for from further gonna got
gotta had has have having he her here hers herself him himself his how i if in into is it its itself just
let lets like me more most my myself no nor not now of off on once only or other our ours ourselves out over
own really right same say says she should so some such than that the their theirs them themselves then there
these they this those through to too under until up very was we well were what when where which while who whom
why will with would you your yours yourself yourselves going go get gets one two three thing things way kind
actually little bit lot let's i'm it's that's we're you're they're there's don't can't i'll we'll you'd
okay ok maybe see look think thinking want make made something saying talk talking let draw drawing""".split())

session = requests.Session()


# --------------------------------------------------------------------------- data

def load_corpus():
    docs = {}
    for path in glob.glob(os.path.join(ROOT, "ElasticSearch", "data_batches", "*.json")):
        with open(path, encoding="utf-8") as f:
            lines = f.read().splitlines()
        for i in range(0, len(lines), 2):
            _id = str(json.loads(lines[i])["index"]["_id"])
            d = json.loads(lines[i + 1])
            docs[_id] = {"url": d["url"], "text": d["text_chunk"], "title": d["title"],
                         "channel": d["channel"], "words": d["chunk_word_count"],
                         "ts": d["timestamp_seconds"], "date": d["publication_date"]}
    return docs


def tokenize(text):
    return re.findall(r"[a-z][a-z']+", text.lower())


def build_queries(corpus):
    chunks = json.load(open(os.path.join(BENCH, "data", "sampled_chunks.json"), encoding="utf-8"))
    paraphrases = [l.strip() for l in open(os.path.join(BENCH, "data", "paraphrases.txt"), encoding="utf-8") if l.strip()]
    assert len(chunks) == len(paraphrases), "one paraphrase per sampled chunk"

    df = Counter()
    for d in corpus.values():
        df.update(set(tokenize(d["text"])))
    n_docs = len(corpus)

    queries = []
    for chunk, para in zip(chunks, paraphrases):
        terms = [t for t in dict.fromkeys(tokenize(chunk["text_chunk"])) if t not in STOPWORDS and len(t) > 2]
        top = sorted(terms, key=lambda t: -math.log(n_docs / df[t]))[:5]
        keyword = " ".join(t for t in terms if t in top)  # keep original word order
        queries.append({"id": chunk["_id"], "url": chunk["url"], "paraphrase": para, "keyword": keyword})
    return queries


def add_typo(word, rng):
    i = rng.randrange(1, len(word) - 1)
    op = rng.choice(["swap", "drop", "replace", "double"])
    if op == "swap":
        return word[:i] + word[i + 1] + word[i] + word[i + 2:]
    if op == "drop":
        return word[:i] + word[i + 1:]
    if op == "double":
        return word[:i] + word[i] + word[i:]
    return word[:i] + rng.choice("abcdefghijklmnopqrstuvwxyz".replace(word[i], "")) + word[i + 1:]


def typo_query(q, rng):
    """Introduces one typo in up to two words of length >= 5 (deterministic for a given rng)."""
    words = q.split()
    candidates = [i for i, w in enumerate(words) if len(w) >= 5 and w.isalpha()]
    for i in rng.sample(candidates, min(2, len(candidates))):
        words[i] = add_typo(words[i], rng)
    return " ".join(words)


# --------------------------------------------------------------------------- embedding

class Embedder:
    """Python mirror of EmbeddingEngine.java (same files, padding, pooling and normalisation)."""

    def __init__(self):
        model_dir = os.path.join(ROOT, "models", "all-MiniLM-L6-v2")
        self.tok = Tokenizer.from_file(os.path.join(model_dir, "tokenizer.json"))
        # tokenizer.json pads/truncates to 128 tokens; the padding is stripped in __call__.
        self.sess = ort.InferenceSession(os.path.join(model_dir, "model.onnx"), providers=["CPUExecutionProvider"])

    def __call__(self, text):
        # Dynamic sequence length, like EmbeddingEngine.java: only the real tokens
        # (attention_mask == 1, capped at MAX_SEQ) are sent to the model.
        enc = self.tok.encode(text)
        n = min(sum(enc.attention_mask), MAX_SEQ)
        ids = np.array([enc.ids[:n]], dtype=np.int64)
        mask = np.array([enc.attention_mask[:n]], dtype=np.int64)
        tokens = self.sess.run(["token_embeddings"], {"input_ids": ids, "attention_mask": mask})[0]
        m = mask[..., None].astype(tokens.dtype)
        mean = (tokens * m).sum(1) / m.sum(1)
        return (mean / (np.linalg.norm(mean, axis=1, keepdims=True) + 1e-12))[0].tolist()


# --------------------------------------------------------------------------- retrieval

def es_search(body):
    r = session.post(f"{ES_URL}/_search", json=body, auth=ES_AUTH, verify=False, timeout=30)
    r.raise_for_status()
    data = r.json()
    return [h["_source"]["url"] for h in data["hits"]["hits"]], data["took"]


def bm25(query):
    return es_search({"size": K, "_source": ["url"],
                      "query": {"bool": {"should": [{"multi_match": {"query": query, "fields": ["title", "text_chunk"]}}]}}})


def knn(vector):
    return es_search({"size": K, "_source": ["url"],
                      "query": {"knn": {"field": "embedding", "query_vector": vector, "k": 50,
                                        "num_candidates": 100, "filter": {"bool": {}}}}})


def api(query, suggest=False):
    t0 = time.perf_counter()
    r = session.get(API_URL, params={"query": query, "page": 1, "suggest": str(suggest).lower()}, timeout=60)
    elapsed = (time.perf_counter() - t0) * 1000
    r.raise_for_status()
    data = r.json()
    return [x["url"] for x in data.get("results") or []], elapsed, data.get("suggestion")


# --------------------------------------------------------------------------- metrics

def video_of(url):
    return re.search(r"v=([^&]+)", url).group(1)


def score(results_per_query, relevant_urls):
    ranks, video_hits = [], 0
    for urls, rel in zip(results_per_query, relevant_urls):
        ranks.append(urls.index(rel) + 1 if rel in urls else None)
        video_hits += any(video_of(u) == video_of(rel) for u in urls)
    n = len(ranks)
    return {
        "recall@1": sum(r == 1 for r in ranks) / n,
        "recall@5": sum(r is not None and r <= 5 for r in ranks) / n,
        "recall@10": sum(r is not None for r in ranks) / n,
        "mrr@10": sum(1 / r for r in ranks if r) / n,
        "ndcg@10": sum(1 / math.log2(r + 1) for r in ranks if r) / n,
        "video_recall@10": video_hits / n,
    }


def pct(values, p):
    s = sorted(values)
    return s[min(len(s) - 1, max(0, math.ceil(p / 100 * len(s)) - 1))]


def lat_stats(values):
    return {"n": len(values), "mean_ms": statistics.mean(values), "p50_ms": pct(values, 50),
            "p95_ms": pct(values, 95), "p99_ms": pct(values, 99), "max_ms": max(values)}


def strip_em(s):
    return re.sub(r"</?em>", "", s or "").strip()


# --------------------------------------------------------------------------- benchmark sections

def quality(queries, embedder):
    rel = [q["url"] for q in queries]
    out = {}
    for qset in ("paraphrase", "keyword"):
        texts = [q[qset] for q in queries]
        res = {"bm25": [bm25(t)[0] for t in texts],
               "knn": [knn(embedder(t))[0] for t in texts],
               "hybrid": [api(t)[0] for t in texts]}
        out[qset] = {mode: score(r, rel) for mode, r in res.items()}
    # both query sets together
    out["all"] = {}
    for mode in ("bm25", "knn", "hybrid"):
        out["all"][mode] = {m: (out["paraphrase"][mode][m] + out["keyword"][mode][m]) / 2 for m in out["paraphrase"][mode]}
    return out


def typos(queries):
    rng = random.Random(SEED)
    rel = [q["url"] for q in queries]
    out = {}
    for qset in ("keyword", "paraphrase"):
        clean = [q[qset] for q in queries]
        noisy = [typo_query(c, rng) for c in clean]
        no_sugg = [api(t, suggest=False)[0] for t in noisy]
        with_sugg, suggestions = [], []
        for t in noisy:
            urls, _, s = api(t, suggest=True)
            with_sugg.append(urls)
            suggestions.append(strip_em(s))
        changed = sum(1 for s in suggestions if s)
        # word-level evaluation, with the same punctuation normalisation the API applies
        norm = lambda s: re.sub(r"[^a-z0-9\s]", " ", s.lower()).split()
        typo_words = typo_fixed = clean_words = clean_broken = exact = 0
        for c, t, s in zip(clean, noisy, suggestions):
            c, t, s = norm(c), norm(t), norm(s) if s else norm(t)
            exact += s == c
            aligned = len(c) == len(t) == len(s)
            for i in range(len(c)):
                if t[i] != c[i]:
                    typo_words += 1
                    typo_fixed += aligned and s[i] == c[i]
                elif aligned:
                    clean_words += 1
                    clean_broken += s[i] != c[i]
        out[qset] = {
            "n": len(clean),
            "examples": [{"clean": c, "typo": t, "suggestion": s} for c, t, s in list(zip(clean, noisy, suggestions))[:8]],
            "suggestion_returned_rate": changed / len(clean),
            "query_fully_corrected_rate": exact / len(clean),
            "misspelled_words": typo_words,
            "misspelled_words_fixed_rate": typo_fixed / typo_words,
            "correct_words_wrongly_changed_rate": clean_broken / clean_words,
            "recall@10_clean": score([api(c)[0] for c in clean], rel)["recall@10"],
            "recall@10_typo_no_suggest": score(no_sugg, rel)["recall@10"],
            "recall@10_typo_with_suggest": score(with_sugg, rel)["recall@10"],
        }
    return out


def latency(queries, embedder, repeats=3):
    texts = [q[s] for q in queries for s in ("paraphrase", "keyword")]
    for t in texts[:20]:  # warm-up (JIT, caches, ONNX session)
        api(t)
    e2e, e2e_sugg, emb, es_bm25, es_knn = [], [], [], [], []
    for _ in range(repeats):
        for t in texts:
            e2e.append(api(t)[1])
            t0 = time.perf_counter()
            v = embedder(t)
            emb.append((time.perf_counter() - t0) * 1000)
            es_bm25.append(bm25(t)[1])
            es_knn.append(knn(v)[1])
    for t in texts:
        e2e_sugg.append(api(t, suggest=True)[1])
    return {"api_end_to_end_suggest_false": lat_stats(e2e),
            "api_end_to_end_suggest_true": lat_stats(e2e_sugg),
            "query_embedding_onnx_python": lat_stats(emb),
            "es_took_bm25": lat_stats(es_bm25),
            "es_took_knn": lat_stats(es_knn)}


def throughput(queries, levels=(1, 4, 8, 16, 32), duration=20):
    texts = [q[s] for q in queries for s in ("paraphrase", "keyword")]
    out = {}
    for c in levels:
        stop = time.perf_counter() + duration
        lats, errors, lock = [], [0], threading.Lock()

        def worker(seed):
            s = requests.Session()
            rng = random.Random(seed)
            while time.perf_counter() < stop:
                t0 = time.perf_counter()
                try:
                    s.get(API_URL, params={"query": rng.choice(texts), "suggest": "false"}, timeout=60).raise_for_status()
                    with lock:
                        lats.append((time.perf_counter() - t0) * 1000)
                except Exception:
                    with lock:
                        errors[0] += 1

        t_start = time.perf_counter()
        with ThreadPoolExecutor(c) as ex:
            list(ex.map(worker, range(c)))
        wall = time.perf_counter() - t_start
        out[str(c)] = {"requests": len(lats), "errors": errors[0], "qps": len(lats) / wall, **lat_stats(lats)}
        print(f"  concurrency {c:>2}: {out[str(c)]['qps']:.1f} req/s, p95 {out[str(c)]['p95_ms']:.0f} ms")
    return out


def dataset_stats(corpus):
    vids = {}
    for d in corpus.values():
        v = video_of(d["url"])
        vids[v] = max(vids.get(v, 0), d["ts"])
    dates = sorted(d["date"] for d in corpus.values())
    idx = session.get(f"{ES_URL}/_stats/store,docs", auth=ES_AUTH, verify=False).json()["_all"]
    return {"chunks": len(corpus), "videos": len(vids), "channels": len({d["channel"] for d in corpus.values()}),
            "transcript_hours_approx": sum(vids.values()) / 3600,
            "words": sum(d["words"] for d in corpus.values()),
            "publication_range": [dates[0], dates[-1]], "embedding_dims": 384,
            "index_primary_size_mb": idx["primaries"]["store"]["size_in_bytes"] / 2**20,
            "index_total_size_mb_with_replicas": idx["total"]["store"]["size_in_bytes"] / 2**20}


def environment():
    def sh(cmd):
        try:
            return subprocess.run(cmd, shell=True, capture_output=True, text=True, env={**os.environ, "LC_ALL": "C"}).stdout.strip()
        except Exception:
            return ""
    return {"cpu": sh("lscpu | grep 'Model name' | cut -d: -f2 | xargs"), "cores": os.cpu_count(),
            "ram_gb": round(os.sysconf("SC_PAGE_SIZE") * os.sysconf("SC_PHYS_PAGES") / 2**30, 1),
            "os": platform.platform(), "es_cluster": "2 nodes, Docker, 1 GB mem limit each, 4 shards + 1 replica",
            "date": time.strftime("%Y-%m-%d")}


# --------------------------------------------------------------------------- report

def report(r):
    q, t, l, tp, ds = r["quality"], r["typos"], r["latency"], r["throughput"], r["dataset"]
    f = lambda x: f"{100 * x:.1f}%"
    lines = ["# Benchmark Report", "", f"Generated by `benchmark/run_benchmark.py` on {r['environment']['date']}.", "",
             "## Environment", "", "| | |", "| --- | --- |"]
    lines += [f"| {k} | {v} |" for k, v in r["environment"].items()]
    lines += ["", "## Dataset", "", "| | |", "| --- | --- |"]
    lines += [f"| {k} | {round(v, 1) if isinstance(v, float) else v} |" for k, v in ds.items()]
    lines += ["", "## Retrieval quality (known-item, 100 queries per set)", ""]
    for qset in ("paraphrase", "keyword", "all"):
        lines += [f"### {qset}", "", "| mode | Recall@1 | Recall@5 | Recall@10 | MRR@10 | nDCG@10 | Video Recall@10 |",
                  "| --- | --- | --- | --- | --- | --- | --- |"]
        for mode, m in q[qset].items():
            lines.append(f"| {mode} | {f(m['recall@1'])} | {f(m['recall@5'])} | {f(m['recall@10'])} | {m['mrr@10']:.3f} | {m['ndcg@10']:.3f} | {f(m['video_recall@10'])} |")
        lines.append("")
    lines += ["## Spelling correction (synthetic typos, up to 2 per query)", "",
              "| query set | misspelled words fixed | correct words wrongly changed | query fully corrected | Recall@10 clean | Recall@10 typo, no suggest | Recall@10 typo, with suggest |",
              "| --- | --- | --- | --- | --- | --- | --- |"]
    for qset, m in t.items():
        lines.append(f"| {qset} | {f(m['misspelled_words_fixed_rate'])} ({m['misspelled_words']} words) | {f(m['correct_words_wrongly_changed_rate'])} | {f(m['query_fully_corrected_rate'])} | {f(m['recall@10_clean'])} | {f(m['recall@10_typo_no_suggest'])} | {f(m['recall@10_typo_with_suggest'])} |")
    lines += ["", "## Latency (single client, ms)", "", "| measure | n | mean | p50 | p95 | p99 | max |", "| --- | --- | --- | --- | --- | --- | --- |"]
    for k, m in l.items():
        lines.append(f"| {k} | {m['n']} | {m['mean_ms']:.1f} | {m['p50_ms']:.1f} | {m['p95_ms']:.1f} | {m['p99_ms']:.1f} | {m['max_ms']:.1f} |")
    lines += ["", "## Throughput (`/v1/search`, suggest=false, 20 s per level)", "",
              "| concurrent clients | requests | errors | req/s | p50 ms | p95 ms | p99 ms |", "| --- | --- | --- | --- | --- | --- | --- |"]
    for c, m in tp.items():
        lines.append(f"| {c} | {m['requests']} | {m['errors']} | {m['qps']:.1f} | {m['p50_ms']:.0f} | {m['p95_ms']:.0f} | {m['p99_ms']:.0f} |")
    if "ingestion" in r:
        ing = r["ingestion"]
        lines += ["", "## Ingestion (`_bulk`, from `ingestion_benchmark.py`)", "", "| | |", "| --- | --- |"]
        lines += [f"| {k} | {round(v, 1) if isinstance(v, float) else v} |" for k, v in ing.items()]
    return "\n".join(lines) + "\n"


def main():
    """`python run_benchmark.py [section ...]` re-runs only the given sections
    (quality, typos, latency, throughput) and keeps the others from results.json.
    `python run_benchmark.py report` only rebuilds REPORT.md (e.g. after ingestion_benchmark.py)."""
    import sys
    os.makedirs(os.path.join(BENCH, "results"), exist_ok=True)
    res_path = os.path.join(BENCH, "results", "results.json")
    only = set(sys.argv[1:])
    corpus = load_corpus()
    queries = build_queries(corpus)
    with open(os.path.join(BENCH, "data", "queries.json"), "w", encoding="utf-8") as f:
        json.dump(queries, f, indent=2, ensure_ascii=False)
    embedder = Embedder()
    results = json.load(open(res_path)) if only and os.path.exists(res_path) else {}
    results.update({"environment": environment(), "dataset": dataset_stats(corpus)})
    sections = {"quality": lambda: quality(queries, embedder), "typos": lambda: typos(queries),
                "latency": lambda: latency(queries, embedder), "throughput": lambda: throughput(queries)}
    for name, fn in sections.items():
        if not only or name in only:
            print(f"{name}...")
            results[name] = fn()
    ing_path = os.path.join(BENCH, "results", "ingestion.json")
    if os.path.exists(ing_path):
        results["ingestion"] = json.load(open(ing_path))
    with open(os.path.join(BENCH, "results", "results.json"), "w") as f:
        json.dump(results, f, indent=2)
    with open(os.path.join(BENCH, "results", "REPORT.md"), "w") as f:
        f.write(report(results))
    print(report(results))


if __name__ == "__main__":
    main()
