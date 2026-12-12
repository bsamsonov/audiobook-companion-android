package com.bvs.audiobookcompanion;

import android.content.Context;
import android.media.AudioManager;
import android.os.SystemClock;
import android.view.KeyEvent;

/** Pauses whatever plays now and lets it go on. Media keys need no permission; they go to the last player heard. */
final class Player {
    /** The player needs a moment to obey: until it does, but no longer than this, the state is the one asked for. */
    static final long SETTLE_MS = 1500;

    private final AudioManager audio;
    /** Paused by {@link #pause}, so {@link #resume} may start it. */
    private boolean paused;
    private boolean asked;
    private long askedAt = -SETTLE_MS;
    /** Seen in another state than {@link #asked} since then. If not, it may be yet to obey the request before. */
    private boolean differed;

    Player(Context c) { audio = c.getSystemService(AudioManager.class); }

    boolean playing() {
        boolean active = audio.isMusicActive();
        if (active != asked) differed = true;
        else if (differed) askedAt = -SETTLE_MS;   // obeyed: from here on somebody else may pause or start it
        return SystemClock.elapsedRealtime() - askedAt < SETTLE_MS ? asked : active;
    }

    /** The owner's own button: what he paused only he starts again. */
    void toggle() {
        paused = false;
        ask(!playing());
    }

    void pause() {
        if (!playing()) return;   // paused by the owner: then it is not ours to resume either
        paused = true;
        ask(false);
    }

    /** Only what {@link #pause} has paused. */
    void resume() {
        if (!paused) return;
        paused = false;
        ask(true);
    }

    private void ask(boolean play) {
        if (playing() == play) return;   // somebody else has done it already
        asked = play;
        differed = audio.isMusicActive() != play;
        askedAt = SystemClock.elapsedRealtime();
        int key = play ? KeyEvent.KEYCODE_MEDIA_PLAY : KeyEvent.KEYCODE_MEDIA_PAUSE;
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
        audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
    }
}
