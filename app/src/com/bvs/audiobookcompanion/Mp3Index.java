package com.bvs.audiobookcompanion;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/**
 * Where every frame of an MP3 file starts, in bytes and in time. The platform player turns a seek time into a byte with the
 * table of contents of the Xing/Info frame (100 steps of 1/256 of the file), which is off by seconds; with this index the
 * player is given the file from a frame boundary, without that frame, and counts only the rest from there.
 *
 * <p>Only the frame headers are read: the ID3v2 tag at the start is skipped, the Xing/Info/VBRI frame is not counted as audio,
 * whatever follows the last frame (ID3v1, APE) is left out. A frame whose version, layer or sample rate differs from the
 * first one is taken for garbage. Plain Java, no Android classes.
 */
final class Mp3Index {
    private static final int MAGIC = 0x4d703349;   // "Mp3I"
    private static final int VERSION = 2;   // 2: the Info frame with a CRC is found
    /** Bytes looked through for the next frame after garbage before the rest of the file is given up. */
    private static final int RESYNC_LIMIT = 1 << 20;

    /** Offset of every audio frame. */
    private final int[] offsets;
    private final int sampleRate;
    private final int samplesPerFrame;
    private final long audioEnd;

    private Mp3Index(int[] offsets, int count, int sampleRate, int samplesPerFrame, long audioEnd) {
        this.offsets = count == offsets.length ? offsets : java.util.Arrays.copyOf(offsets, count);
        this.sampleRate = sampleRate;
        this.samplesPerFrame = samplesPerFrame;
        this.audioEnd = audioEnd;
    }

    int frames() { return offsets.length; }

    /** The end of the last frame: the audio is the bytes up to it. */
    long audioEnd() { return audioEnd; }

    /** Start of the frame in ms (rounded down). */
    long timeMs(int frame) { return (long) frame * samplesPerFrame * 1000L / sampleRate; }

    /** Length of the audio in ms. */
    long durationMs() { return timeMs(offsets.length); }

    long offset(int frame) { return offsets[frame] & 0xffffffffL; }

    /** The last frame that starts at or before {@code ms}, clamped to the file. */
    int frameAt(long ms) {
        if (offsets.length == 0) return 0;
        long f = Math.max(0, ms) * sampleRate / (1000L * samplesPerFrame);
        int frame = (int) Math.min(f, offsets.length - 1);
        while (frame + 1 < offsets.length && timeMs(frame + 1) <= ms) frame++;
        while (frame > 0 && timeMs(frame) > ms) frame--;
        return frame;
    }

    /** Frames the player is always given: a single one (the file opened at its very end) is not recognised as MP3. */
    static final int MIN_FRAMES = 8;

    /** The frame the player is given the file from for the time: {@link #frameAt}, but with at least {@link #MIN_FRAMES} behind it. */
    int startFrame(long ms) { return Math.min(frameAt(ms), Math.max(0, offsets.length - MIN_FRAMES)); }

    // ---------------------------------------------------------------- reading the file

    /** Reads through a window, so that a frame header costs no system call of its own. */
    private static final class Src {
        private final FileChannel ch;
        private final long start;
        final long size;
        private final ByteBuffer win = ByteBuffer.allocate(1 << 16);
        private long winAt = -1;
        private int winLen;

        Src(FileChannel ch, long start, long length) throws IOException {
            this.ch = ch;
            this.start = start;
            long rest = ch.size() - start;
            size = length >= 0 ? Math.min(length, rest) : rest;
        }

        /** The byte at {@code pos} of the data, or -1 past its end. */
        int at(long pos) throws IOException {
            if (pos < 0 || pos >= size) return -1;
            if (winAt < 0 || pos < winAt || pos >= winAt + winLen) {
                win.clear();
                int n = ch.read(win, start + pos);
                if (n <= 0) return -1;
                winAt = pos;
                winLen = n;
            }
            return win.get((int) (pos - winAt)) & 0xff;
        }

        /** The 4 bytes at {@code pos} as an int, 0 if they are not all there. */
        int header(long pos) throws IOException {
            int a = at(pos), b = at(pos + 1), c = at(pos + 2), d = at(pos + 3);
            if ((a | b | c | d) < 0) return 0;
            return (a << 24) | (b << 16) | (c << 8) | d;
        }
    }

    /** Null if the data does not start with MPEG audio frames (not an MP3). The data is the file from {@code start} to its end. */
    static Mp3Index build(FileChannel ch, long start) throws IOException {
        return build(ch, start, -1);
    }

    /** As above, for the {@code length} bytes from {@code start} only (a part of a larger file); negative: to the end of the file. */
    static Mp3Index build(FileChannel ch, long start, long length) throws IOException {
        Src src = new Src(ch, start, length);
        if (src.size < 4) return null;
        long pos = id3v2Size(src);
        int[] offsets = new int[1 << 16];
        int count = 0;
        int sr = 0, spf = 0, ver = -1, layer = -1;
        long end = pos;
        boolean first = true;
        while (pos + 4 <= src.size) {
            Frame f = Frame.parse(src.header(pos));
            boolean ok = f != null && pos + f.length <= src.size && (first || f.same(ver, layer, sr));
            // The first header is believed only if another one follows it.
            if (ok && first) ok = pos + f.length == src.size || f.sameAs(Frame.parse(src.header(pos + f.length)));
            if (!ok) {
                if (first) return null;
                long p = resync(src, pos + 1, ver, layer, sr);
                if (p < 0) break;
                pos = p;
                continue;
            }
            if (first) {
                first = false;
                ver = f.version;
                layer = f.layer;
                sr = f.sampleRate;
                spf = f.samples;
                if (isInfoFrame(src, pos, f)) {   // Xing/Info/VBRI: not audio
                    pos += f.length;
                    continue;
                }
            }
            if (count == offsets.length) offsets = java.util.Arrays.copyOf(offsets, count * 2);
            if (pos > Integer.MAX_VALUE) throw new IOException("file too big");
            offsets[count++] = (int) pos;
            pos += f.length;
            end = pos;
        }
        if (count == 0) return null;
        return new Mp3Index(offsets, count, sr, spf, end);
    }

    /** The first byte at or after {@code from} where a frame starts and another one follows (or the data ends), or -1. */
    private static long resync(Src src, long from, int ver, int layer, int sr) throws IOException {
        long limit = Math.min(src.size - 4, from + RESYNC_LIMIT);
        for (long p = from; p <= limit; p++) {
            if (src.at(p) != 0xff) continue;
            Frame f = Frame.parse(src.header(p));
            if (f == null || !f.same(ver, layer, sr) || p + f.length > src.size) continue;
            if (p + f.length == src.size) return p;
            Frame nx = Frame.parse(src.header(p + f.length));
            if (nx != null && nx.same(ver, layer, sr)) return p;
        }
        return -1;
    }

    private static boolean isInfoFrame(Src src, long at, Frame f) throws IOException {
        if (f.layer != 1) return false;   // layer III only
        // Xing/Info sits after the side information (which depends on version and channel mode); VBRI at a fixed 32 bytes.
        int sideInfo = f.version == 3 ? (f.mono ? 17 : 32) : (f.mono ? 9 : 17);
        // LAME puts the tag right after the side information even when the header announces a CRC, others after the CRC: look at both
        for (int base = 4; base <= (f.crc ? 6 : 4); base += 2) {
            if (tag(src, at + base + sideInfo, "Xing") || tag(src, at + base + sideInfo, "Info") || tag(src, at + base + 32, "VBRI")) return true;
        }
        return false;
    }

    private static boolean tag(Src src, long at, String s) throws IOException {
        for (int i = 0; i < 4; i++) if (src.at(at + i) != s.charAt(i)) return false;
        return true;
    }

    /** Where the audio starts: after the ID3v2 tag(s), if any. */
    private static long id3v2Size(Src src) throws IOException {
        long pos = 0;
        while (pos + 10 <= src.size && src.at(pos) == 'I' && src.at(pos + 1) == 'D' && src.at(pos + 2) == '3') {
            int flags = src.at(pos + 5);
            long len = ((src.at(pos + 6) & 0x7fL) << 21) | ((src.at(pos + 7) & 0x7fL) << 14) | ((src.at(pos + 8) & 0x7fL) << 7)
                    | (src.at(pos + 9) & 0x7fL);
            pos += 10 + len + ((flags & 0x10) != 0 ? 10 : 0);
        }
        return pos;
    }

    /** One MPEG audio frame header. */
    private static final class Frame {
        // version: 3 = MPEG-1, 2 = MPEG-2, 0 = MPEG-2.5; layer: 1 = III, 2 = II, 3 = I
        int version, layer, sampleRate, samples, length;
        boolean mono, crc;

        boolean same(int version, int layer, int sampleRate) {
            return this.version == version && this.layer == layer && this.sampleRate == sampleRate;
        }

        boolean sameAs(Frame o) { return o != null && same(o.version, o.layer, o.sampleRate); }

        private static final int[][] BITRATE = {
                {0, 32, 64, 96, 128, 160, 192, 224, 256, 288, 320, 352, 384, 416, 448},   // MPEG-1 layer I
                {0, 32, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 384},      // MPEG-1 layer II
                {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320},       // MPEG-1 layer III
                {0, 32, 48, 56, 64, 80, 96, 112, 128, 144, 160, 176, 192, 224, 256},      // MPEG-2/2.5 layer I
                {0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160},           // MPEG-2/2.5 layers II and III
        };
        private static final int[] RATE_V1 = {44100, 48000, 32000};

        static Frame parse(int h) {
            if ((h & 0xffe00000) != 0xffe00000) return null;
            int v = (h >> 19) & 3;
            int l = (h >> 17) & 3;
            int br = (h >> 12) & 15;
            int sr = (h >> 10) & 3;
            if (v == 1 || l == 0 || br == 0 || br == 15 || sr == 3) return null;
            Frame f = new Frame();
            f.version = v;
            f.layer = l;   // 3 = I, 2 = II, 1 = III
            int rate = RATE_V1[sr] >> (v == 3 ? 0 : v == 2 ? 1 : 2);
            int row = v == 3 ? 3 - l : (l == 3 ? 3 : 4);
            int kbps = BITRATE[row][br];
            int pad = (h >> 9) & 1;
            f.sampleRate = rate;
            if (l == 3) {
                f.samples = 384;
                f.length = (12 * kbps * 1000 / rate + pad) * 4;
            } else if (l == 2 || v == 3) {
                f.samples = 1152;
                f.length = 144 * kbps * 1000 / rate + pad;
            } else {
                f.samples = 576;
                f.length = 72 * kbps * 1000 / rate + pad;
            }
            f.mono = ((h >> 6) & 3) == 3;
            f.crc = ((h >> 16) & 1) == 0;
            return f.length > 4 ? f : null;
        }
    }

    // ---------------------------------------------------------------- the cache

    void write(OutputStream os) throws IOException {
        DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(os, 1 << 16));
        out.writeInt(MAGIC);
        out.writeInt(VERSION);
        out.writeInt(sampleRate);
        out.writeInt(samplesPerFrame);
        out.writeLong(audioEnd);
        out.writeInt(offsets.length);
        for (int o : offsets) out.writeInt(o);
        out.flush();
    }

    /** Null if the data is not what {@link #write} makes. */
    static Mp3Index read(InputStream is) throws IOException {
        DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(is, 1 << 16));
        if (in.readInt() != MAGIC || in.readInt() != VERSION) return null;
        int sr = in.readInt();
        int spf = in.readInt();
        long end = in.readLong();
        int n = in.readInt();
        if (sr <= 0 || spf <= 0 || n <= 0 || n > 50_000_000) return null;
        int[] offsets = new int[n];
        for (int i = 0; i < n; i++) offsets[i] = in.readInt();
        if (in.read() != -1) return null;
        return new Mp3Index(offsets, n, sr, spf, end);
    }
}
