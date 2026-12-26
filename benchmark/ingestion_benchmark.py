"""Bulk-ingestion benchmark.

Creates a temporary index with the same settings/mapping as ElasticSearch/index.txt, sends the
36 NDJSON batches sequentially to `_bulk` (exactly like inject_data.sh), measures the time until
every document is searchable, records the index size and deletes the temporary index.
The production index `youtube-transcripts` is never touched.

    python benchmark/ingestion_benchmark.py      # writes benchmark/results/ingestion.json
"""
import glob
import json
import os
import re
import time

import requests
import urllib3

urllib3.disable_warnings()

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ES = "https://localhost:9200"
AUTH = ("elastic", "user123")
INDEX = "youtube-transcripts-bench"


def es(method, path, **kw):
    r = requests.request(method, f"{ES}/{path}", auth=AUTH, verify=False, timeout=300, **kw)
    r.raise_for_status()
    return r.json()


def main():
    with open(os.path.join(ROOT, "ElasticSearch", "index.txt"), encoding="utf-8") as f:
        body = json.loads(f.read().split("\n", 1)[1])  # drop the "PUT /youtube-transcripts" line

    requests.delete(f"{ES}/{INDEX}", auth=AUTH, verify=False)
    es("PUT", INDEX, json=body)

    files = sorted(glob.glob(os.path.join(ROOT, "ElasticSearch", "data_batches", "*.json")),
                   key=lambda p: int(re.search(r"\((\d+)-", p).group(1)))
    total_bytes = sum(os.path.getsize(p) for p in files)
    docs, errors, batch_times = 0, 0, []
    try:
        t0 = time.perf_counter()
        for path in files:
            with open(path, "rb") as f:
                data = f.read()
            tb = time.perf_counter()
            res = es("POST", f"{INDEX}/_bulk", data=data, headers={"Content-Type": "application/x-ndjson"})
            batch_times.append(time.perf_counter() - tb)
            docs += len(res["items"])
            errors += sum(1 for it in res["items"] if "error" in next(iter(it.values())))
        t_bulk = time.perf_counter() - t0
        es("POST", f"{INDEX}/_refresh")
        t_searchable = time.perf_counter() - t0
        count = es("GET", f"{INDEX}/_count")["count"]
        stats = es("GET", f"{INDEX}/_stats/store")["_all"]
    finally:
        requests.delete(f"{ES}/{INDEX}", auth=AUTH, verify=False)

    out = {
        "batches": len(files),
        "documents_sent": docs,
        "documents_indexed": count,
        "bulk_errors": errors,
        "payload_mb": total_bytes / 2**20,
        "bulk_seconds": t_bulk,
        "seconds_until_searchable": t_searchable,
        "docs_per_second": docs / t_bulk,
        "mb_per_second": total_bytes / 2**20 / t_bulk,
        "mean_batch_seconds": sum(batch_times) / len(batch_times),
        "index_primary_size_mb": stats["primaries"]["store"]["size_in_bytes"] / 2**20,
    }
    os.makedirs(os.path.join(ROOT, "benchmark", "results"), exist_ok=True)
    with open(os.path.join(ROOT, "benchmark", "results", "ingestion.json"), "w") as f:
        json.dump(out, f, indent=2)
    print(json.dumps(out, indent=2))


if __name__ == "__main__":
    main()
