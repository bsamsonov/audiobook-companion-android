package com.bvs.audiobookcompanion;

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
            this.senses = List.copyOf(senses);
        }
    }

    /** Verb forms which a story uses far more often than the word of the same spelling (found: to establish). */
    private static final Set<String> BASE_FIRST = Set.of("bore", "fell", "felt", "found", "lay", "rose", "saw", "spoke",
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
        List<Entry> entries = new ArrayList<>();
        for (String key : Lemmatizer.inflections(normalized)) addEntries(key, Lemmatizer.isVerbForm(normalized, key), entries);
        if (BASE_FIRST.contains(normalized) && entries.size() > 1) {
            entries.sort(Comparator.comparing(e -> e.headword.equalsIgnoreCase(normalized)));
        }
        return entries.isEmpty() && normalized.indexOf(' ') < 0 ? negated(normalized) : entries;
    }

    /** One entry under the word as written: there is no "unfly" for unflown. */
    private List<Entry> negated(String word) throws IOException {
        List<Sense> senses = new ArrayList<>();
        for (String key : Lemmatizer.withoutUn(word)) {
            List<Entry> positive = new ArrayList<>();
            addEntries(key, false, positive);
            boolean participle = Lemmatizer.isVerbForm(word.substring(2), key);
            positive.stream().flatMap(e -> e.senses.stream())
                    .sorted(Comparator.comparing(s -> !participle || s.pos.equals("adjective") ? 0 : s.pos.equals("verb") ? 1 : 2))
                    .forEach(s -> senses.add(new Sense(s.pos, s.gloss.isEmpty() ? "" : "not: " + s.gloss, "не: " + s.translations)));
        }
        return senses.isEmpty() ? List.of() : List.of(new Entry(word, senses));
    }

    private void addEntries(String key, boolean verbsFirst, List<Entry> entries) throws IOException {
        byte[] wanted = key.getBytes(StandardCharsets.UTF_8);
        Map<String, List<Sense>> byHeadword = new LinkedHashMap<>();
        for (int start = lowerBound(wanted); start < data.limit() && compareKey(start, wanted) == 0; ) {
            int end = lineEnd(start);
            byte[] line = new byte[end - start];
            for (int i = 0; i < line.length; i++) line[i] = data.get(start + i);
            String[] fields = new String(line, StandardCharsets.UTF_8).split("\t", 5);
            if (fields.length != 5) throw new IOException("Invalid dictionary row for " + key);
            byHeadword.computeIfAbsent(fields[1], unused -> new ArrayList<>())
                    .add(new Sense(fields[2], fields[3], fields[4]));
            start = end + 1;
        }
        byHeadword.forEach((headword, senses) -> {
            if (verbsFirst) senses.sort(Comparator.comparing(s -> !s.pos.equals("verb")));   // stable
            entries.add(new Entry(headword, senses));
        });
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
