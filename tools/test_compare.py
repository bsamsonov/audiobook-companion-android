import contextlib
from collections import Counter
import io
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from time import perf_counter
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch
import wave

from compare import Word, align, compare, find_holes, load_reference, main, normalise, read_events


def timed_words(text):
    return [Word(word, i, i + 0.5) for i, word in enumerate(text.split())]


class NormalisationTests(unittest.TestCase):
    def test_equivalent_texts(self):
        cases = [
            ("It’s ‘OK’, Mr. Grey! Well-coloured—well organised.",
             "It is okay mister Gray well colored well organized"),
            ("I’m sure they’ll say we’re right, but he can’t and she won’t.",
             "I am sure they will say we are right but he cannot and she will not"),
            ("Don’t change the child’s promise.", "Do not change the child's promise"),
            ("20, 120, 1,002, 9999, 0", "Twenty, a hundred and twenty, one thousand and two, "
                                      "nine thousand nine hundred and ninety-nine, zero"),
            ("1,200", "One thousand and two hundred"),
        ]
        for first, second in cases:
            with self.subTest(first=first):
                a = [word.w for word in normalise(timed_words(first))]
                b = [word.w for word in normalise(timed_words(second))]
                self.assertEqual(a, b)

    def test_expansion_preserves_each_source_time(self):
        words = [Word("It’s", 1, 1.5), Word("103!", 2, 2.5), Word("well-known", 3, 4)]
        self.assertEqual(normalise(words), [
            Word("it", 1, 1.5), Word("is", 1, 1.5),
            Word("one", 2, 2.5), Word("hundred", 2, 2.5), Word("three", 2, 2.5),
            Word("well", 3, 4), Word("known", 3, 4),
        ])

    def test_keeps_a_conjunction_outside_a_number(self):
        words = normalise(timed_words("One hundred and thousands of others"))
        self.assertEqual([word.w for word in words], "one hundred and thousands of others".split())


class AlignmentTests(unittest.TestCase):
    def test_exact_counts_and_word_order(self):
        ref = timed_words("alpha bravo charlie delta echo foxtrot golf hotel")
        hyp = timed_words("alpha bronze charlie echo foxtrot golf india juliet hotel")
        edits = align(ref, hyp)
        self.assertEqual(Counter(edit.kind for edit in edits),
                         {"match": 6, "substitute": 1, "delete": 1, "insert": 2})
        self.assertEqual([edit.ref for edit in edits if edit.ref is not None], ref)
        self.assertEqual([edit.hyp for edit in edits if edit.hyp is not None], hyp)
        substitute, = [edit for edit in edits if edit.kind == "substitute"]
        self.assertEqual((substitute.ref.w, substitute.hyp.w), ("bravo", "bronze"))

    def test_empty_transcripts_and_reordered_repeated_words(self):
        a, b = timed_words("a b a b a"), timed_words("b a b a b")
        for ref, hyp, expected in (([], [], {}), (a, [], {"delete": 5}), ([], b, {"insert": 5}),
                                    (a, b, {"match": 4, "delete": 1, "insert": 1})):
            with self.subTest(ref=ref, hyp=hyp):
                self.assertEqual(Counter(edit.kind for edit in align(ref, hyp)), expected)

    def test_hole_bridges_one_match_and_marks_nearby_events(self):
        ref = [Word(word, time, time + 0.5) for word, time in zip(
            "head first second bridge third fourth tail".split(), (2, 3.02, 4, 5, 6, 6.56, 8)
        )]
        edits = align(ref, timed_words("head bridge tail"))
        session = {"e": "session", "t": 20, "n": 3}
        error = {"e": "error", "t": 10060, "name": "CLIENT"}
        hole, = find_holes(edits, [error, {"e": "session", "t": 19}, session, {"e": "error", "t": 10061}])
        self.assertEqual((hole.lost[0].start, hole.lost[-1].end), (3.02, 7.06))
        self.assertEqual([word.w for word in hole.lost], ["first", "second", "third", "fourth"])
        self.assertEqual(hole.markers, [session, error])

        ref = timed_words("first second two matches third fourth")
        self.assertEqual(find_holes(align(ref, timed_words("two matches")), []), [])

    def test_five_thousand_words(self):
        ref = [Word(f"word{i}", i, i + 0.5) for i in range(5000)]
        hyp = ref[:1200] + ref[1600:3000] + [Word(f"repeat{i}", 3000, 3000) for i in range(400)] + ref[3000:]
        start = perf_counter()
        edits = align(ref, hyp)
        self.assertLess(perf_counter() - start, 10)
        self.assertEqual(Counter(edit.kind for edit in edits), {"match": 4600, "delete": 400, "insert": 400})
        hole, = find_holes(edits, [])
        self.assertEqual((hole.lost[0].start, hole.lost[-1].end), (1200, 1599.5))


class RunTests(unittest.TestCase):
    def test_truncated_jsonl_and_invalid_utf8(self):
        data = (b'{"t":0,"e":"session","n":1}\n{"t":1,\n'
                b'{"t":2000,"e":"phrase","text":"Hello"}\n'
                b'{"t":3000,"e":"phrase","text":"\xc3')
        with TemporaryDirectory() as directory:
            path = Path(directory) / "events.jsonl"
            path.write_bytes(data)
            self.assertEqual(read_events(path), [
                {"t": 0, "e": "session", "n": 1}, {"t": 2000, "e": "phrase", "text": "Hello"},
            ])
            path.write_bytes(data.rsplit(b"\n", 1)[0] + b'\n{"t":3000,"e":"partial"')
            self.assertEqual(len(read_events(path)), 2)

    def test_reference_options_cache_and_redo(self):
        segment = SimpleNamespace(start=1, end=2, text=" Hello.",
                                  words=[SimpleNamespace(word=" Hello.", start=1.1, end=1.9)])
        whisper = Mock()
        whisper.transcribe.side_effect = lambda *args, **kwargs: (iter([segment]), None)
        factory = Mock(return_value=whisper)
        with TemporaryDirectory() as directory:
            run = Path(directory)
            with patch.dict(sys.modules, {"faster_whisper": SimpleNamespace(WhisperModel=factory)}):
                first = load_reference(run, "large-v3-turbo", redo=False)
                factory.assert_called_once_with("large-v3-turbo", device="cpu", compute_type="int8",
                                                cpu_threads=8, local_files_only=True)
                whisper.transcribe.assert_called_once_with(str(run / "audio.wav"), language="en",
                                                           word_timestamps=True, vad_filter=True, beam_size=5)
            self.assertEqual(first, [Word(" Hello.", 1.1, 1.9)])
            cache = json.loads((run / "ref-large-v3-turbo.json").read_text(encoding="utf-8"))
            self.assertEqual(cache["segments"], [{"start": 1, "end": 2, "text": " Hello."}])
            with patch.dict(sys.modules, {"faster_whisper": None}):
                self.assertEqual(load_reference(run, "large-v3-turbo", redo=False), first)
            segment.words[0].word = " Goodbye."
            with patch.dict(sys.modules, {"faster_whisper": SimpleNamespace(WhisperModel=factory)}):
                self.assertEqual(load_reference(run, "large-v3-turbo", redo=True), [Word(" Goodbye.", 1.1, 1.9)])
            self.assertEqual(factory.call_count, 2)

    def test_cached_cli_window_and_minute_report(self):
        reference = [
            {"w": "Excluded", "start": 58.5, "end": 59.1},
            {"w": "Hello", "start": 59.2, "end": 59.4},
            {"w": " world.", "start": 59.8, "end": 59.95},
            {"w": "Blue", "start": 60.2, "end": 60.3},
            {"w": " moon.", "start": 60.6, "end": 60.8},
            {"w": "Excluded", "start": 62, "end": 62.5},
        ]
        events = [
            {"t": 58000, "e": "phrase", "text": "Excluded"},
            {"t": 59000, "e": "session", "n": 1},
            {"t": 59500, "e": "partial", "hyps": ["partial text"]},
            {"t": 60000, "e": "phrase", "text": "Hello world."},
            {"t": 61000, "e": "error", "name": "CLIENT"},
            {"t": 61200, "e": "phrase", "text": "Blue soon."},
            {"t": 61500, "e": "other"},
            {"t": 62000, "e": "phrase", "text": "Excluded"},
        ]
        with TemporaryDirectory() as directory:
            run = Path(directory)
            with wave.open(str(run / "audio.wav"), "wb") as audio:
                audio.setparams((1, 2, 16000, 0, "NONE", "not compressed"))
                audio.writeframes(b"\0\0" * 16000 * 63)
            (run / "ref-large-v3-turbo.json").write_text(json.dumps(reference), encoding="utf-8")
            (run / "events.jsonl").write_text("\n".join(map(json.dumps, events)), encoding="utf-8")
            output = io.StringIO()
            with (patch.dict(sys.modules, {"faster_whisper": None}), contextlib.redirect_stdout(output),
                  patch.object(sys, "argv", ["compare.py", directory, "--from", "59", "--to", "62"])):
                main()
            report = (run / "report.md").read_text(encoding="utf-8")
        self.assertIn("WER 25.0%", output.getvalue())
        self.assertIn("median 0.60 s, p90 0.84 s", report)
        self.assertIn("| 00:00–01:00 | 2 | 0 | 0 | 0 | 0.0% |", report)
        self.assertIn("| 01:00–02:00 | 2 | 1 | 0 | 0 | 50.0% |", report)
        self.assertIn("| 00:00–01:00 | Hello world. |  |", report)
        self.assertIn("| 01:00–02:00 | Blue moon. | Hello world. Blue soon. |", report)
        self.assertIn("- moon → soon: 1", report)
        self.assertIn("- CLIENT: 1", report)
        self.assertIn("partial (1)", report)
        self.assertIn("other (1)", report)
        self.assertNotIn("partial text", report)
        self.assertNotIn("Excluded", report)

    def test_report_lists_holes_and_repeats(self):
        ref = timed_words("one two three four alpha bravo charlie delta echo foxtrot")
        events = [
            {"t": 0, "e": "session", "n": 1},
            {"t": 10000, "e": "phrase", "text": "alpha bravo charlie delta echo foxtrot"},
            {"t": 15000, "e": "phrase", "text": "echo echo echo echo"},
        ]
        summary, report = compare(ref, events, 16, "tiny")
        self.assertIn("WER 80.0%", summary)
        self.assertIn("Holes: 1, words lost in them: 4.", summary)
        self.assertIn("00:00–00:03, words lost: 4. one two three four. Nearby: session 1 (00:00)", report)
        self.assertIn("00:15–00:15, words inserted: 4. echo echo echo echo", report)


if __name__ == "__main__":
    unittest.main()
