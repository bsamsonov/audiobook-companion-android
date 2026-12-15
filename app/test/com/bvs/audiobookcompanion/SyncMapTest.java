package com.bvs.audiobookcompanion;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static com.bvs.audiobookcompanion.BooksTest.eq;

final class SyncMapTest {
    private static final String MAP = String.join("\n",
            "#sync 1",
            "#book\tA Study\t9",
            "#audio\tch1.mp3\t10000",
            "#audio\tch2.mp3\t20000",
            "0\t500\t0\t0",
            "0\t900\t0\t6",
            "garbage",
            "0\t1\t2",               // too short
            "0\tx\t0\t9",            // not a number
            "0\t700\t1\t0",          // goes back in time: skipped
            "0\t2000\t1\t0",
            "1\t100\t1\t7",
            "1\t4000\t3\t2",
            "5\t9000\t4\t0",         // no such file: skipped
            "1\t5000\t2147483648\t0",  // a block that does not fit an int: skipped
            "1\t6000\t4\t2147483648",  // the same for the offset
            "");

    public static void main(String[] args) throws IOException {
        SyncMap map = SyncMap.read(new ByteArrayInputStream(MAP.getBytes(StandardCharsets.UTF_8)));
        eq("A Study", map.title);
        eq(List.of("ch1.mp3", "ch2.mp3"), map.names);
        eq(10000L, map.duration(0));
        eq(20000L, map.duration(1));
        eq(0L, map.duration(2));
        eq(5, map.size());

        // Before the first word, on it, between words, after the last one.
        eq(null, map.at(0, 0));
        eq(null, map.at(0, 499));
        eq(new Position(0, 0), map.at(0, 500));
        eq(new Position(0, 0), map.at(0, 899));
        eq(new Position(0, 6), map.at(0, 900));
        eq(new Position(0, 6), map.at(0, 1999));
        eq(new Position(1, 0), map.at(0, 2000));
        eq(new Position(1, 0), map.at(0, 999_999));   // the end of a file: its last word still
        // The next file: its first word comes only when it is reached.
        eq(new Position(1, 0), map.at(1, 99));
        eq(new Position(1, 7), map.at(1, 100));
        eq(new Position(3, 2), map.at(1, 123_456));
        eq(null, SyncMap.read(new ByteArrayInputStream("#sync 1\n".getBytes(StandardCharsets.UTF_8))).at(0, 5));

        // Position to time: the first word at or after it.
        eq(500L, map.timeOf(new Position(0, 0))[1]);
        eq(900L, map.timeOf(new Position(0, 1))[1]);       // between words: the next one
        eq(900L, map.timeOf(new Position(0, 6))[1]);
        eq(2000L, map.timeOf(new Position(0, 7))[1]);      // in the next block
        eq(2000L, map.timeOf(new Position(1, 0))[1]);
        long[] second = map.timeOf(new Position(1, 5));
        eq(1L, second[0]);
        eq(100L, second[1]);
        eq(4000L, map.timeOf(new Position(2, 0))[1]);
        eq(4000L, map.timeOf(new Position(3, 2))[1]);
        eq(null, map.timeOf(new Position(3, 3)));
        eq(null, map.timeOf(new Position(9, 0)));
        eq(0L, map.timeOf(new Position(0, 0))[0]);
        System.out.println("SyncMapTest: ok");
    }
}
