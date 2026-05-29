#!/bin/bash

if [ $# -eq 0 ]; then
  echo "Usage: $0 \"<query>\" (optional)<page> (optional)<should suggest (true/false)>"
  echo "Example: $0 'boling pont channel:\"Khan Academy\" date:>=2014-01-01 date:<=2014-12-31 time:>=00:02:00 time:<=00:06:00 \"water\"'"
  exit 1
fi

query="$1"
page="$2"
suggest="$3"

# URL encode
query_encoded=$(printf '%s' "$query" | jq -sRr @uri)

curl -s "http://localhost:8080/v1/search?query=${query_encoded}&page=${page}&suggest=${suggest}" | jq .