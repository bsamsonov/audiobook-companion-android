package com.bvs.audiobookcompanion;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.time.LocalDate;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Saved words, one line per word: a word that is already there is not written again. */
final class WordsTsv {
    private static final String HEADER = "word\tipa\ttranslation\texample\tsource\tadded\tstatus";
    private final File file;

    WordsTsv(File file) {
        this.file = file;
    }

    /** Appends a line with status new and adds the header to an empty file. */
    synchronized boolean add(Card card, LocalDate added) throws IOException {
        if (contains(card.word)) return false;
        String row = String.join("\t", clean(card.word), clean(card.ipa), clean(card.translation),
                clean(card.example), clean(card.source), added.toString(), "new") + "\n";
        try (RandomAccessFile out = new RandomAccessFile(file, "rw")) {
            long length = out.length();
            String prefix = HEADER + "\n";
            if (length > 0) {
                out.seek(length - 1);
                prefix = out.read() == '\n' ? "" : "\n";
            }
            out.write((prefix + row).getBytes(UTF_8));
        }
        return true;
    }

    synchronized boolean contains(String word) throws IOException {
        String key = clean(word);
        try (BufferedReader in = new BufferedReader(new InputStreamReader(Files.newInputStream(file.toPath()), UTF_8))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (HEADER.equals(line)) continue;
                String[] columns = line.split("\t", -1);
                if (columns.length == 7 && key.equalsIgnoreCase(columns[0])) return true;
            }
        } catch (NoSuchFileException e) {
            return false;
        }
        return false;
    }

    private static String clean(String value) {
        return value == null ? "" : value.replaceAll("\\t|\\R", " ");
    }
}
