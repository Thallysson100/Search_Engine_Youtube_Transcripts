#!/bin/bash

# Verifica se foi passada uma query
if [ $# -eq 0 ]; then
  echo "Uso: $0 \"sua query aqui\""
  exit 1
fi

# Junta todos os argumentos em uma string
query="$*"

# Substitui espaços por +
query_encoded="${query// /+}"

# Executa o curl e formata com jq
curl "http://localhost:8080/v1/search?query=${query_encoded}&page=1" | jq

