#!/usr/bin/env bash
# Downloads the WikDict English-Russian dictionary (CC BY-SA, from Wiktionary via DBnary) to dict/en-ru.sqlite3.
set -euo pipefail
cd "$(dirname "$0")/.."
URL="${DICT_URL:-https://download.wikdict.com/dictionaries/sqlite/2_2026-06/en-ru.sqlite3}"
mkdir -p dict
curl -fL --retry 3 -o dict/en-ru.sqlite3.part "$URL"
# A mirror may answer with a web page: such a file must not stay as the dictionary.
python3 - dict/en-ru.sqlite3.part <<'PY' || { rm -f dict/en-ru.sqlite3.part; echo "not a WikDict database: $URL" >&2; exit 1; }
import sqlite3, sys
db = sqlite3.connect(sys.argv[1])
for table in ("translation", "simple_translation"):
    if not db.execute(f"SELECT 1 FROM {table} LIMIT 1").fetchone():
        sys.exit(f"{table} is empty")
PY
mv dict/en-ru.sqlite3.part dict/en-ru.sqlite3
