#!/usr/bin/env bash
# Downloads the WikDict English-Russian dictionary (CC BY-SA, from Wiktionary via DBnary) to dict/en-ru.sqlite3.
set -euo pipefail
cd "$(dirname "$0")/.."
URL="${DICT_URL:-https://download.wikdict.com/dictionaries/sqlite/2_2026-06/en-ru.sqlite3}"
mkdir -p dict
curl -fL --retry 3 -o dict/en-ru.sqlite3.part "$URL"
mv dict/en-ru.sqlite3.part dict/en-ru.sqlite3
