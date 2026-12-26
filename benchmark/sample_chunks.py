"""Step 1 - Deterministically sample transcript chunks to build the known-item query set.

Writes benchmark/data/sampled_chunks.json with id, url, title, channel and text of each chunk.
Paraphrase queries for these chunks are then written by hand into benchmark/data/queries.json.
"""
import glob
import json
import os
import random

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SEED = 42
N = 100
MIN_WORDS = 35


def load_docs():
    docs = []
    for path in sorted(glob.glob(os.path.join(ROOT, "ElasticSearch", "data_batches", "*.json"))):
        with open(path, encoding="utf-8") as f:
            lines = f.read().splitlines()
        for i in range(0, len(lines), 2):
            action = json.loads(lines[i])
            doc = json.loads(lines[i + 1])
            doc.pop("embedding", None)
            doc["_id"] = str(action["index"]["_id"])
            docs.append(doc)
    return docs


def main():
    docs = [d for d in load_docs() if d["chunk_word_count"] >= MIN_WORDS]
    docs.sort(key=lambda d: int(d["_id"]))
    sample = random.Random(SEED).sample(docs, N)
    out = [{k: d[k] for k in ("_id", "url", "title", "channel", "text_chunk")} for d in sample]
    os.makedirs(os.path.join(ROOT, "benchmark", "data"), exist_ok=True)
    with open(os.path.join(ROOT, "benchmark", "data", "sampled_chunks.json"), "w", encoding="utf-8") as f:
        json.dump(out, f, indent=2, ensure_ascii=False)
    print(f"sampled {len(out)} chunks (seed={SEED}, min_words={MIN_WORDS}) from {len(docs)} eligible")


if __name__ == "__main__":
    main()
