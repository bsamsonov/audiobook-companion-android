package com.bvs.audiobookcompanion;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static com.bvs.audiobookcompanion.BooksTest.eq;

final class ChaptersTest {
    private static final TocEntry PREFACE = new TocEntry("Preface", 1, 0);
    private static final TocEntry PART = new TocEntry("Part", 1, 5);
    private static final TocEntry ONE = new TocEntry("One", 2, 6);
    private static final TocEntry TWO = new TocEntry("Two", 2, 20);
    private static final TocEntry NOTES = new TocEntry("Notes", 1, 30);
    private static final TocEntry AFTER = new TocEntry("After", 1, 40);
    private static final List<TocEntry> TOC = List.of(PREFACE, PART, ONE, TWO, NOTES, AFTER);

    public static void main(String[] args) throws IOException {
        // The preface, the part heading, the heading of chapter two and the notes are not read aloud.
        SyncMap map = map("#audio\ta.mp3\t3600000", "#audio\tb.mp3\t60000",
                "0\t65000\t6\t0", "0\t70000\t6\t8", "0\t900000\t21\t3", "1\t5000\t40\t0");
        eq(null, start(map, PREFACE));
        eq("[0, 65000]", start(map, PART));   // the part leads to its first chapter
        eq("[0, 65000]", start(map, ONE));
        eq("[0, 900000]", start(map, TWO));
        eq(null, start(map, NOTES));
        eq("[1, 5000]", start(map, AFTER));
        eq(null, start(map, new TocEntry("Past the last word", 1, 41)));

        eq("", Chapters.startClock(map, TOC, PREFACE));
        eq("1:05", Chapters.startClock(map, TOC, ONE));
        eq("15:00", Chapters.startClock(map, TOC, TWO));
        eq("1:00:05", Chapters.startClock(map, TOC, AFTER));   // counted from the start of the book
        eq("", Chapters.startClock(null, TOC, ONE));

        // Without the length of the first file the place of the second one in the book is not known.
        SyncMap unknown = map("#audio\ta.mp3", "#audio\tb.mp3\t60000", "0\t65000\t6\t0", "1\t5000\t40\t0");
        eq("1:05", Chapters.startClock(unknown, TOC, ONE));
        eq("", Chapters.startClock(unknown, TOC, AFTER));

        // Two entries on one block: the next one does not cut the first one off.
        TocEntry title = new TocEntry("Title", 1, 6), sub = new TocEntry("Subtitle", 1, 6);
        eq("[0, 65000]", Arrays.toString(Chapters.timeOf(map, List.of(title, sub, TWO), title)));
        // A contents out of the text order: the preface ends at the part, not at the notes listed right after it.
        eq("null", Arrays.toString(Chapters.timeOf(map, List.of(PREFACE, NOTES, PART, ONE), PREFACE)));
        System.out.println("ChaptersTest: ok");
    }

    private static String start(SyncMap map, TocEntry chapter) {
        long[] at = Chapters.timeOf(map, TOC, chapter);
        return at == null ? null : Arrays.toString(at);
    }

    private static SyncMap map(String... lines) throws IOException {
        return SyncMap.read(new ByteArrayInputStream(String.join("\n", lines).getBytes(StandardCharsets.UTF_8)));
    }
}
