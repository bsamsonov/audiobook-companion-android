package com.bvs.audiobookcompanion;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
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

import java.util.ArrayList;
import java.util.List;

/**
 * The audio files of one book played one after another by the platform MediaPlayer. One for the process, main thread only:
 * the screen asks it directly, the {@link ReadAlongService} only shows it in the notification and on the lock screen.
 * The place (file, ms) of every book is kept in the preferences.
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
    /** The file in the player (or being prepared) and the place in it that is yet to be reached. */
    private int file;
    private long pendingMs;
    /** Set: the place is given relative to a file whose length is not known yet; the jumps made meanwhile add up in it. */
    private Relative pending;
    /** What the owner wants; the player may be unable to do it yet (preparing) or for a while (a call). */
    private boolean wantPlay;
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
    int file() { return file; }

    long ms() {
        if (mp != null && prepared && !seeking) {
            try {
                return mp.getCurrentPosition();
            } catch (IllegalStateException e) {
                return pendingMs;
            }
        }
        return pendingMs;
    }

    /** 0 until the file is prepared. */
    long duration() {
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
        if (!requestFocus()) {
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
        if (f == file && mp != null && prepared) {
            try {
                pendingMs = ms;
                seeking = true;
                mp.seekTo(ms, MediaPlayer.SEEK_CLOSEST);
            } catch (IllegalStateException e) {
                Log.w(TAG, "seek", e);
            }
        } else {
            file = f;
            pendingMs = ms;
            prepare();
        }
        save();
        changed();
    }

    /** Opens the file of {@code r} and goes to the place when its length is known (see {@link #onPrepared}). */
    private void seekRelative(Relative r) {
        ended = false;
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
        long target = ms() + delta;
        if (target < 0 && file > 0) {
            seekRelative(Relative.of(file - 1, true, -target));
        } else if (duration() > 0 && target > duration() && file + 1 < uris.size()) {
            seekRelative(Relative.of(file + 1, false, target - duration()));
        } else {
            seek(file, Math.max(0, target));
        }
    }

    /** The headset's next and previous. */
    void skip(int direction) {
        if (skipper != null) skipper.skip(direction);
        else seekBy(direction * JUMP_MS);
    }

    void setSpeed(float s) {
        speed = s;
        prefs.edit().putFloat("speed", s).apply();
        applySpeed();
        changed();
    }

    void save() {
        if (!loaded() || pending != null) return;   // the place is not known yet; it is saved when it is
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

    /** Opens the current file at {@code pendingMs}; it starts when ready if the owner wants it. */
    private void prepare() {
        release();
        if (!loaded()) return;
        MediaPlayer player = new MediaPlayer();
        mp = player;
        player.setWakeMode(app, PowerManager.PARTIAL_WAKE_LOCK);   // the CPU stays on with the screen off
        player.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
        player.setOnPreparedListener(p -> {
            if (mp != p) return;
            prepared = true;
            boolean resolved = false;
            if (pending != null) {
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
                resolved = true;
            }
            if (pendingMs > 0) {
                seeking = true;
                p.seekTo(pendingMs, MediaPlayer.SEEK_CLOSEST);
            }
            if (resolved) save();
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
            error = "Cannot play " + fileName() + " (" + what + "/" + extra + ")";
            pendingMs = ms();
            wantPlay = false;
            release();
            abandonFocus();
            main.removeCallbacks(saver);
            changed();
            return true;
        });
        try {
            player.setDataSource(app, uris.get(file));
            player.prepareAsync();
        } catch (Exception e) {
            Log.e(TAG, "open " + uris.get(file), e);
            error = "Cannot open " + fileName() + ": " + e.getMessage();
            wantPlay = false;
            release();
            abandonFocus();
            main.removeCallbacks(saver);
            changed();
        }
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
