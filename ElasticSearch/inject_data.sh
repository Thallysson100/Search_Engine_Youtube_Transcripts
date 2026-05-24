for f in $(ls -v data_batches/*.json); do
  echo "Enviando $f"

  curl \
    -H "Content-Type: application/x-ndjson" \
    -X POST "https://localhost:9200/youtube-transcripts/_bulk?pretty" \
    --data-binary "@$f" \
    --user "elastic:user123" \
    --insecure

  echo ""
  echo "----------------------------------------"
done
