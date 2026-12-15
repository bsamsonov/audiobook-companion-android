package com.bvs.audiobookcompanion;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Finished phrases, oldest first; a file that only grows until {@link #dropBefore} plus a copy in memory. Plain Java, thread-safe. */
final class FeedStore implements Closeable {
    private static final byte[] HEADER = "ABC-FEED-V1\n".getBytes(StandardCharsets.UTF_8);

    static final class Phrase {
        final long id;
        final long wall;
        final long audioMs;
        final String run;
        final String source;
        final String text;
        final String language;

        private Phrase(long id, long wall, long audioMs, String run, String source, String text, String language) {
            this.id = id;
            this.wall = wall;
            this.audioMs = audioMs;
            this.run = run;
            this.source = source;
            this.text = text;
            this.language = language;
        }
    }

    private final Path path;
    private FileChannel channel;
    private final ArrayList<Phrase> phrases = new ArrayList<>();
    private long lastId;
    private int changes;

    FeedStore(File file) throws IOException {
        path = file.toPath().toAbsolutePath();
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
        try {
            load();
        } catch (IOException | RuntimeException e) {
            closeAfterFailure(e);
            throw e;
        }
    }

    private void load() throws IOException {
        ByteBuffer block = ByteBuffer.allocate(64 * 1024);
        ByteArrayOutputStream tail = new ByteArrayOutputStream();
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder();
        long end = 0;
        int length;
        while ((length = channel.read(block)) != -1) {
            byte[] bytes = block.array();
            int start = 0;
            for (int i = 0; i < length; i++) {
                if (bytes[i] != '\n') continue;
                ByteBuffer line;
                if (tail.size() == 0) {
                    line = ByteBuffer.wrap(bytes, start, i - start);
                } else {
                    tail.write(bytes, start, i - start);
                    line = ByteBuffer.wrap(tail.toByteArray());
                    tail.reset();
                }
                int lineLength = line.remaining();
                if (end == 0) {
                    if (!line.equals(ByteBuffer.wrap(HEADER, 0, HEADER.length - 1))) {
                        throw new IOException("Unknown feed version");
                    }
                } else {
                    loadPhrase(line, decoder);
                }
                end += lineLength + 1L;
                start = i + 1;
            }
            tail.write(bytes, start, length - start);
            block.clear();
        }
        if (end == 0) {
            // The first write can be interrupted too. Complete only a prefix of our header.
            byte[] prefix = tail.toByteArray();
            if (prefix.length >= HEADER.length
                    || !Arrays.equals(prefix, 0, prefix.length, HEADER, 0, prefix.length)) {
                throw new IOException("Unknown feed version");
            }
            write(ByteBuffer.wrap(HEADER, prefix.length, HEADER.length - prefix.length));
        } else if (tail.size() != 0) {
            channel.truncate(end);
        }
    }

    private void loadPhrase(ByteBuffer bytes, CharsetDecoder decoder) {
        try {
            String line = decoder.decode(bytes).toString();
            String[] fields = line.split("\t", -1);
            if ((fields.length != 6 && fields.length != 7) || line.indexOf('\r') >= 0) return;
            long id = Long.parseLong(fields[0]);
            if (id <= lastId) return;
            Phrase phrase = new Phrase(id, Long.parseLong(fields[1]), Long.parseLong(fields[2]),
                    unescape(fields[3]), unescape(fields[4]), unescape(fields[5]),
                    fields.length == 7 ? unescape(fields[6]) : "");
            phrases.add(phrase);
            lastId = id;
        } catch (CharacterCodingException | IllegalArgumentException damagedLine) {
            // A complete but damaged line does not affect the next one.
        }
    }

    Phrase append(long wall, long audioMs, String run, String source, String text) throws IOException {
        return append(wall, audioMs, run, source, text, "");
    }

    /** Writes to the OS before publishing the phrase in memory. */
    synchronized Phrase append(long wall, long audioMs, String run, String source, String text, String language)
            throws IOException {
        if (lastId == Long.MAX_VALUE) throw new IOException("Feed IDs exhausted");
        Phrase phrase = new Phrase(lastId + 1, wall, audioMs, run, source, text, language);
        ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(line(phrase)));
        long start = channel.position();
        try {
            write(bytes);
        } catch (IOException e) {
            try {
                channel.truncate(start);
            } catch (IOException rollback) {
                e.addSuppressed(rollback);
                closeAfterFailure(e);
            }
            throw e;
        }
        phrases.add(phrase);
        lastId = phrase.id;
        changes++;
        return phrase;
    }

    private static String line(Phrase p) {
        return p.id + "\t" + p.wall + "\t" + p.audioMs + "\t" + escape(p.run) + "\t" + escape(p.source) + "\t"
                + escape(p.text) + "\t" + escape(p.language) + "\n";
    }

    /** Forgets the phrases older than this one, all of them for Long.MAX_VALUE. A failure leaves everything as it was. */
    synchronized void dropBefore(long id) throws IOException {
        int from = lowerBound(id);
        if (from == 0) return;
        List<Phrase> kept = new ArrayList<>(phrases.subList(from, phrases.size()));
        StringBuilder lines = new StringBuilder();
        for (Phrase p : kept) lines.append(line(p));
        Path part = path.resolveSibling(path.getFileName() + ".part");
        FileChannel fresh = FileChannel.open(part, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.READ, StandardOpenOption.WRITE);
        try {
            for (ByteBuffer b : new ByteBuffer[]{ByteBuffer.wrap(HEADER), StandardCharsets.UTF_8.encode(lines.toString())}) {
                while (b.hasRemaining()) fresh.write(b);
            }
            Files.move(part, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException e) {
            fresh.close();
            throw e;
        }
        FileChannel old = channel;
        channel = fresh;   // the same file under its new name
        phrases.clear();
        phrases.addAll(kept);
        changes++;
        try { old.close(); } catch (IOException ignored) { }   // its file is gone already
    }

    /** Grows with every change of the list. */
    synchronized int changes() { return changes; }

    private void write(ByteBuffer bytes) throws IOException {
        while (bytes.hasRemaining()) channel.write(bytes);
    }

    private void closeAfterFailure(Exception failure) {
        try {
            channel.close();
        } catch (IOException close) {
            failure.addSuppressed(close);
        }
    }

    synchronized int size() { return phrases.size(); }

    synchronized Phrase get(long id) {
        int i = lowerBound(id);
        return i < phrases.size() && phrases.get(i).id == id ? phrases.get(i) : null;
    }

    synchronized List<Phrase> last(int n) { return snapshot(phrases.size(), n); }

    synchronized List<Phrase> before(long id, int n) { return snapshot(lowerBound(id), n); }

    private List<Phrase> snapshot(int end, int n) {
        return List.copyOf(phrases.subList(Math.max(0, end - Math.max(0, n)), end));
    }

    private int lowerBound(long id) {
        int lo = 0, hi = phrases.size();
        while (lo < hi) {
            int mid = lo + (hi - lo) / 2;
            if (phrases.get(mid).id < id) lo = mid + 1;
            else hi = mid;
        }
        return lo;
    }

    @Override public synchronized void close() throws IOException { channel.close(); }

    private static String escape(String value) {
        StringBuilder out = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '\t' -> out.append("\\t");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static String unescape(String value) {
        int first = value.indexOf('\\');
        if (first < 0) return value;
        StringBuilder out = new StringBuilder(value.length()).append(value, 0, first);
        for (int i = first; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\\') {
                if (++i == value.length()) throw new IllegalArgumentException("Incomplete feed escape");
                c = switch (value.charAt(i)) {
                    case '\\' -> '\\';
                    case 't' -> '\t';
                    case 'n' -> '\n';
                    case 'r' -> '\r';
                    default -> throw new IllegalArgumentException("Invalid feed escape");
                };
            }
            out.append(c);
        }
        return out.toString();
    }
}
