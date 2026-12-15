package com.bvs.audiobookcompanion;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognitionSupport;
import android.speech.RecognitionSupportCallback;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the on-device recognizer running on the sound of an {@link AudioPump} for as long as needed.
 * An ordinary (not segmented) session with our own audio survives pauses and lasts for minutes; when it
 * ends anyway, a new one starts and first gets the last seconds of sound again, so that no word is lost;
 * {@link OverlapFilter} removes what both sessions heard.
 * Main thread only.
 */
final class Engine implements PhraseTracker.Sink {

    interface Listener {
        void onProgress(String text);
        void onPhrase(String text);
        void onLanguageUnavailable(String language);
        /** The engine can't work at all (no model, no permission). */
        void onFatal(String reason);
    }

    private static final long CHECK_MS = 1000;
    private static final long READY_TIMEOUT_MS = 5000;
    /** Loud sound for this long without a single result: the session is stuck. */
    private static final int STALL_SECONDS = 20;
    private static final int LOUD_RMS = 200;
    /**
     * How far before the last partial result a new session starts listening. A word shows up in a partial
     * result ~0.7 s after being spoken, sometimes later; the margin costs nothing, repeats are removed.
     */
    private static final long REPLAY_MARGIN_MS = 4000;
    /** A session works through the repeated sound at least this many times faster than it plays (measured: over 10). */
    private static final int CATCH_UP_SPEED = 5;
    private static final long FINISH_TIMEOUT_MS = 2000;

    private final Context context;
    private final AudioPump pump;
    private final EventLog log;
    private final Listener listener;
    private String language;
    private final boolean formatting;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final PhraseTracker phrases = new PhraseTracker(this);
    private final OverlapFilter overlap = new OverlapFilter();
    private final LanguageSwitch languageSwitch = new LanguageSwitch();

    private SpeechRecognizer recognizer;
    private Session session;
    private boolean running;
    /** Not null while {@link #finish} waits for the last phrase. */
    private Runnable done;
    /** The phrase in progress as the engine gave it. */
    private String shown = "";
    private boolean wasBroken;
    private boolean ready;
    private int sessions;
    private int failures;
    private int loudSeconds;
    /** Audio time up to which the sound is already text, or will be in a moment. */
    private long covered;
    /** Audio time when the session began to listen and where the sound it got began. */
    private long sessionStart, sessionFrom;

    Engine(Context context, AudioPump pump, EventLog log, String language, boolean formatting, Listener listener) {
        this.context = context;
        this.pump = pump;
        this.log = log;
        this.language = language;
        this.formatting = formatting;
        this.listener = listener;
    }

    void start() {
        running = true;
        logSupport();
        begin();
    }

    /** Ends the sound, waits for the last phrase (up to 2 s), then calls {@code done}. */
    void finish(Runnable done) {
        pump.stop();
        if (!running) { done.run(); return; }
        running = false;
        this.done = done;
        handler.removeCallbacksAndMessages(null);
        if (session == null || !ready) complete();
        else handler.postDelayed(this::complete, FINISH_TIMEOUT_MS);
    }

    private void complete() {
        Runnable d = done;
        done = null;
        abort();
        d.run();
    }

    /** Stops at once; the phrase in progress becomes final as shown. */
    void abort() {
        running = false;
        done = null;
        handler.removeCallbacksAndMessages(null);
        phrases.sessionFailed(SystemClock.elapsedRealtime());   // no effect if the result came
        phrase(overlap.flush());
        drop();
    }

    /** Called about once a second with the loudness of the sound. */
    void onLevel(int rms) {
        if (!running || !ready) { loudSeconds = 0; return; }
        if (rms < LOUD_RMS) return;
        if (++loudSeconds >= STALL_SECONDS) {
            log.add("stall");
            endSession(100);
        }
    }

    /** Another language from the settings: the session ends as after a stall, the next one listens in the new language. */
    void setLanguage(String language) {
        if (!running || language.equals(this.language)) return;
        endSession(100);
        languageSwitch.switchedFrom(this.language);
        changeLanguage(language);
        log.add("language", "language", language);
    }

    String language() { return language; }

    private void changeLanguage(String language) {
        // Words held for overlap matching still belong to the old language.
        phrase(overlap.flush());
        this.language = language;
    }

    /** The same as a failure of the session. */
    void restartForTest() {
        if (!running) return;
        log.add("restart_test");
        endSession(100);
    }

    /** The sound is back after a pause: the player may have rewound, the words may come again. */
    void onResume(long pausedMs) {
        log.add("resume", "paused", pausedMs);
        phrase(overlap.arm(shown));
        listener.onProgress(overlap.progress(shown));   // without the words given out
    }

    // ---------------------------------------------------------------- sessions

    private void begin() {
        if (!running) return;
        // A new recognizer per session: an old session may still report an error after its result.
        drop();
        recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context);
        session = new Session();
        recognizer.setRecognitionListener(session);
        // The new recognizer needs a moment: started at once it fails with SERVER_DISCONNECTED.
        handler.postDelayed(this::listen, 100);
    }

    private void listen() {
        if (!running) return;
        ParcelFileDescriptor pfd;
        try {
            pfd = pump.newSession(covered - REPLAY_MARGIN_MS);
        } catch (IOException e) {
            log.add("pipe_failed", "error", String.valueOf(e.getMessage()));
            restart(1000);
            return;
        }
        loudSeconds = 0;
        wasBroken = false;
        phrases.sessionStart(true);
        if (sessions > 0) phrase(overlap.arm(""));
        log.add("session", "n", ++sessions, "from", covered);
        recognizer.startListening(intent(pfd));
        handler.postDelayed(readyTimeout, READY_TIMEOUT_MS);
        handler.postDelayed(check, CHECK_MS);
    }

    private final Runnable readyTimeout = this::notReady;

    private void notReady() {
        log.add("not_ready");
        endSession(500);
    }

    private final Runnable check = this::check;

    private void check() {
        // The engine closes the pipe a moment before its last result: give it one more check.
        if (pump.isBlocked() || pump.isBroken() && wasBroken) {
            log.add(pump.isBlocked() ? "pipe_full" : "pipe_closed");
            endSession(100);
        } else {
            wasBroken = pump.isBroken();
            handler.postDelayed(check, CHECK_MS);
        }
    }

    /** The session is over: what is shown becomes a phrase, a new session starts. */
    private void endSession(long delayMs) {
        phrases.sessionFailed(SystemClock.elapsedRealtime());
        restart(delayMs);
    }

    private void restart(long delayMs) {
        if (done != null) complete();   // nothing more to wait for
        if (!running) return;
        drop();   // a late result of the old session must not count as text of the new one
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(this::begin, delayMs);
    }

    private void drop() {
        session = null;
        ready = false;
        pump.closeSession();
        if (recognizer != null) {
            recognizer.cancel();
            recognizer.destroy();
            recognizer = null;
        }
    }

    private Intent intent(ParcelFileDescriptor pfd) {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, language);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_MASK_OFFENSIVE_WORDS, false);   // the text of the book as it is
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.getPackageName());
        if (formatting) {
            i.putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY);
        }
        if (pfd != null) {
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, pfd);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, AudioPump.RATE);
        }
        return i;
    }

    private void logSupport() {
        SpeechRecognizer r = SpeechRecognizer.createOnDeviceSpeechRecognizer(context);
        r.checkRecognitionSupport(intent(null), context.getMainExecutor(), new RecognitionSupportCallback() {
            @Override public void onSupportResult(RecognitionSupport s) {
                log.add("support", "installed", s.getInstalledOnDeviceLanguages().toString(),
                        "pending", s.getPendingOnDeviceLanguages().toString());
                r.destroy();
            }
            @Override public void onError(int error) {
                log.add("support", "error", errorName(error));
                r.destroy();
            }
        });
    }

    // ---------------------------------------------------------------- PhraseTracker.Sink

    @Override public void compose(String text) {
        shown = text;
        listener.onProgress(overlap.progress(text));
    }

    @Override public boolean commit(String text) {
        shown = "";
        int removed = overlap.removed;
        String fresh = overlap.finished(text);
        if (overlap.removed > removed) log.add("repeat", "words", overlap.removed - removed, "text", text);
        else if (PhraseTracker.blank(fresh) && !PhraseTracker.blank(text)) log.add("held", "text", text);
        phrase(fresh);
        listener.onProgress("");
        return true;
    }

    private void phrase(String text) {
        if (PhraseTracker.blank(text)) return;
        log.add("phrase", "text", text);
        listener.onPhrase(text);
    }

    // ---------------------------------------------------------------- recognizer events

    /** Events of one recognizer; ignored once it is replaced. */
    private final class Session implements RecognitionListener {
        private boolean stale() { return session != this; }

        @Override public void onReadyForSpeech(Bundle b) {
            if (stale()) return;
            languageSwitch.sessionReady();
            ready = true;
            sessionStart = pump.now();   // until now nobody was reading the repeated sound
            sessionFrom = pump.sessionFrom();
            handler.removeCallbacks(readyTimeout);
            pump.engineReady();
            log.add("ready");
        }

        @Override public void onPartialResults(Bundle b) {
            if (stale()) return;
            List<String> hyps = hypotheses(b);
            if (hyps.isEmpty() || PhraseTracker.blank(hyps.get(0))) return;
            loudSeconds = 0;
            failures = 0;
            // The first partials are about the repeated sound: if this session fails too, the next one needs it again.
            long now = pump.now();
            covered = Math.max(covered, Math.min(now, sessionFrom + (now - sessionStart) * CATCH_UP_SPEED));
            log.add("partial", "hyps", hyps);
            phrases.partial(hyps, SystemClock.elapsedRealtime());
        }

        @Override public void onResults(Bundle b) {
            if (stale()) return;
            List<String> hyps = hypotheses(b);
            log.add("results", "hyps", hyps);
            phrases.result(hyps.isEmpty() ? "" : hyps.get(0), true, SystemClock.elapsedRealtime());
            restart(100);
        }

        @Override public void onError(int error) {
            if (stale()) return;
            log.add("error", "name", errorName(error), "pending", phrases.hasPending());
            boolean languageError = error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED
                    || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE;
            String fallback = running && languageError ? languageSwitch.takeFallback() : null;
            if ((languageError && fallback == null)
                    || error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                if (done != null) { complete(); return; }
                abort();
                listener.onFatal(errorName(error));
                return;
            }
            endSession(Math.min(100L << Math.min(failures++, 5), 3000));
            if (fallback != null) {
                String unavailable = language;
                changeLanguage(fallback);
                log.add("language_back", "from", unavailable, "to", fallback);
                listener.onLanguageUnavailable(unavailable);
            }
        }

        @Override public void onEndOfSpeech() {
            if (stale()) return;
            log.add("eos");
            phrases.endOfSpeech(SystemClock.elapsedRealtime());
        }

        @Override public void onSegmentResults(Bundle b) { if (!stale()) log.add("segment", "hyps", hypotheses(b)); }
        @Override public void onEndOfSegmentedSession() { if (!stale()) log.add("segments_end"); }
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float v) {}
        @Override public void onBufferReceived(byte[] b) {}
        @Override public void onEvent(int t, Bundle b) {}
    }

    private static List<String> hypotheses(Bundle b) {
        ArrayList<String> l = b == null ? null : b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return l == null ? new ArrayList<>() : l;
    }

    private static String errorName(int e) {
        switch (e) {
            case SpeechRecognizer.ERROR_AUDIO: return "AUDIO";
            case SpeechRecognizer.ERROR_CLIENT: return "CLIENT";
            case SpeechRecognizer.ERROR_SERVER: return "SERVER";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "SPEECH_TIMEOUT";
            case SpeechRecognizer.ERROR_NO_MATCH: return "NO_MATCH";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "RECOGNIZER_BUSY";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "INSUFFICIENT_PERMISSIONS";
            case SpeechRecognizer.ERROR_TOO_MANY_REQUESTS: return "TOO_MANY_REQUESTS";
            case SpeechRecognizer.ERROR_SERVER_DISCONNECTED: return "SERVER_DISCONNECTED";
            case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED: return "LANGUAGE_NOT_SUPPORTED";
            case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE: return "LANGUAGE_UNAVAILABLE";
            default: return "ERROR_" + e;
        }
    }
}
