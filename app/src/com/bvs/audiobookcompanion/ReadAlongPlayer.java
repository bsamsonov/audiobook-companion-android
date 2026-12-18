package com.bvs.audiobookcompanion;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.AssetFileDescriptor;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The audio files of one book played one after another by the platform MediaPlayer. One for the process, main thread only:
 * the screen asks it directly, the {@link ReadAlongService} only shows it in the notification and on the lock screen.
 * The place (file, ms) of every book is kept in the preferences.
 *
 * <p>An MP3 is not seeked by the platform: Android finds the byte of a time in the table of contents of the Xing/Info frame in
 * 1/256 steps of the file and then believes it stands exactly at the requested time, which is off by seconds. Instead the
 * player is given the file from the frame at or before the time, found with a {@link Mp3Index}, and the position shown is the
 * time of that frame plus what the player counts from there.
 */
final class ReadAlongPlayer {
    private static final String TAG = "AbCompanion";
    static final String PREFS = "readalong";
    private static final long SAVE_MS = 5000;
    /** How far the headset's next and previous buttons jump when the screen with the sentences is gone. */
    static final long JUMP_MS = 15_000;

    interface Listener { void changed(); }

    /** The screen knows the sentences; the buttons of a headset skip by them. */
    interface Skipper { void skip(int direction); }

    private static ReadAlongPlayer instance;

    static ReadAlongPlayer get(Context c) {
        if (instance == null) instance = new ReadAlongPlayer(c.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final AudioManager audio;
    private final SharedPreferences prefs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private Skipper skipper;

    private String key;
    private String title = "";
    private List<Uri> uris = List.of();
    private List<String> names = List.of();
    private MediaPlayer mp;
    private boolean prepared;
    /** The frame index of the file {@link #indexUri}, null if that is not an MP3 or could not be read. */
    private Uri indexUri;
    private Mp3Index indexed;
    /** The time of the byte the player's data source starts at (0 for a file played as it is). */
    private long baseMs;
    /** Changes with every opening and release, so that the answer of an index being built for an older one is dropped. */
    private int openGen;
    /** The file whose index is being built or read for the opening in progress; its answer opens the file at the place of that moment. */
    private Uri indexingUri;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mp3-index");
        t.setDaemon(true);
        return t;
    });
    /** The file in the player (or being prepared) and the place in it that is yet to be reached. */
    private int file;
    private long pendingMs;
    /** Set: the place is given relative to a file whose length is not known yet; the jumps made meanwhile add up in it. */
    private Relative pending;
    /**
     * Set by a jump into another file until that file is prepared: the place is not saved meanwhile, and if the file cannot be
     * played the book goes back to where it stood before the jump ({@link #settledFile}, {@link #settledMs}).
     */
    private boolean rollback;
    private int settledFile;
    private long settledMs;
    /** What the owner wants; the player may be unable to do it yet (preparing) or for a while (a call). */
    private boolean wantPlay;
    /** The last Play did not get the audio focus. */
    private boolean refused;
    /** Paused by another app for a moment: goes on by itself when it ends. */
    private boolean lostTransient;
    private boolean ducked;
    /** The last file has ended: Play starts the book from the beginning. */
    private boolean ended;
    /** A seek is under way: the player still tells the old place. */
    private boolean seeking;
    private float speed;
    private String error = "";
    private AudioFocusRequest focus;
    private final Runnable saver = new Runnable() {
        @Override public void run() {
            save();
            if (playing()) main.postDelayed(this, SAVE_MS);
        }
    };

    private ReadAlongPlayer(Context app) {
        this.app = app;
        audio = app.getSystemService(AudioManager.class);
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        speed = prefs.getFloat("speed", 1f);
    }

    // ---------------------------------------------------------------- the book

    /** Does nothing if this book is already there. The place comes from the preferences. */
    void load(String key, String title, List<Uri> uris, List<String> names) {
        if (key.equals(this.key) && uris.equals(this.uris)) {
            this.title = title;
            changed();
            return;
        }
        stop();
        this.key = key;
        this.title = title;
        this.uris = List.copyOf(uris);
        this.names = List.copyOf(names);
        error = "";
        ended = false;
        int f = prefs.getInt(key + ".file", 0);
        file = f >= 0 && f < uris.size() ? f : 0;
        pendingMs = f == file ? Math.max(0, prefs.getLong(key + ".ms", 0)) : 0;
        pending = null;
        rollback = false;
        prepare();
        changed();
    }

    /** No book at all: the notification and the session must not show the previous one. */
    void unload() {
        stop();
        key = null;
        title = "";
        uris = List.of();
        names = List.of();
        file = 0;
        pendingMs = 0;
        pending = null;
        rollback = false;
        error = "";
        changed();
    }

    boolean loaded() { return key != null && !uris.isEmpty(); }
    String key() { return key; }
    String title() { return title; }
    String fileName() { return file < names.size() ? names.get(file) : ""; }
    String error() { return error; }
    int files() { return uris.size(); }

    // ---------------------------------------------------------------- state

    boolean playing() { return wantPlay && !lostTransient; }
    boolean wanted() { return wantPlay; }
    boolean refused() { return refused; }
    int file() { return file; }

    long ms() {
        if (mp != null && prepared && !seeking) {
            try {
                return baseMs + mp.getCurrentPosition();
            } catch (IllegalStateException e) {
                return pendingMs;
            }
        }
        return pendingMs;
    }

    /** 0 until the file is known: from the frame index, else from the prepared player. */
    long duration() {
        Mp3Index ix = index();
        if (ix != null) return ix.durationMs();
        if (mp == null || !prepared) return 0;
        try {
            return mp.getDuration();
        } catch (IllegalStateException e) {
            return 0;
        }
    }

    float speed() { return speed; }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }
    void setSkipper(Skipper s) { skipper = s; }

    private void changed() { for (Listener l : new ArrayList<>(listeners)) l.changed(); }

    // ---------------------------------------------------------------- commands

    void play() {
        if (!loaded()) return;
        // The service first: from Android 15 on a background app is not given the focus without one
        app.startForegroundService(new Intent(app, ReadAlongService.class));
        refused = !requestFocus();
        if (refused) {
            changed();   // the service lets go of the foreground
            return;
        }
        error = "";
        if (ended) {
            ended = false;
            file = 0;
            pendingMs = 0;
            pending = null;
            release();
        }
        wantPlay = true;
        lostTransient = false;
        if (mp == null) prepare();
        else if (prepared) start();
        main.removeCallbacks(saver);
        main.postDelayed(saver, SAVE_MS);
        changed();
    }

    void pause() {
        if (!wantPlay && !lostTransient) return;
        wantPlay = false;
        lostTransient = false;
        if (mp != null && prepared) {
            try {
                if (mp.isPlaying()) mp.pause();
            } catch (IllegalStateException e) {
                Log.w(TAG, "pause", e);
            }
        }
        abandonFocus();
        main.removeCallbacks(saver);
        save();
        changed();
    }

    void toggle() {
        if (wantPlay) pause();
        else play();
    }

    void seek(int f, long ms) {
        if (!loaded() || f < 0 || f >= uris.size()) return;
        ms = Math.max(0, ms);
        ended = false;
        pending = null;
        if (f == file && index() != null) {
            // The player starts over from the frame before the time: no seek of the platform to be off.
            pendingMs = ms;
            prepare();
        } else if (f == file && mp != null && prepared) {
            try {
                pendingMs = ms;
                seeking = true;
                mp.seekTo(ms, MediaPlayer.SEEK_CLOSEST);
            } catch (IllegalStateException e) {
                Log.w(TAG, "seek", e);
            }
        } else {
            if (f != file) markJump();   // the same file still opening: its place is the one asked for now
            file = f;
            pendingMs = ms;
            prepare();
        }
        save();
        changed();
    }

    /** Remembers where the book stands before a jump into another file (the first of the jumps made before it is prepared). */
    private void markJump() {
        if (rollback) return;
        settledFile = file;
        settledMs = ms();
        rollback = true;
    }

    /** Opens the file of {@code r} and goes to the place when its length is known (see {@link #onPrepared}). */
    private void seekRelative(Relative r) {
        ended = false;
        markJump();
        file = r.file;
        pendingMs = 0;
        pending = r;
        prepare();
        changed();   // not saved: the place is not known yet
    }

    /**
     * Within the book: over the end of a file into the next, before the start into the end of the previous one; the rest of the jump
     * goes along, over short files too. Jumps made before the file is ready add up.
     */
    void seekBy(long delta) {
        if (!loaded()) return;
        Log.d(TAG, "seekBy " + delta + " file=" + file + " ms=" + ms() + (pending == null ? "" : " waiting, "
                + (pending.fromEnd ? "before the end of file " : "after the start of file ") + pending.file + ": " + pending.offset));
        if (pending != null) {
            pending = pending.by(delta);
            return;
        }
        Relative r = Relative.skip(file, ms(), duration(), delta, uris.size());
        if (r.isDone()) seek(r.file, r.ms());
        else seekRelative(r);   // another file, or this one while its length is not known
    }

    /** The headset's next and previous. */
    void skip(int direction) {
        if (skipper != null) skipper.skip(direction);
        else seekBy(direction * JUMP_MS);
    }

    /** Kept for the next time. */
    void setSpeed(float s) {
        previewSpeed(s);
        prefs.edit().putFloat("speed", s).apply();
    }

    /** Heard now, but not kept: a speed that is only being tried must not survive the end of the process. */
    void previewSpeed(float s) {
        speed = s;
        applySpeed();
        changed();
    }

    void save() {
        if (!loaded() || pending != null || rollback) return;   // the place is not known or not playable yet; saved when it is
        prefs.edit().putInt(key + ".file", file).putLong(key + ".ms", ms()).apply();
    }

    /** Release the files; the place is kept. */
    void stop() {
        if (key != null) {
            pendingMs = ms();   // the player is gone below: a second save must not write an older place
            save();
        }
        wantPlay = false;
        lostTransient = false;
        main.removeCallbacks(saver);
        release();
        abandonFocus();
    }

    // ---------------------------------------------------------------- the platform player

    private void release() {
        openGen++;
        indexingUri = null;
        baseMs = 0;
        if (mp != null) {
            try {
                mp.release();
            } catch (RuntimeException e) {
                Log.w(TAG, "release", e);
            }
        }
        mp = null;
        prepared = false;
        seeking = false;
    }

    /** The frame index of the current file, if there is one. */
    private Mp3Index index() {
        return indexed != null && file < uris.size() && uris.get(file).equals(indexUri) ? indexed : null;
    }

    /** Opens the current file at {@code pendingMs}; it starts when ready if the owner wants it. */
    private void prepare() {
        // The index of this very file is on its way: starting over would only read it twice; it opens at the place of its arrival
        if (mp == null && loaded() && uris.get(file).equals(indexingUri)) return;
        release();
        if (!loaded()) return;
        Uri uri = uris.get(file);
        if (uri.equals(indexUri)) {
            open();
            return;
        }
        int gen = openGen;
        indexingUri = uri;
        worker.execute(() -> {
            Mp3Index ix = null;
            try {
                ix = loadIndex(uri);
            } catch (IOException | RuntimeException e) {
                Log.w(TAG, "index of " + uri + ": " + e);
            }
            Mp3Index result = ix;
            main.post(() -> {
                if (gen != openGen) return;
                indexingUri = null;
                indexUri = uri;
                indexed = result;
                open();
            });
        });
    }

    /** The index from the cache or built; null if it is not an MP3. Not on the main thread. */
    private Mp3Index loadIndex(Uri uri) throws IOException {
        try (AssetFileDescriptor afd = app.getContentResolver().openAssetFileDescriptor(uri, "r")) {
            if (afd == null) return null;
            FileChannel ch = new FileInputStream(afd.getFileDescriptor()).getChannel();   // closed with the descriptor
            long start = afd.getStartOffset();
            long declared = afd.getDeclaredLength();   // less than the rest of the file if the provider hands out a part of it
            long size = declared >= 0 ? Math.min(declared, ch.size() - start) : ch.size() - start;
            File dir = new File(app.getCacheDir(), "mp3index");
            File cached = new File(dir, hash(uri.toString()) + "-" + size + ".idx");
            if (cached.isFile()) {
                try (FileInputStream in = new FileInputStream(cached)) {
                    Mp3Index ix = Mp3Index.read(in);
                    if (ix != null && ix.audioEnd() <= size) return ix;
                } catch (IOException e) {
                    Log.w(TAG, "index cache " + cached.getName() + ": " + e);
                }
            }
            long t0 = System.currentTimeMillis();
            Mp3Index ix = Mp3Index.build(ch, start, size);
            Log.d(TAG, "index of " + fileNameOf(uri) + ": " + (ix == null ? "not an MP3" : ix.frames() + " frames") + " in "
                    + (System.currentTimeMillis() - t0) + " ms");
            if (ix != null && (dir.isDirectory() || dir.mkdirs())) {
                File tmp = new File(dir, cached.getName() + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    ix.write(out);
                }
                if (!tmp.renameTo(cached)) tmp.delete();
            }
            return ix;
        }
    }

    private String fileNameOf(Uri uri) {
        int i = uris.indexOf(uri);
        return i >= 0 && i < names.size() ? names.get(i) : String.valueOf(uri);
    }

    private static String hash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 10; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            return Integer.toHexString(s.hashCode());
        }
    }

    /** With the index of the file known (or known to be missing): the player on the file at {@code pendingMs}. */
    private void open() {
        Mp3Index ix = index();
        boolean resolved = false;
        if (pending != null && ix != null) {   // the length is known: no need to wait for the player
            Relative r = pending.settle(ix.durationMs(), uris.size());
            file = r.file;
            pendingMs = r.isDone() ? r.ms() : 0;
            pending = r.isDone() ? null : r;
            if (pending != null) {   // a short file: the rest of the distance is in the next one
                prepare();
                return;
            }
            resolved = true;
        }
        MediaPlayer player = new MediaPlayer();
        mp = player;
        player.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK);   // the CPU stays on with the screen off
        player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
        player.setOnPreparedListener(p -> {
            if (mp != p) return;
            prepared = true;
            boolean settled = false;
            if (pending != null) {   // a file without an index: the length is known only now
                Relative r = pending.settle(p.getDuration(), uris.size());
                if (!r.isDone()) {   // a short file: the rest of the distance is in the next one
                    file = r.file;
                    pendingMs = 0;
                    pending = r;
                    prepare();
                    return;
                }
                file = r.file;
                pendingMs = r.ms();
                pending = null;
                settled = true;
            }
            if (rollback) {   // the file of the jump plays: its place may be kept now
                rollback = false;
                settled = true;
            }
            long rest = pendingMs - baseMs;   // with an index: less than a frame
            if (rest > 0) {
                seeking = true;
                p.seekTo(rest, MediaPlayer.SEEK_CLOSEST);
            }
            if (settled) save();
            if (wantPlay && !lostTransient) start();
            changed();
        });
        player.setOnSeekCompleteListener(p -> { if (mp == p) seeking = false; });
        player.setOnCompletionListener(p -> {
            if (mp != p) return;
            if (file + 1 < uris.size()) {
                file++;
                pendingMs = 0;
                pending = null;
                prepare();
            } else {
                // The end of the book: the place stays at the end, Play starts from the beginning.
                pendingMs = duration();
                ended = true;
                wantPlay = false;
                release();
                abandonFocus();
                main.removeCallbacks(saver);
                prefs.edit().putInt(key + ".file", file).putLong(key + ".ms", pendingMs).apply();
            }
            changed();
        });
        player.setOnErrorListener((p, what, extra) -> {
            if (mp != p) return true;
            Log.e(TAG, "MediaPlayer error " + what + "/" + extra + " in " + fileName());
            if (!prepared && index() != null) {
                // The file does not open from the middle (not a plain file?): once more as it is
                Log.w(TAG, "playing " + fileName() + " without the frame index");
                indexed = null;
                prepare();
                return true;
            }
            pendingMs = ms();
            fail("Cannot play " + fileName() + " (" + what + "/" + extra + ")");
            return true;
        });
        try {
            if (ix != null) {
                pendingMs = Math.min(pendingMs, ix.durationMs());
                int frame = ix.startFrame(pendingMs);
                baseMs = ix.timeMs(frame);
                Log.d(TAG, "open " + fileName() + " at " + pendingMs + " ms: frame " + frame + " starts at " + baseMs + " ms");
                try (AssetFileDescriptor afd = app.getContentResolver().openAssetFileDescriptor(uris.get(file), "r")) {
                    if (afd == null) throw new IOException("no file descriptor");
                    long at = ix.offset(frame);
                    player.setDataSource(afd.getFileDescriptor(), afd.getStartOffset() + at, ix.audioEnd() - at);
                }
            } else {
                player.setDataSource(app, uris.get(file));
            }
            player.prepareAsync();
        } catch (Exception e) {
            Log.e(TAG, "open " + uris.get(file), e);
            if (ix != null) {
                // The file does not open from the middle: once more as it is, as when the player fails later
                Log.w(TAG, "playing " + fileName() + " without the frame index");
                indexed = null;
                if (resolved) save();
                prepare();
                return;
            }
            fail("Cannot open " + fileName() + ": " + e.getMessage());
            return;
        }
        if (resolved) save();
        changed();
    }

    /** The file cannot be played: stopped, with the jump that was waiting for it (it would never be settled). */
    private void fail(String message) {
        error = message;
        if (rollback) {   // the jump was never made: the place saved is still the one before it
            file = settledFile;
            pendingMs = settledMs;
            rollback = false;
        }
        pending = null;
        indexUri = null;   // a retry reads the file again (the failure may have been for a moment)
        indexed = null;
        wantPlay = false;
        release();
        abandonFocus();
        main.removeCallbacks(saver);
        save();   // the place gone back to: the jump may have kept an older one from being saved
        changed();
    }

    private void start() {
        try {
            mp.start();
            applySpeed();
            applyVolume();
        } catch (IllegalStateException e) {
            Log.w(TAG, "start", e);
        }
    }

    /** Only while playing: on some versions a speed set to a paused player starts it. */
    private void applySpeed() {
        if (mp == null || !prepared) return;
        try {
            if (mp.isPlaying()) mp.setPlaybackParams(new PlaybackParams().setSpeed(speed));
        } catch (IllegalStateException | IllegalArgumentException e) {
            Log.w(TAG, "speed", e);
        }
    }

    private void applyVolume() {
        if (mp == null || !prepared) return;
        float v = ducked ? 0.25f : 1f;
        try {
            mp.setVolume(v, v);
        } catch (IllegalStateException e) {
            Log.w(TAG, "volume", e);
        }
    }

    // ---------------------------------------------------------------- audio focus

    private boolean requestFocus() {
        if (focus == null) {
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setOnAudioFocusChangeListener(this::onFocus, main).build();
        }
        return audio.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonFocus() {
        ducked = false;
        if (focus != null) audio.abandonAudioFocusRequest(focus);
    }

    private void onFocus(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_GAIN:
                ducked = false;
                applyVolume();
                if (lostTransient && wantPlay) {
                    lostTransient = false;
                    if (mp != null && prepared) start();
                    main.removeCallbacks(saver);
                    main.postDelayed(saver, SAVE_MS);
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                ducked = true;
                applyVolume();
                return;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                if (wantPlay && !lostTransient) {
                    lostTransient = true;
                    if (mp != null && prepared) {
                        try {
                            mp.pause();
                        } catch (IllegalStateException e) {
                            Log.w(TAG, "pause", e);
                        }
                    }
                    save();
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS:
                pause();
                return;
            default:
                return;
        }
        changed();
    }
}
