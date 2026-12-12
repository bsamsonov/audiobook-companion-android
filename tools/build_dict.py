import argparse
import re
import sqlite3
from contextlib import closing
from pathlib import Path


ROWS = """
    SELECT lexentry, sense_num, sense, written_rep, trans_list,
           score, importance, 0 AS source, rowid AS seq
    FROM translation
    UNION ALL
    SELECT NULL, NULL, NULL, written_rep, trans_list,
           max_score, rel_importance, 1, rowid
    FROM simple_translation
    WHERE written_rep NOT IN (SELECT written_rep FROM translation WHERE written_rep IS NOT NULL)
    ORDER BY score DESC, importance DESC, source, seq
"""
APOSTROPHES = str.maketrans("‘’ʼ＇", "''''")
LINK = re.compile(r"\[\[(?:[^\]|]*\|)?([^\]]*)\]\]")   # [[page|text]] left over from Wiktionary
BREAKS = re.compile(r"\r\n|[\t\r\n\v\f\x1c-\x1e\x85\u2028\u2029]")


def clean(value):
    return BREAKS.sub(" ", value or "").strip()


def key(headword):
    return headword.lower().translate(APOSTROPHES).encode("utf-8")


def build(source, output):
    entries = {}
    with closing(sqlite3.connect(source.resolve().as_uri() + "?mode=ro", uri=True)) as db:
        for lexentry, sense_num, sense, headword, trans_list, *_ in db.execute(ROWS):
            headword = clean(headword)
            if not headword:
                continue
            parts = (lexentry or "").rsplit("__", 2)
            pos = clean(parts[1]).lower() if len(parts) == 3 else ""
            identity = (lexentry, sense_num, clean(sense))
            senses = entries.setdefault(headword, {}).setdefault(pos, {})
            translations = senses.setdefault(identity, {})
            for value in (trans_list or "").split(" | "):
                value = clean(LINK.sub(r"\1", value.replace("\u0301", "")))
                if value:
                    translations[value] = None

    # Rows arrive in rank order, so each group is placed by its highest-ranked member.
    count = 0
    part = output.with_name(output.name + ".part")   # an interrupted run must not leave half a dictionary
    with part.open("w", encoding="utf-8", newline="\n") as file:
        for headword in sorted(entries, key=key):
            normalized = key(headword).decode("utf-8")
            for pos, senses in entries[headword].items():
                for (_, _, gloss), translations in senses.items():
                    if translations:
                        file.write("\t".join((normalized, headword, pos, gloss, ", ".join(translations))) + "\n")
                        count += 1
    part.replace(output)
    print(f"{count} lines, {output.stat().st_size} bytes")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Convert a WikDict SQLite database to a sorted TSV.")
    parser.add_argument("source", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if args.output.exists() and args.output.samefile(args.source):
        parser.error("source and output must be different files")
    build(args.source, args.output)
