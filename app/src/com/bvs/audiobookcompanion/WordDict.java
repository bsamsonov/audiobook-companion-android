package com.bvs.audiobookcompanion;

import com.bvs.audiobookcompanion.Lemmatizer.Candidate;
import com.bvs.audiobookcompanion.Lemmatizer.Kind;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class WordDict {
    static final class Sense {
        final String pos;
        final String gloss;
        final String translations;

        Sense(String pos, String gloss, String translations) {
            this.pos = pos;
            this.gloss = gloss;
            this.translations = translations;
        }
    }

    /** One headword with all its senses. */
    static final class Entry {
        final String headword;
        final List<Sense> senses;

        Entry(String headword, List<Sense> senses) {
            this.headword = headword;
            this.senses = List.of(senses.toArray(new Sense[0]));
        }
    }

    /** Verb forms which a story uses far more often than the word of the same spelling (found: to establish). */
    private static final Set<String> BASE_FIRST = Set.of("bore", "fell", "felt", "found", "going", "lay", "rose", "saw", "spoke",
            "stole", "wove");

    private final ByteBuffer data;

    /** The file is mapped, not read: a card makes dozens of searches, and 10 MB do not belong on the heap. */
    WordDict(File tsv) throws IOException {
        try (FileChannel channel = FileChannel.open(tsv.toPath(), StandardOpenOption.READ)) {
            data = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size());
        }
    }

    /**
     * The word as written first, then its base forms; a form of a verb brings the verb senses to the front.
     * A single word with un- which is not in the dictionary is made of the one without it, every translation negated.
     */
    List<Entry> lookup(String word) throws IOException {
        String normalized = Lemmatizer.normalize(word);
        List<Entry> entries = candidates(normalized, true);
        boolean single = normalized.indexOf(' ') < 0;
        if (entries.isEmpty() && single) entries = negated(normalized, true);
        // WikDict often lacks the verb or the adjective: seated finds only the noun seat, regarded only the noun regard.
        // A stem of another part of speech is still better than nothing, and the word itself is not in the dictionary.
        if (entries.isEmpty()) entries = candidates(normalized, false);
        if (entries.isEmpty() && single) entries = negated(normalized, false);
        // Last: an untagged capitalized stem, the only one an acronym plural has (TVs: TV).
        if (entries.isEmpty()) entries = candidates(normalized, null);
        return entries;
    }

    /**
     * {@code strict}: a stem keeps only the senses of a part of speech its form can come from; false: any part of speech but
     * untagged capitalized headwords; null: anything.
     */
    private List<Entry> candidates(String normalized, Boolean strict) throws IOException {
        List<Entry> entries = new ArrayList<>();
        for (Candidate candidate : Lemmatizer.inflectionCandidates(normalized)) {
            addEntries(candidate.key(), candidate.kind(), strict, Lemmatizer.isVerbForm(normalized, candidate.key()), entries);
        }
        if (BASE_FIRST.contains(normalized) && entries.size() > 1) {
            entries.sort(Comparator.comparing(e -> e.headword.equalsIgnoreCase(normalized)));
        }
        return entries;
    }

    /** One entry under the word as written: there is no "unfly" for unflown. */
    private List<Entry> negated(String word, boolean strict) throws IOException {
        if (!word.startsWith("un") || word.length() <= 3) return List.of();
        String base = word.substring(2);
        List<Sense> senses = new ArrayList<>();
        for (Candidate candidate : Lemmatizer.inflectionCandidates(base)) {
            List<Entry> positive = new ArrayList<>();
            Kind kind = candidate.kind() == Kind.EXACT ? Kind.NEGATED : candidate.kind();
            addEntries(candidate.key(), kind, strict, false, positive);
            boolean participle = Lemmatizer.isVerbForm(base, candidate.key());
            positive.stream().flatMap(e -> e.senses.stream())
                    .sorted(Comparator.comparing(s -> !participle || s.pos.equals("adjective") ? 0 : s.pos.equals("verb") ? 1 : 2))
                    .forEach(s -> senses.add(new Sense(s.pos, s.gloss.isEmpty() ? "" : "not: " + s.gloss, "\u043d\u0435: " + s.translations)));
        }
        return senses.isEmpty() ? List.of() : List.of(new Entry(word, senses));
    }

    private void addEntries(String key, Kind kind, Boolean strict, boolean verbsFirst, List<Entry> entries) throws IOException {
        byte[] wanted = key.getBytes(StandardCharsets.UTF_8);
        Map<String, List<Sense>> byHeadword = new LinkedHashMap<>();
        for (int start = lowerBound(wanted); start < data.limit() && compareKey(start, wanted) == 0; ) {
            int end = lineEnd(start);
            byte[] line = new byte[end - start];
            for (int i = 0; i < line.length; i++) line[i] = data.get(start + i);
            String[] fields = new String(line, StandardCharsets.UTF_8).split("\t", 5);
            if (fields.length != 5) throw new IOException("Invalid dictionary row for " + key);
            String pos = correctedPos(key, fields[2], fields[3]);
            if (compatible(kind, pos, !fields[1].toLowerCase(Locale.ROOT).equals(fields[1]), strict)) {
                byHeadword.computeIfAbsent(fields[1], unused -> new ArrayList<>())
                        .add(new Sense(pos, fields[3], fields[4]));
            }
            start = end + 1;
        }
        byHeadword.forEach((headword, senses) -> {
            if (verbsFirst) senses.sort(Comparator.comparing(s -> !s.pos.equals("verb")));   // stable
            entries.add(new Entry(headword, senses));
        });
    }

    /**
     * {@code capitalized}: the headword has capitals, as names, languages and acronyms do. {@code strict}: false for the
     * fallback, which takes a stem of any part of speech.
     */
    private static boolean compatible(Kind kind, String pos, boolean capitalized, Boolean strict) {
        // The word itself and its forms with a clitic (elizabeth's, daisy'll): names included.
        if (kind == Kind.EXACT || kind == Kind.APOSTROPHE) return true;
        // A name is no stem of a common word (seated is not Seat), not even in the last fallback.
        if (pos.equals("proper_noun")) return false;
        if (strict == null) return true;
        // An untagged Sally or Slope is a name or a slur, not the stem of sallied or sloped: not even in the fallback.
        if (pos.isEmpty()) return !capitalized;
        if (!strict) return true;
        return switch (kind) {
            case PLURAL -> pos.equals("noun") || pos.equals("verb") || pos.equals("numeral");
            case PAST, PROGRESSIVE, PARTICIPLE_ADVERB -> pos.equals("verb") || pos.equals("adjective");
            case COMPARATIVE, SUPERLATIVE -> pos.equals("adjective") || pos.equals("adverb");
            case ADVERB -> pos.equals("adjective");
            case MAN_PLURAL, NOUN_SPELLING -> pos.equals("noun");
            case OUR_SPELLING -> pos.equals("noun") || pos.equals("verb");
            case VERB_SPELLING -> pos.equals("verb");
            case ADVERB_SPELLING -> pos.equals("adverb") || pos.equals("preposition");
            case FORWARDS -> pos.equals("adverb") || pos.equals("noun") || pos.equals("verb");
            case TOE_ADJECTIVE -> pos.equals("verb") || pos.equals("adjective") || pos.equals("noun");
            default -> true;
        };
    }

    /** Disambiguate a few demonstrably mistagged WikDict senses for derived forms. */
    private static String correctedPos(String key, String pos, String gloss) {
        // WikDict tags every sense of lead as a noun; the guiding ones are verbs (led), "to cover with lead" is leaded.
        if (key.equals("lead") && pos.equals("noun") && !gloss.contains("with lead") && (gloss.isEmpty()
                || gloss.startsWith("to ") || gloss.startsWith("intransitive:") || gloss.startsWith("draw or direct")
                || gloss.startsWith("go or be in advance") || gloss.startsWith("guide or conduct"))) {
            return "verb";
        }
        if (pos.equals("noun") && (key.equals("work") || key.equals("race"))
                && (gloss.startsWith("to ") || gloss.startsWith("transitive:") || gloss.startsWith("intransitive:"))) {
            return "verb";
        }
        if (key.equals("slender") && pos.equals("verb") && gloss.equals("thin")
                || key.equals("vile") && pos.equals("noun") && gloss.equals("morally low")) return "adjective";
        return pos;
    }

    /** Start of the first line whose key is not less than {@code key}, or the end of the file. */
    private int lowerBound(byte[] key) throws IOException {
        int low = 0;
        int high = data.limit();
        while (low < high) {
            int start = low + (high - low) / 2;
            while (start > low && data.get(start - 1) != '\n') start--;
            if (compareKey(start, key) < 0) low = Math.min(lineEnd(start) + 1, high);
            else high = start;
        }
        return low;
    }

    /** The key of the line at {@code start} against {@code key}, as unsigned bytes: the order of the file. */
    private int compareKey(int start, byte[] key) throws IOException {
        for (int i = 0; ; i++) {
            if (start + i >= data.limit() || data.get(start + i) == '\n') throw new IOException("Invalid dictionary row");
            byte b = data.get(start + i);
            if (b == '\t') return i == key.length ? 0 : -1;
            if (i == key.length) return 1;
            if (b != key[i]) return Byte.toUnsignedInt(b) - Byte.toUnsignedInt(key[i]);
        }
    }

    private int lineEnd(int start) {
        int end = start;
        while (end < data.limit() && data.get(end) != '\n') end++;
        return end;
    }
}
