package com.bvs.audiobookcompanion;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Which word of the book is heard at which moment of which audio file (written by tools/align_book.py).
 * Lines: {@code #sync 1}, {@code #book title words}, {@code #audio name duration_ms} (in playing order), then
 * {@code file \t ms \t block \t offset} per word, increasing in both (file, ms) and (block, offset). Broken lines are skipped.
 */
final class SyncMap {
    final String title;
    final List<String> names;
    private final long[] durations;
    private final int[] files, blocks, offsets;
    private final long[] times;
    private final int size;

    private SyncMap(String title, List<String> names, long[] durations, int[] files, long[] times, int[] blocks, int[] offsets, int size) {
        this.title = title;
        this.names = names;
        this.durations = durations;
        this.files = files;
        this.times = times;
        this.blocks = blocks;
        this.offsets = offsets;
        this.size = size;
    }

    static SyncMap read(InputStream in) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
        String title = "";
        List<String> names = new ArrayList<>();
        List<Long> lengths = new ArrayList<>();
        int[] files = new int[1024], blocks = new int[1024], offsets = new int[1024];
        long[] times = new long[1024];
        int n = 0;
        int lastFile = -1, lastBlock = -1, lastOffset = -1;
        long lastTime = -1;
        for (String line; (line = reader.readLine()) != null;) {
            if (line.startsWith("#")) {
                String[] p = line.split("\t");
                if (line.startsWith("#book") && p.length > 1) title = p[1];
                else if (line.startsWith("#audio") && p.length > 1) {
                    names.add(p[1]);
                    lengths.add(p.length > 2 ? number(p[2]) : 0);
                }
                continue;
            }
            String[] p = line.split("\t");
            if (p.length < 4) continue;
            long file = number(p[0]), ms = number(p[1]), block = number(p[2]), offset = number(p[3]);
            if (file < 0 || ms < 0 || block < 0 || offset < 0 || !names.isEmpty() && file >= names.size()) continue;
            // They are narrowed to int below: a number that does not fit would wrap to a negative one
            if (file > Integer.MAX_VALUE || block > Integer.MAX_VALUE || offset > Integer.MAX_VALUE) continue;
            // Words go forward in both: what does not is a misread line.
            if (file < lastFile || file == lastFile && ms < lastTime) continue;
            if (block < lastBlock || block == lastBlock && offset < lastOffset) continue;
            if (n == files.length) {
                int capacity = n * 2;
                files = Arrays.copyOf(files, capacity);
                times = Arrays.copyOf(times, capacity);
                blocks = Arrays.copyOf(blocks, capacity);
                offsets = Arrays.copyOf(offsets, capacity);
            }
            files[n] = (int) file;
            times[n] = ms;
            blocks[n] = (int) block;
            offsets[n] = (int) offset;
            n++;
            lastFile = (int) file;
            lastTime = ms;
            lastBlock = (int) block;
            lastOffset = (int) offset;
        }
        long[] durations = new long[lengths.size()];
        for (int i = 0; i < durations.length; i++) durations[i] = lengths.get(i);
        return new SyncMap(title, List.copyOf(names), durations, files, times, blocks, offsets, n);
    }

    private static long number(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** Number of words in the map. */
    int size() { return size; }

    long duration(int file) { return file >= 0 && file < durations.length ? durations[file] : 0; }

    /** The time from the start of the book; -1 when the map does not give the length of a file before this one. */
    long bookTime(int file, long ms) {
        for (int i = 0; i < file; i++) {
            long length = duration(i);
            if (length <= 0) return -1;
            ms += length;
        }
        return ms;
    }

    /** The last word that starts at or before this moment; null before the first. */
    Position at(int file, long ms) {
        int low = 0, high = size;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (files[mid] < file || files[mid] == file && times[mid] <= ms) low = mid + 1;
            else high = mid;
        }
        return low == 0 ? null : new Position(blocks[low - 1], offsets[low - 1]);
    }

    /** {file, ms} of the first word at or after the position; null after the last. */
    long[] timeOf(Position p) {
        int i = indexFrom(p);
        return i == size ? null : new long[]{files[i], times[i]};
    }

    /** The first word of the map at or after the position; null after the last. */
    Position wordFrom(Position p) {
        int i = indexFrom(p);
        return i == size ? null : new Position(blocks[i], offsets[i]);
    }

    private int indexFrom(Position p) {
        int low = 0, high = size;
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (blocks[mid] < p.block || blocks[mid] == p.block && offsets[mid] < p.offset) low = mid + 1;
            else high = mid;
        }
        return low;
    }
}
