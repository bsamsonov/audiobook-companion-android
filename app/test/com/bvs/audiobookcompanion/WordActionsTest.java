package com.bvs.audiobookcompanion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import static java.nio.file.StandardOpenOption.APPEND;

final class WordActionsTest {
    public static void main(String[] args) throws IOException {
        eq(R.string.to_anki, WordActions.saveLabel(true, false));
        eq(R.string.to_file, WordActions.saveLabel(true, true));
        eq(R.string.to_file, WordActions.saveLabel(false, false));
        eq(R.string.to_file, WordActions.saveLabel(false, true));
        transfer();
        System.out.println("WordActionsTest: OK");
    }

    private static void transfer() throws IOException {
        Path directory = Files.createTempDirectory("word-actions-test");
        Path file = directory.resolve("words.tsv");
        try {
            WordsTsv words = new WordsTsv(file.toFile());
            eq(new WordActions.Counts(0, 0, 0, false), WordActions.transfer(words.read(), card -> {
                throw new AssertionError("Missing file produced a card");
            }));
            LocalDate date = LocalDate.of(2026, 12, 12);
            words.add(new Card("fox", "/fɒks/", "лиса", "A red fox", "Book"), date);
            words.add(new Card("hare", "", "заяц", "", ""), date);
            words.add(new Card("unknown", "", "  ", "", ""), date);
            words.add(new Card("error", "", "ошибка", "", ""), date);
            words.add(new Card("after", "", "после", "", ""), date);
            Files.writeString(file, "torn\trow\n", APPEND);
            WordsTsv.Rows rows = words.read();
            Set<String> existing = new HashSet<>(Set.of("hare"));
            List<String> attempts = new ArrayList<>();
            Function<Card, AnkiDroid.Result> add = card -> {
                attempts.add(card.word);
                if (card.word.equals("fox")) {
                    eq(List.of("/fɒks/", "лиса", "A red fox", "Book"),
                            List.of(card.ipa, card.translation, card.example, card.source));
                }
                if (card.word.equals("error")) return AnkiDroid.Result.FAILED;
                return existing.add(card.word) ? AnkiDroid.Result.ADDED : AnkiDroid.Result.DUPLICATE;
            };
            eq(new WordActions.Counts(1, 1, 2, true), WordActions.transfer(rows, add));
            eq(List.of("fox", "hare", "error"), attempts);
            eq(new WordActions.Counts(0, 2, 2, true), WordActions.transfer(words.read(), add));
            eq(new WordActions.Counts(0, 4, 2, false), WordActions.transfer(words.read(), card -> AnkiDroid.Result.DUPLICATE));
        } finally {
            Files.deleteIfExists(file);
            Files.delete(directory);
        }
    }

    private static void eq(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("expected <" + expected + ">, got <" + actual + ">");
    }
}
