# Offline English–Russian dictionary

Audiobook Companion looks up tapped words and selected phrases in a dictionary shipped with the APK.
A tap on a word in the feed of recognized text, or in the text of the book in Read Along, opens the same translation card in the
lower half of the screen. The card shows Russian translations, English glosses and part-of-speech labels when available.
Selected senses can be saved to AnkiDroid with the matched headword and the sentence from the book.

## Source and build

The dictionary comes from WikDict en–ru, derived from Wiktionary via DBnary.
The data is licensed under Creative Commons Attribution–ShareAlike 4.0 (CC BY-SA 4.0).
The APK includes an attribution notice that identifies the TSV conversion as a modification. [Dictionary notice](../app/notices/NOTICE.txt)

The dictionary is not in this repository: `dict/` and `app/assets/dict.tsv` are ignored by git.

1. The download script defaults to WikDict's `2_2026-06` SQLite release. Set `DICT_URL` to use a different URL.
   The script downloads to `dict/en-ru.sqlite3.part`, checks that `translation` and `simple_translation`
   both contain rows, and then renames the validated file to `dict/en-ru.sqlite3`. [get_dict.sh](../tools/get_dict.sh)
2. The APK build generates `app/assets/dict.tsv` if it is missing or if the database or converter is newer.
   It invokes the download script only if regeneration is needed and the SQLite file is missing.
   `aapt2 link` packages the dictionary and notice through `-A assets -A notices`. [build.sh](../app/build.sh)

## TSV format

The converter opens SQLite read-only. It takes detailed senses from `translation` and uses
`simple_translation` for spellings absent from the detailed table. The SQL ranks rows by
`ORDER BY score DESC, importance DESC, source, seq`. [build_dict.py](../tools/build_dict.py)

Each UTF-8 line contains five tab-separated fields, with no header.

```text
lookup_key<TAB>display_headword<TAB>part_of_speech<TAB>gloss<TAB>translations
```

- The key lowercases the headword and maps four apostrophe variants to ASCII `'`.
  The display headword keeps its capitalization and apostrophe spelling.
- The converter groups rows by display headword, part of speech, and sense identity.
  It deduplicates translations within a sense and joins them with `, `. It replaces embedded
  line breaks and tabs with spaces, unwraps Wiktionary links in translations, and removes combining acute accents from them.
- The output is sorted by the UTF-8 bytes of the lookup key. Equal keys are contiguous and can
  contain distinct display headwords. Part-of-speech and sense groups retain their insertion order
  from the ranked input. The converter writes a `.part` file before replacing the TSV. [build_dict.py](../tools/build_dict.py)

## From tap to card

The app copies the APK asset into its private no-backup directory when the copy is missing or the package
update timestamp changes. The copy starts when an activity opens, ahead of the first tap. The card reuses one `WordDict`
instance and runs lookups on a background worker. [WordCard.java](../app/src/com/bvs/audiobookcompanion/WordCard.java)

`WordDict` maps the file with `FileChannel.MapMode.READ_ONLY`. For each candidate key, `lowerBound(wanted)`
binary-searches line starts using unsigned UTF-8 bytes. The reader scans and decodes the matching rows,
then groups their senses by display headword. [WordDict.java](../app/src/com/bvs/audiobookcompanion/WordDict.java)

A tap on a word in the text checks nearby three- and two-word expressions (up to two words before and two after the tapped one)
before looking up the word itself. A selection supplies the whole phrase. Both paths also try base forms of the first word,
so `gave up` can match `give up`. In Read Along the word comes from the text of the book, in the feed from the recognized
text, and the sentence saved with the card is the one around it. [Words.java](../app/src/com/bvs/audiobookcompanion/Words.java)

The card keeps the first result for each display headword, preselects the first sense, and lets
the reader choose multiple senses of one headword before saving. The tapped word stays marked in the text above the card.
[WordCard.java](../app/src/com/bvs/audiobookcompanion/WordCard.java)

## Lemmatization and sense ordering

`Lemmatizer.normalize` lowercases with `Locale.ROOT`, standardizes apostrophes, and strips surrounding
punctuation while retaining an unquoted plural possessive apostrophe. Candidate generation starts
with `Kind.EXACT` and then adds ordered, unique alternatives. [Lemmatizer.java](../app/src/com/bvs/audiobookcompanion/Lemmatizer.java)

- Possessives and clitics can expose a base, as in `dogs'` → `dogs` → `dog` or `didn't` → `did` → `do`.
- Regular rules cover plurals, past and `-ing` forms, comparatives, superlatives, and adverbs.
  They can restore a silent `e`, undo consonant doubling, or change `i` back to `y`.
- A built-in irregular table covers verbs, nouns, and other forms. It maps `flew` to `fly` and
  `feet` to `foot`, and preserves multiple possible bases such as `good` and `well` for `better`.
- Additional rules cover short past forms such as `owed` → `owe`, compound plurals such as
  `gentlemen` → `gentleman`, adverbs such as `tolerably` → `tolerable`, and spelling variants
  such as `organised` → `organize` and `parlour` → `parlor`. [Lemmatizer.java](../app/src/com/bvs/audiobookcompanion/Lemmatizer.java)

The strict lookup pass filters derived senses by candidate type where a specific rule applies.
For example, `case PLURAL` allows nouns, verbs, and numerals, `-ed` and `-ing` candidates allow verbs
and adjectives, and comparative and superlative candidates allow adjectives and adverbs.
Exact and ordinary clitic matches bypass these checks. The reader also corrects a few known
source tags, such as noun-tagged verb senses of `lead`. [WordDict.java](../app/src/com/bvs/audiobookcompanion/WordDict.java)

An empty strict result triggers a strict `un-` lookup for eligible single words, followed by a
relaxed lookup and then a relaxed `un-` lookup if still empty. The relaxed pass can return a noun
such as `seat` for `seated`. A final unrestricted pass can recover an untagged acronym such as
`UFO` for `ufos`. A generated `un-` entry keeps the queried headword and marks the gloss and translations
as negative: the gloss starts with `not:` and the translations with the Russian word for "not". [WordDict.java](../app/src/com/bvs/audiobookcompanion/WordDict.java)

Past and participial matches can move verb senses to the top of a headword's results.
The `BASE_FIRST` list also promotes the derived headword for selected spellings, so `found`
can show `find` before `found` and `saw` can show `see` before `saw`. [WordDict.java](../app/src/com/bvs/audiobookcompanion/WordDict.java)

## Coverage and limits

The generated snapshot has 126,267 sense rows, 96,101 display headwords, and 95,219 distinct
lookup keys, including 27,924 multiword keys. It occupies about 10 MB.

On a 15-minute excerpt of a novel, 98.5 % of 860 words were found in the dictionary ([design.md](design.md#dictionary)).
That is one excerpt, counted by occurrences. It says nothing about whether the first sense shown is the right one in
the sentence, or about phrases chosen by hand.

The tests cover explicit base forms and sample dictionary rows for forms such as `owed`, `gentlemen`, `tolerably` and
`organised`, UTF-8 lookup, result ordering, part-of-speech filtering, and fallback behavior.
[LemmatizerTest.java](../app/test/com/bvs/audiobookcompanion/LemmatizerTest.java), [WordDictTest.java](../app/test/com/bvs/audiobookcompanion/WordDictTest.java), [WordsTest.java](../app/test/com/bvs/audiobookcompanion/WordsTest.java)

- The dictionary is English → Russian only. For a book in another language a tap on a word does nothing, and the text is shown without translation.
  In the feed the language is the one chosen in the settings (the recognition model). In Read Along it is the language the book file declares;
  a plain text file declares none, so it counts as English unless it contains Cyrillic letters.
- Coverage depends on the bundled entries and the forms the rules can generate. A fallback may return
  a related sense with a different part of speech, and the card leaves sense selection to the reader.
- Phrase lookup depends on stored expressions. For free-form translation, a separate button can pass
  the sentence or selection to Google Translate if installed, or open its website otherwise. [WordCard.java](../app/src/com/bvs/audiobookcompanion/WordCard.java)
- Recognition mistakes reach the lookup: a misheard word is looked up as heard. Names and rare words are the likeliest to be wrong
  (see "Recognition quality" in the [README](../README.md)).

## Alternatives considered

| Alternative | Why it was left out of the bundled dictionary |
| --- | --- |
| FreeDict eng–rus | Repackages the same WikDict data with fewer entries. |
| Direct DBnary or Kaikki extracts | Overlap with the Wiktionary source. Kaikki adds large dump files and conversion work. |
| Commercial or redistribution-restricted dictionaries | Their terms restrict redistribution in a public release. |
| ML Kit or Bergamot | Address free-form translation. Model size and Android integration added substantial overhead. |
| Online translation APIs | Require connectivity and send text to a remote service; the app has no `INTERNET` permission. |
