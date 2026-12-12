#!/usr/bin/env python3
"""Compare phone phrases with Whisper words from the same recording."""

import argparse
from bisect import bisect_left, bisect_right
from collections import Counter, defaultdict
from collections.abc import Iterable, Sequence
from dataclasses import dataclass, replace
from itertools import groupby
import json
import math
from pathlib import Path
import re
from statistics import median, quantiles
from tempfile import NamedTemporaryFile
from urllib.parse import quote
import wave


@dataclass(frozen=True, slots=True)
class Word:
    w: str
    start: float
    end: float


@dataclass(frozen=True, slots=True)
class Edit:
    kind: str
    ref: Word | None
    hyp: Word | None


@dataclass(frozen=True, slots=True)
class Hole:
    lost: list[Word]
    markers: list[dict]


QUOTES = str.maketrans("‘’“”", "''\"\"")
WORD = re.compile(r"[^\W_]+(?:'[^\W_]+)*")
GROUPED_DIGITS = re.compile(r"\b\d{1,3}(?:,\d{3})+\b")
ONES = (
    "zero one two three four five six seven eight nine ten eleven twelve "
    "thirteen fourteen fifteen sixteen seventeen eighteen nineteen"
).split()
TENS = "zero ten twenty thirty forty fifty sixty seventy eighty ninety".split()
BELOW_HUNDRED = set(ONES[1:] + TENS[2:])
SCALES = {"hundred", "thousand"}
CONTRACTIONS = {
    "can't": ("can", "not"), "cannot": ("can", "not"),
    "won't": ("will", "not"), "shan't": ("shall", "not"),
    "let's": ("let", "us"), "y'all": ("you", "all"),
    **{f"{w}'s": (w, "is") for w in "he she it that there what who where when how here".split()},
}
ENDINGS = {"n't": "not", "'re": "are", "'ve": "have", "'ll": "will", "'d": "would", "'m": "am"}
SPELLINGS = {"mr": "mister", "ok": "okay"}
for british, american, endings in (
    ("colour", "color", ("", "s", "ed", "ing", "ful", "less")),
    ("grey", "gray", ("", "s", "ed", "ing", "ish")),
):
    SPELLINGS.update({british + ending: american + ending for ending in endings})
for stem in "apolog author categor character critic emphas general memor normal organ real recogn special summar util".split():
    for ending in ("e", "ed", "es", "ing", "ation", "ations"):
        SPELLINGS[stem + "is" + ending] = stem + "iz" + ending


def number_words(number: int) -> list[str]:
    if number < 20:
        return [ONES[number]]
    if number < 100:
        tens, rest = divmod(number, 10)
        return [TENS[tens]] + ([ONES[rest]] if rest else [])
    scale, name = (1000, "thousand") if number >= 1000 else (100, "hundred")
    count, rest = divmod(number, scale)
    return [ONES[count], name] + (number_words(rest) if rest else [])


def expand(word: str) -> Sequence[str]:
    if word.isdecimal() and len(word) <= 4:
        return number_words(int(word))
    if word in CONTRACTIONS:
        return CONTRACTIONS[word]
    for ending, expansion in ENDINGS.items():
        if word.endswith(ending) and len(word) > len(ending):
            return word[:-len(ending)], expansion
    return (SPELLINGS.get(word, word),)


def normalise(words: Iterable[Word]) -> list[Word]:
    tokens = []
    for source in words:
        text = GROUPED_DIGITS.sub(lambda m: m[0].replace(",", ""), source.w.casefold().translate(QUOTES))
        for match in WORD.finditer(text):
            tokens.extend(replace(source, w=token) for token in expand(match[0]))

    result = []
    for i, token in enumerate(tokens):
        following = tokens[i + 1].w if i + 1 < len(tokens) else ""
        if token.w == "a" and following in SCALES:
            token = replace(token, w="one")
        elif token.w == "and" and i > 0 and tokens[i - 1].w in SCALES and following in BELOW_HUNDRED:
            # Keep the conjunction between two separate hundreds or thousands.
            next_scale = tokens[i + 2].w if i + 2 < len(tokens) else ""
            if next_scale != "thousand" and (next_scale != "hundred" or tokens[i - 1].w == "thousand"):
                continue
        result.append(token)
    return result


def align(reference: Sequence[Word], hypothesis: Sequence[Word]) -> list[Edit]:
    """Exact Levenshtein alignment, with diagonal moves preferred on ties."""
    word_masks = defaultdict(int)
    for i, word in enumerate(reference):
        word_masks[word.w] |= 1 << i

    # Myers bit-vector DP. Each column stores two masks for vertical distance
    # changes (+1 and -1), one bit per reference word. Row zero equals j.
    mask = (1 << len(reference)) - 1
    up, down = mask, 0
    columns = [(up, down)]
    for word in hypothesis:
        equal = word_masks.get(word.w, 0)
        vertical = equal | down
        horizontal = (((equal & up) + up) ^ up) | equal
        plus = ((down | ~(horizontal | up)) << 1) | 1
        minus = (up & horizontal) << 1
        up = (minus | ~(vertical | plus)) & mask
        down = plus & vertical
        columns.append((up, down))

    def distance(i: int, j: int) -> int:
        prefix = (1 << i) - 1
        up, down = columns[j]
        return j + (up & prefix).bit_count() - (down & prefix).bit_count()

    edits = []
    i, j = len(reference), len(hypothesis)
    score = distance(i, j)
    while i or j:
        if i and j:
            ref, hyp = reference[i - 1], hypothesis[j - 1]
            cost = int(ref.w != hyp.w)
            if score == distance(i - 1, j - 1) + cost:
                edits.append(Edit("substitute" if cost else "match", ref, hyp))
                i, j, score = i - 1, j - 1, score - cost
                continue
        if i and (not j or score == distance(i - 1, j) + 1):
            edits.append(Edit("delete", reference[i - 1], None))
            i -= 1
        else:
            edits.append(Edit("insert", None, hypothesis[j - 1]))
            j -= 1
        score -= 1
    edits.reverse()
    return edits


def find_holes(edits: Sequence[Edit], events: Iterable[dict]) -> list[Hole]:
    markers = sorted((event for event in events if event["e"] in {"session", "error"}),
                     key=lambda event: event["t"])
    times = [event["t"] for event in markers]

    def in_hole(i: int) -> bool:
        return edits[i].kind == "delete" or (
            edits[i].kind == "match" and 0 < i < len(edits) - 1
            and edits[i - 1].kind == edits[i + 1].kind == "delete"
        )

    holes = []
    for candidate, indices in groupby(range(len(edits)), key=in_hole):
        if candidate:
            lost = [edits[i].ref for i in indices if edits[i].kind == "delete"]
            if len(lost) >= 4:
                # Remove float noise when a marker sits exactly on the 3 s boundary.
                first = bisect_left(times, round(lost[0].start * 1000, 6) - 3000)
                last = bisect_right(times, round(lost[-1].end * 1000, 6) + 3000)
                holes.append(Hole(lost, markers[first:last]))
    return holes


def read_events(path: Path) -> list[dict]:
    events = []
    with path.open("rb") as stream:
        for line in stream:
            try:
                event = json.loads(line.decode("utf-8"))
            except ValueError:
                continue
            if (isinstance(event, dict) and isinstance(event.get("e"), str)
                    and isinstance(event.get("t"), (int, float)) and math.isfinite(event["t"])):
                events.append(event)
    return events


def write_text(path: Path, content: str) -> None:
    temporary = None
    try:
        with NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent, delete=False) as stream:
            temporary = Path(stream.name)
            stream.write(content)
        temporary.replace(path)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def load_reference(run_dir: Path, model: str, redo: bool) -> list[Word]:
    cache = run_dir / f"ref-{quote(model, safe='')}.json"
    if cache.is_file() and not redo:
        data = json.loads(cache.read_text(encoding="utf-8"))
        return [Word(**word) for word in (data["words"] if isinstance(data, dict) else data)]

    from faster_whisper import WhisperModel

    whisper = WhisperModel(model, device="cpu", compute_type="int8", cpu_threads=8, local_files_only=True)
    segments, _ = whisper.transcribe(str(run_dir / "audio.wav"), language="en", word_timestamps=True,
                                    vad_filter=True, beam_size=5)
    texts, words = [], []
    for segment in segments:
        texts.append({"start": segment.start, "end": segment.end, "text": segment.text})
        words.extend({"w": word.word, "start": word.start, "end": word.end} for word in segment.words or ())
    write_text(cache, json.dumps({"words": words, "segments": texts}, ensure_ascii=False) + "\n")
    return [Word(**word) for word in words]


def stamp(seconds: float) -> str:
    minutes, seconds = divmod(int(seconds), 60)
    return f"{minutes:02d}:{seconds:02d}"


def percent(count: int, total: int) -> str:
    return f"{100 * count / total:.1f}%" if total else "—"


def markdown(text: str) -> str:
    return re.sub(r"([\\`*_{}\[\]<>|~])", r"\\\1", " ".join(text.split()))


def word_text(words: Iterable[Word]) -> str:
    return markdown(" ".join(word.w.strip() for word in words))


def marker_text(event: dict) -> str:
    label = f"session {event.get('n', '—')}" if event["e"] == "session" else f"error {event.get('name', '—')}"
    return f"{markdown(label)} ({stamp(event['t'] / 1000)})"


def minute_tables(edits: Iterable[Edit], reference: Iterable[Word], phrases: Iterable[Word],
                  start: float, stop: float) -> tuple[list[str], list[str]]:
    stats = defaultdict(Counter)
    ref_texts, hyp_texts = defaultdict(list), defaultdict(list)
    for edit in edits:
        word = edit.ref if edit.ref is not None else edit.hyp
        stats[int(word.start // 60)][edit.kind] += 1
    for word in reference:
        ref_texts[int(word.start // 60)].append(word)
    for phrase in phrases:
        hyp_texts[int(phrase.end // 60)].append(phrase)

    minutes = set(range(int(start // 60), math.ceil(stop / 60))) if stop > start else set()
    minutes.update(stats, ref_texts, hyp_texts)
    rates = ["| Minute | Reference words | Substitutions | Deletions | Insertions | WER |", "| --- | ---: | ---: | ---: | ---: | ---: |"]
    texts = ["| Minute | Reference | Phone |", "| --- | --- | --- |"]
    for minute in sorted(minutes):
        label = f"{stamp(minute * 60)}–{stamp((minute + 1) * 60)}"
        row = stats[minute]
        substitutions, deletions, insertions = (row[kind] for kind in ("substitute", "delete", "insert"))
        ref_count = row["match"] + substitutions + deletions
        wer = percent(substitutions + deletions + insertions, ref_count)
        rates.append(f"| {label} | {ref_count} | {substitutions} | {deletions} | {insertions} | {wer} |")
        texts.append(f"| {label} | {word_text(ref_texts[minute])} | {word_text(hyp_texts[minute])} |")
    return rates, texts


def compare(reference: list[Word], events: list[dict], duration: float, model: str,
            start: float = 0, stop: float | None = None) -> tuple[str, str]:
    def selected(time: float) -> bool:
        return time >= start and (stop is None or time < stop)

    ref_words = [word for word in reference if selected(word.start)]
    cut_events = [event for event in events if selected(event["t"] / 1000)]
    phrases = [Word(event["text"], event["t"] / 1000, event["t"] / 1000)
               for event in cut_events if event["e"] == "phrase"]
    ref, hyp = normalise(ref_words), normalise(phrases)
    edits = align(ref, hyp)
    counts = Counter(edit.kind for edit in edits)
    holes = find_holes(edits, events)
    lost = sum(len(hole.lost) for hole in holes)
    s, d, i = (counts[kind] for kind in ("substitute", "delete", "insert"))
    latency = [edit.hyp.end - edit.ref.end for edit in edits if edit.kind == "match"]
    if latency:
        p90 = quantiles(latency, n=10, method="inclusive")[8] if len(latency) > 1 else latency[0]
        delay = f"Delay of a finished phrase: median {median(latency):.2f} s, p90 {p90:.2f} s."
    else:
        delay = "No matching words to measure the delay by."
    summary = [
        f"Words: {len(ref)} in the reference, {len(hyp)} in the text of the phone.",
        f"WER {percent(s + d + i, len(ref))}. Substitutions {s} ({percent(s, len(ref))}), "
        f"deletions {d} ({percent(d, len(ref))}), insertions {i} ({percent(i, len(ref))}).",
        f"Holes: {len(holes)}, words lost in them: {lost}.",
        delay,
    ]

    end = duration if stop is None else min(stop, duration)
    rates, texts = minute_tables(edits, ref_words, phrases, start, end)
    report = ["# Transcript comparison", "", f"Whisper model: {markdown(model)}.", "", *summary, "",
              f"From {start:g} s. " + (f"To {stop:g} s (exclusive)." if stop is not None else "To the end of the recording."),
              "Reference words are selected by their start, phrases of the phone as a whole by the time they were finished. "
              "So there may be extra and missing words at the edges of the excerpt.",
              "Numbers, contractions and spelling variants are brought to one form before counting.",
              "Ambiguous contractions: ’s after a pronoun is read as is, ’d as would.",
              "The delay is counted from the end of a matching word to the moment its phrase was finished. Negative values are kept.",
              "", "## Holes", "",
              "At least four deleted words. A single match between deletions does not split a hole. "
              "Sessions and errors within three seconds of a hole are noted.", ""]
    for hole in holes:
        first, last = hole.lost[0].start, hole.lost[-1].end
        annotations = f". Nearby: {', '.join(map(marker_text, hole.markers))}" if hole.markers else ""
        report.append(f"- {stamp(first)}–{stamp(last)}, words lost: {len(hole.lost)}. {word_text(hole.lost)}{annotations}.")
    if not holes:
        report.append("No holes.")

    report.extend(["", "## Possible repeats", "", "Four or more inserted words in a row.", ""])
    repeats = []
    for kind, run in groupby(edits, key=lambda edit: edit.kind):
        if kind == "insert":
            words = [edit.hyp for edit in run]
            if len(words) >= 4:
                repeats.append(f"- {stamp(words[0].start)}–{stamp(words[-1].end)}, words inserted: {len(words)}. {word_text(words)}.")
    report.extend(repeats or ["No insertions of that length."])

    substitutions = Counter((edit.ref.w, edit.hyp.w) for edit in edits if edit.kind == "substitute")
    report.extend(["", "## 30 most frequent substitutions", ""])
    report.extend([f"- {markdown(a)} → {markdown(b)}: {n}" for (a, b), n in substitutions.most_common(30)]
                  or ["No substitutions."])

    types = Counter(event["e"] for event in cut_events)
    errors = Counter(event.get("name", "—") for event in cut_events if event["e"] == "error")
    report.extend(["", "## Sessions, errors and events", "", f"Sessions: {types['session']}. Errors: {types['error']}.", ""])
    report.extend(f"- {markdown(name)}: {count}" for name, count in errors.most_common())
    report.extend(["", "Events by type: " + (", ".join(f"{markdown(kind)} ({n})" for kind, n in types.most_common()) or "none"),
                   "", "## WER by minute of the recording", "",
                   "Substitutions and deletions belong to the minute the reference word starts in, insertions to the minute the phrase was finished in.",
                   "WER is undefined where the reference is empty.", "", *rates,
                   "", "## Texts by minute of the recording", "", *texts])
    return "\n".join(summary), "\n".join(report) + "\n"


def seconds(value: str) -> float:
    number = float(value)
    if not math.isfinite(number) or number < 0:
        raise argparse.ArgumentTypeError("a finite non-negative time in seconds is expected")
    return number


def main() -> None:
    parser = argparse.ArgumentParser(description="Compare the transcript of the phone with Whisper on the same recording.")
    parser.add_argument("run_dir", type=Path)
    parser.add_argument("--model", default="large-v3-turbo")
    parser.add_argument("--from", dest="start", type=seconds, default=0, help="start of a word or end of a phrase, inclusive")
    parser.add_argument("--to", dest="stop", type=seconds, help="start of a word or end of a phrase, exclusive")
    parser.add_argument("--redo", action="store_true", help="make the reference again")
    args = parser.parse_args()
    if args.stop is not None and args.stop <= args.start:
        parser.error("--to must be greater than --from")

    try:
        with wave.open(str(args.run_dir / "audio.wav"), "rb") as audio:
            duration = audio.getnframes() / audio.getframerate()
        events = read_events(args.run_dir / "events.jsonl")
        reference = load_reference(args.run_dir, args.model, args.redo)
        summary, report = compare(reference, events, duration, args.model, args.start, args.stop)
        path = args.run_dir / "report.md"
        write_text(path, report)
    except (OSError, ImportError, ValueError, EOFError, wave.Error) as error:
        parser.exit(1, f"Error: {error}\n")
    print(f"{summary}\nReport: {path}")


if __name__ == "__main__":
    main()
