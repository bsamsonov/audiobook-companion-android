package com.bvs.audiobookcompanion;

import java.util.function.Function;

final class WordActions {
    private WordActions() {}

    static int saveLabel(boolean ankiAvailable, boolean fileOnly) {
        return ankiAvailable && !fileOnly ? R.string.to_anki : R.string.to_file;
    }

    /** {@code stopped}: AnkiDroid refused a word (gone, no access, provider error), so the rest was not tried. */
    record Counts(int added, int duplicates, int skipped, boolean stopped) {}

    static Counts transfer(WordsTsv.Rows rows, Function<Card, AnkiDroid.Result> add) {
        int added = 0, duplicates = 0, skipped = rows.malformed();
        for (Card card : rows.cards()) {
            if (Whitespace.isBlank(card.word) || Whitespace.isBlank(card.translation)) {
                skipped++;
                continue;
            }
            switch (add.apply(card)) {
                case ADDED -> added++;
                case DUPLICATE -> duplicates++;
                default -> {
                    // Not a problem of this word: the next ones would fail the same way, each after a retry pause.
                    return new Counts(added, duplicates, skipped, true);
                }
            }
        }
        return new Counts(added, duplicates, skipped, false);
    }
}
