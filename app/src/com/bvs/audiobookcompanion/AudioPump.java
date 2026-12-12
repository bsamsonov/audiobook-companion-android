package com.bvs.audiobookcompanion;

import android.media.AudioRecord;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Reads 16 kHz mono PCM (captured playback or a test file) and feeds it to recognition sessions through
 * a pipe (RecognizerIntent.EXTRA_AUDIO_SOURCE); can also save it to a WAV file. Based on AudioFeeder of
 * Local Dictation. All times here are audio time: milliseconds of sound since the start.
 */
final class AudioPump {
    private static final String TAG = "AbCompanion";
    static final int RATE = 16000;
    private static final int CHUNK_BYTES = RATE / 50 * 2;     // 20 ms of 16-bit mono
    private static final int BYTES_PER_MS = RATE * 2 / 1000;
    private static final int F_SETPIPE_SZ = 1031;             // Linux, not in OsConstants
    private static final int BIG_PIPE = 1 << 20;              // 32 s of sound
    private static final long REPLAY_BIG_MS = 20000;
    private static final long REPLAY_SMALL_MS = 1800;         // below the default 64 KB pipe (~2 s)
    /** Digital silence this long is a paused player: the narrator's own pauses have noise in them. */
    private static final long PAUSE_MS = 1500;

    interface Listener {
        /** Once a second, on the pump thread: loudness of that second (RMS of 16-bit samples). */
        void onLevel(long t, int rms);
        /** The sound is back after a pause of the player, on the pump thread. */
        void onResume(long t, long pausedMs);
        /** The source ended or failed, on the pump thread. Not called after {@link #stop}. */
        void onEnd(String reason);
    }

    private static final class Chunk {
        final long t; final byte[] data;
        Chunk(long t, byte[] data) { this.t = t; this.data = data; }
    }

    private final Listener listener;
    private final Object lock = new Object();
    private final ArrayDeque<Chunk> ring = new ArrayDeque<>();
    // Belong to the pump thread once it runs; it closes them when it ends.
    private AudioRecord rec;
    private InputStream file;
    private RandomAccessFile wav;
    private volatile boolean running;
    private volatile long bytes;

    // Guarded by lock.
    private OutputStream out;
    private ParcelFileDescriptor readEnd;
    private long replayFrom = -1;
    private long sessionFrom;

    /** The pipe is full: the engine is not reading our audio. */
    private volatile boolean blocked;
    /** The engine closed its end of the current session's pipe. */
    private volatile boolean broken;

    AudioPump(Listener listener) { this.listener = listener; }

    /** {@code rec} must be initialized; the pump starts and releases it. {@code wavFile} may be null. */
    void start(AudioRecord rec, File wavFile) throws IOException {
        this.rec = rec;
        try {
            openWav(wavFile);
            rec.startRecording();
        } catch (IOException | RuntimeException e) {
            closeSource();
            throw e;
        }
        startThread();
    }

    /** Plays raw PCM at real-time pace instead of a capture, then 3 s of silence. */
    void start(InputStream pcm, File wavFile) throws IOException {
        file = pcm;
        try {
            openWav(wavFile);
        } catch (IOException e) {
            closeSource();
            throw e;
        }
        startThread();
    }

    private void startThread() {
        running = true;
        Thread thread = new Thread(() -> {
            try { loop(); } finally { closeSource(); }
        }, "AudioPump");
        thread.setPriority(Thread.MAX_PRIORITY);
        thread.start();
    }

    /** Stops reading at once; the pump thread closes the source a moment later. */
    void stop() {
        running = false;
        // End of audio for the engine: it finishes the phrase in progress. The read end stays open until
        // closeSession(): the engine may have not taken its copy yet.
        synchronized (lock) {
            if (out != null) { try { out.close(); } catch (IOException ignored) {} out = null; }
            ring.clear();
        }
    }

    private void closeSource() {
        if (rec != null) {
            try { rec.stop(); } catch (RuntimeException ignored) {}
            rec.release();
            rec = null;
        }
        if (file != null) {
            try { file.close(); } catch (IOException ignored) {}
            file = null;
        }
        if (wav != null) {
            try { writeHeader(); wav.close(); } catch (IOException e) { Log.w(TAG, "wav close", e); }
            wav = null;
        }
    }

    /** Sound read so far, ms. */
    long now() { return bytes / BYTES_PER_MS; }

    boolean isBlocked() { return blocked; }

    boolean isBroken() { return broken; }

    /**
     * Opens a pipe for the next session; sound since {@code since} (audio time) is written first, as far as it is kept.
     * Returns the read end for the intent.
     */
    ParcelFileDescriptor newSession(long since) throws IOException {
        ParcelFileDescriptor[] p = ParcelFileDescriptor.createPipe();
        long max = REPLAY_SMALL_MS;
        try {
            // Never block the reading thread: if the engine doesn't read, writes fail with EAGAIN.
            Os.fcntlInt(p[1].getFileDescriptor(), OsConstants.F_SETFL, OsConstants.O_NONBLOCK);
        } catch (ErrnoException e) {
            p[0].close();
            p[1].close();
            throw new IOException(e);
        }
        try {
            if (Os.fcntlInt(p[1].getFileDescriptor(), F_SETPIPE_SZ, BIG_PIPE) >= BIG_PIPE) max = REPLAY_BIG_MS;
        } catch (ErrnoException e) {
            Log.w(TAG, "pipe size: " + e);
        }
        synchronized (lock) {
            closePipeLocked();
            if (!running) {
                p[0].close();
                p[1].close();
                throw new IOException("the pump is stopped");
            }
            out = new ParcelFileDescriptor.AutoCloseOutputStream(p[1]);
            readEnd = p[0];
            sessionFrom = replayFrom = Math.max(0, Math.max(since, now() - max));
            blocked = false;
            broken = false;
        }
        return p[0];
    }

    /** Audio time of the first sound given to the current session. */
    long sessionFrom() {
        synchronized (lock) { return sessionFrom; }
    }

    /**
     * The engine has its own copy of the read end now. Ours must be closed, or the pipe would never
     * look broken when the engine closes its copy.
     */
    void engineReady() {
        synchronized (lock) { closeReadEndLocked(); }
    }

    /** The session is over: nothing is written to it any more. */
    void closeSession() {
        synchronized (lock) { closePipeLocked(); }
    }

    private void closePipeLocked() {
        if (out != null) { try { out.close(); } catch (IOException ignored) {} out = null; }
        closeReadEndLocked();
        replayFrom = -1;
        blocked = false;
        broken = false;
    }

    private void closeReadEndLocked() {
        if (readEnd != null) { try { readEnd.close(); } catch (IOException ignored) {} readEnd = null; }
    }

    // ---------------------------------------------------------------- pump thread

    private void loop() {
        byte[] buf = new byte[CHUNK_BYTES];
        double sum = 0;
        int samples = 0;
        long zeroSince = -1;
        while (running) {
            int n = rec != null ? rec.read(buf, 0, buf.length) : readFile(buf);
            if (!running) return;
            if (n < 0) {
                if (running) listener.onEnd(rec != null ? "read error " + n : "end of file");
                return;
            }
            if (n == 0) continue;
            byte[] data = Arrays.copyOf(buf, n);
            long t = now();
            try {
                if (wav != null) wav.write(data);
            } catch (IOException e) {
                if (running) listener.onEnd("wav write failed: " + e.getMessage());
                return;
            }
            bytes += n;
            feed(t, data);
            int peak = 0;
            for (int i = 0; i + 1 < n; i += 2) {
                int s = (short) ((data[i] & 0xff) | (data[i + 1] << 8));
                sum += (double) s * s;
                peak = Math.max(peak, Math.abs(s));
            }
            if (peak <= 1) {
                if (zeroSince < 0) zeroSince = t;
            } else {
                if (zeroSince >= 0 && t - zeroSince >= PAUSE_MS) listener.onResume(t, t - zeroSince);
                zeroSince = -1;
            }
            samples += n / 2;
            if (samples >= RATE) {
                listener.onLevel(now(), (int) Math.sqrt(sum / samples));
                sum = 0;
                samples = 0;
                // Every 10 s: the file stays playable if the process is killed.
                if (now() / 1000 % 10 == 0) try { writeHeader(); } catch (IOException e) { Log.w(TAG, "wav header", e); }
            }
        }
    }

    /** Writes under the lock: the pipe never blocks, and it can't be closed in the middle of a write. */
    private void feed(long t, byte[] data) {
        synchronized (lock) {
            ring.addLast(new Chunk(t, data));
            while (t - ring.peekFirst().t > REPLAY_BIG_MS) ring.removeFirst();
            if (out == null || blocked || broken) return;
            List<byte[]> toWrite = Collections.singletonList(data);
            if (replayFrom >= 0) {
                toWrite = new ArrayList<>();
                for (Chunk c : ring) if (c.t >= replayFrom || c.data == data) toWrite.add(c.data);
                replayFrom = -1;
                Log.d(TAG, "replay " + toWrite.size() * 20 + " ms");
            }
            try {
                for (byte[] b : toWrite) out.write(b);
            } catch (IOException e) {
                // EAGAIN: the pipe is full, the engine is not reading. EPIPE: the engine closed its end,
                // which it does at the end of a session.
                boolean full = e.getCause() instanceof ErrnoException
                        ? ((ErrnoException) e.getCause()).errno == OsConstants.EAGAIN
                        : String.valueOf(e.getMessage()).contains("EAGAIN");
                Log.d(TAG, "pipe write failed: " + e.getMessage());
                if (full) blocked = true;
                else broken = true;
            }
        }
    }

    private long fileNext;
    private long fileTail = 3000;

    /** Next 20 ms of the test file, paced by the clock; silence after its end, then -1. */
    private int readFile(byte[] buf) {
        long now = SystemClock.elapsedRealtime();
        if (fileNext == 0) fileNext = now;
        fileNext += 20;
        if (fileNext > now) {
            try { Thread.sleep(fileNext - now); } catch (InterruptedException e) { return 0; }
        }
        int n = 0;
        try {
            while (file != null && n < buf.length) {
                int r = file.read(buf, n, buf.length - n);
                if (r < 0) { file.close(); file = null; break; }
                n += r;
            }
        } catch (IOException e) {
            file = null;
        }
        if (n == 0 && (fileTail -= 20) <= 0) return -1;
        Arrays.fill(buf, n, buf.length, (byte) 0);
        return buf.length;
    }

    // ---------------------------------------------------------------- WAV

    private void openWav(File f) throws IOException {
        if (f == null) return;
        wav = new RandomAccessFile(f, "rw");
        wav.setLength(0);
        writeHeader();
    }

    private void writeHeader() throws IOException {
        if (wav == null) return;
        int size = (int) bytes;
        ByteBuffer h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN);
        h.put("RIFF".getBytes()).putInt(36 + size).put("WAVEfmt ".getBytes()).putInt(16);
        h.putShort((short) 1).putShort((short) 1).putInt(RATE).putInt(RATE * 2).putShort((short) 2).putShort((short) 16);
        h.put("data".getBytes()).putInt(size);
        wav.seek(0);
        wav.write(h.array());
        wav.seek(44L + size);
    }
}
