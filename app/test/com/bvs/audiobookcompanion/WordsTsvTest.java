package com.bvs.audiobookcompanion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static java.nio.charset.StandardCharsets.UTF_8;

final class WordsTsvTest {
    private static final String HEADER = "word\tipa\ttranslation\texample\tsource\tadded\tstatus\n";
    private static final LocalDate DATE = LocalDate.of(2026, 12, 12);

    public static void main(String[] args) throws IOException {
        Path directory = Files.createTempDirectory("words-tsv-test");
        Path file = directory.resolve("words.tsv");
        try {
            WordsTsv words = new WordsTsv(file.toFile());
            check(!words.contains("Word") && Files.notExists(file), "lookup on a missing file");
            check(words.add(new Card("Fox\tTrot", "/fɒks/", "лиса\r\nтанцует", "line\nnext\rlast", "\"Book\""), DATE),
                    "first word is added");
            String first = "Fox Trot\t/fɒks/\tлиса танцует\tline next last\t\"Book\"\t2026-12-12\tnew\n";
            check(Files.readString(file, UTF_8).equals(HEADER + first), "UTF-8, header and cleaned fields");
            check(!words.contains("word"), "the header is not a word");
            words = new WordsTsv(file.toFile());
            check(words.contains("FOX TROT") && words.contains("fox\ttrot"), "case-insensitive cleaned lookup");
            check(!words.add(new Card("fox trot", "", "дубль", "", ""), DATE), "duplicate is rejected");
            check(Files.readString(file, UTF_8).equals(HEADER + first), "duplicate leaves the file intact");

            Files.writeString(file, HEADER + first.stripTrailing(), UTF_8);
            check(words.contains("fox trot"), "complete last row without a line break is recognized");
            Card torn = new Card("Torn", "", "обрыв", "", "");
            Files.writeString(file, HEADER + first + "Torn\tpartial", UTF_8);
            check(words.add(torn, DATE), "an incomplete row does not block retrying the same word");
            check(Files.readString(file, UTF_8).equals(HEADER + first
                    + "Torn\tpartial\nTorn\t\tобрыв\t\t\t2026-12-12\tnew\n"), "torn line and empty fields");
            check(words.contains("torn"), "appended row is searchable");
        } finally {
            Files.deleteIfExists(file);
            Files.delete(directory);
        }
        System.out.println("WordsTsvTest: OK");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
