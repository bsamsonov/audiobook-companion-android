package com.bvs.audiobookcompanion;

import static com.bvs.audiobookcompanion.BooksTest.eq;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.file.Files;

/** The real file is taken from the environment variable ABC_TEST_MP3 (the first file of the Holmes book); skipped without it. */
final class Mp3IndexTest {
    /** MPEG-2 layer III, 64 kbit/s, 22050 Hz, stereo: 208 bytes a frame (209 with padding), 576 samples. */
    private static byte[] frame(int padding, int fill) {
        byte[] f = new byte[208 + padding];
        f[0] = (byte) 0xff;
        f[1] = (byte) 0xf3;   // MPEG-2, layer III, no CRC
        f[2] = (byte) (0x80 | (padding << 1));   // 64 kbit/s, 22050 Hz
        f[3] = 0x44;          // joint stereo
        for (int i = 4; i < f.length; i++) f[i] = (byte) fill;
        return f;
    }

    private static byte[] infoFrame() {
        byte[] f = frame(0, 0);
        f[4 + 17] = 'I'; f[4 + 18] = 'n'; f[4 + 19] = 'f'; f[4 + 20] = 'o';
        return f;
    }

    private static Mp3Index index(byte[] data) throws Exception {
        File t = File.createTempFile("mp3idx", ".mp3");
        try {
            Files.write(t.toPath(), data);
            try (RandomAccessFile r = new RandomAccessFile(t, "r")) {
                return Mp3Index.build(r.getChannel(), 0);
            }
        } finally {
            t.delete();
        }
    }

    public static void main(String[] args) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        // ID3v2 of 20 bytes of body, then the Info frame, 100 frames with an odd one padded, ID3v1 and junk at the end
        byte[] id3 = new byte[30];
        id3[0] = 'I'; id3[1] = 'D'; id3[2] = '3'; id3[3] = 3; id3[9] = 20;
        b.write(id3);
        b.write(infoFrame());
        long audioStart = b.size();
        for (int i = 0; i < 100; i++) b.write(frame(i % 3 == 0 ? 1 : 0, 0x11));
        long audioEnd = b.size();
        byte[] v1 = new byte[128];
        v1[0] = 'T'; v1[1] = 'A'; v1[2] = 'G';
        b.write(v1);
        byte[] data = b.toByteArray();

        Mp3Index x = index(data);
        eq(100, x.frames());
        eq(audioStart, x.offset(0));
        eq(audioEnd, x.audioEnd());
        eq(audioStart + 209, x.offset(1));
        eq(audioStart + 209 + 208, x.offset(2));
        eq(100L * 576 * 1000 / 22050, x.durationMs());   // 2612 ms
        eq(26L, x.timeMs(1));
        // the frame at or before a time
        eq(0, x.frameAt(0));
        eq(0, x.frameAt(25));
        eq(1, x.frameAt(26));
        eq(10, x.frameAt(x.timeMs(10)));
        eq(9, x.frameAt(x.timeMs(10) - 1));
        eq(99, x.frameAt(10_000_000));
        eq(0, x.frameAt(-5));

        // The cache keeps everything
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        x.write(o);
        Mp3Index y = Mp3Index.read(new ByteArrayInputStream(o.toByteArray()));
        eq(x.frames(), y.frames());
        eq(x.audioEnd(), y.audioEnd());
        eq(x.offset(57), y.offset(57));
        eq(x.durationMs(), y.durationMs());
        byte[] bad = o.toByteArray();
        bad[0] ^= 1;
        eq(null, Mp3Index.read(new ByteArrayInputStream(bad)));

        // Garbage between frames is skipped; without the Info frame and the tag the first frame is the first one
        ByteArrayOutputStream g = new ByteArrayOutputStream();
        for (int i = 0; i < 10; i++) g.write(frame(0, 0x22));
        g.write(new byte[]{0, 1, 2, 3, 4, 5, 6});
        for (int i = 0; i < 10; i++) g.write(frame(0, 0x22));
        Mp3Index z = index(g.toByteArray());
        eq(20, z.frames());
        eq(0L, z.offset(0));
        eq(208L * 10 + 7, z.offset(10));

        // Not MP3
        eq(null, index(new byte[1000]));
        eq(null, index("hello, not audio".getBytes()));

        String real = System.getenv("ABC_TEST_MP3");
        if (real != null && new File(real).isFile()) {
            try (RandomAccessFile r = new RandomAccessFile(real, "r")) {
                long t0 = System.nanoTime();
                Mp3Index h = Mp3Index.build(r.getChannel(), 0);
                System.out.println("real file indexed in " + (System.nanoTime() - t0) / 1_000_000 + " ms");
                eq(149_554, h.frames());
                eq(3_906_716L, h.durationMs());   // 3906.7168 s, rounded down
                int f = h.frameAt(600_000);
                System.out.println("600 s -> frame " + f + " at " + h.timeMs(f) + " ms, byte " + h.offset(f));
                eq(true, h.timeMs(f) <= 600_000 && h.timeMs(f + 1) > 600_000);
            }
        } else {
            System.out.println("Mp3IndexTest: ABC_TEST_MP3 not set, the real file is skipped");
        }
    }
}
