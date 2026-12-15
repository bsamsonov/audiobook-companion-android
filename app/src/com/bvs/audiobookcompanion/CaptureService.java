package com.bvs.audiobookcompanion;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * One run: captured playback (or a test file) -> on-device recognizer -> text on the screen.
 * Finished phrases go to the {@link FeedStore}, events.jsonl for debugging to
 * Android/data/(package)/files/(run id)/.
 */
public class CaptureService extends Service implements AudioPump.Listener, Engine.Listener {
    /** Another language in the settings: the run goes on in it. A field, as the preferences keep their listeners weakly. */
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener languageWatch = (p, key) -> {
        if (!PREF_LANGUAGE.equals(key) || this.engine == null) return;
        this.engine.setLanguage(p.getString(PREF_LANGUAGE, DEFAULT_LANGUAGE));
        language = this.engine.language();
    };

    private static final String TAG = "AbCompanion";
    private static final String CHANNEL = "capture";
    static final String ACTION_STOP = "stop";
    private static final String STOP_BUTTON = "stop button";
    static final String EXTRA_RESULT = "result";
    static final String EXTRA_DATA = "data";
    /** Name of a 16 kHz mono 16-bit WAV in the files directory: recognized instead of a capture. */
    static final String EXTRA_FILE = "file";
    static final String PREF_LANGUAGE = "language", DEFAULT_LANGUAGE = "en-US";
    static final String EXTRA_FORMATTING = "formatting";
    /** Save the sound too (115 MB an hour): for comparing with another recognizer. */
    static final String EXTRA_WAV = "wav";
    /** For tests: a new recognition session every so many seconds, and one more while it is still catching up. */
    static final String EXTRA_RESTART = "restart";
    private static final int RESTART_AGAIN_SECONDS = 2;
    private static final int KEEP_RUNS = 30;
    /** Nothing is playing for so long: the owner has finished, don't drain the battery. */
    private static final int SILENT_SECONDS = 30 * 60;

    /** What the activity shows; main thread only. */
    static String progress = "";
    /** Title of what is being recognized, "" if unknown. */
    static String source = "";
    /** Recognition language of the live phrase. */
    static String language = "";
    /** Why the run has ended by itself or could not begin; "" while it goes on and after the Stop button. */
    static String message = "";
    static boolean active;
    /** Still {@link #active}: the last phrase is awaited. */
    static boolean stopping;
    static Runnable onChange;

    private static FeedStore feed;

    /** The feed of the whole process: the activity shows it without a run too. */
    static synchronized FeedStore feed(Context c) throws IOException {
        if (feed == null) feed = new FeedStore(new File(c.getExternalFilesDir(null), "feed.tsv"));
        return feed;
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private AudioPump pump;
    private Engine engine;
    private EventLog log;
    private MediaProjection projection;
    private PowerManager.WakeLock wakeLock;
    private String run;
    /** A run on a file: its name is the title. */
    private boolean fromFile;
    /** {@link #source} is already that of the phrase being recognized. */
    private boolean bookFound;
    private int silentSeconds;
    private int restartEvery;
    private int seconds;
    private int lastStartId;
    private boolean watching;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        lastStartId = startId;
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            if (active) finish(STOP_BUTTON);
            else stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (active) return START_NOT_STICKY;
        String file = intent.getStringExtra(EXTRA_FILE);
        active = true;   // before anything can fail: finish() does nothing without it
        stopping = false;
        try {
            // The projection can be taken only after the service is in the foreground with this type.
            startForeground(1, notification(), file == null ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    : ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            begin(intent, file);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "start failed", e);
            finish("start failed: " + e.getMessage());
        }
        return START_NOT_STICKY;
    }

    private void begin(Intent intent, String file) throws IOException {
        silentSeconds = 0;
        seconds = 0;
        restartEvery = intent.getIntExtra(EXTRA_RESTART, 0);
        progress = "";
        feed(this);
        // Any app can name the file: only a file of our own folder, checked before a new run pushes out an old one.
        File input = file == null ? null : new File(getExternalFilesDir(null), file);
        if (input != null && !(input.getName().equals(file) && input.isFile())) throw new IOException("no such file: " + file);
        String id = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        File dir = new File(getExternalFilesDir(null), id);
        if (!dir.mkdirs()) throw new IOException("can't create " + dir);
        run = id;
        source = file == null ? "" : file;
        fromFile = file != null;
        bookFound = false;
        deleteOldRuns();
        pump = new AudioPump(this);
        log = new EventLog(new File(dir, "events.jsonl"), pump::now);
        boolean formatting = intent.getBooleanExtra(EXTRA_FORMATTING, true);
        // A change in the settings reaches the run at once, see languageWatch.
        language = SettingsActivity.language(this);
        log.add("start", "source", file == null ? "capture" : file, "formatting", formatting, "language", language,
                "battery_uah", charge());
        findBook();
        wakeLock = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "abcompanion:run");
        wakeLock.acquire();   // released in release(), which onDestroy() calls too
        watch();

        File wav = intent.getBooleanExtra(EXTRA_WAV, false) ? new File(dir, "audio.wav") : null;
        if (file == null) {
            pump.start(captureRecord(intent), wav);
        } else {
            InputStream in = new FileInputStream(input);
            in.skipNBytes(44);
            pump.start(in, wav);
        }
        engine = new Engine(this, pump, log, language, formatting, this);
        engine.start();
        getSharedPreferences(WordCard.PREFS, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(languageWatch);
        message = "";
        changed();
    }

    private AudioRecord captureRecord(Intent intent) throws IOException {
        Intent data = intent.getParcelableExtra(EXTRA_DATA, Intent.class);
        projection = getSystemService(MediaProjectionManager.class)
                .getMediaProjection(intent.getIntExtra(EXTRA_RESULT, Activity.RESULT_CANCELED), data);
        MediaProjection mine = projection;
        projection.registerCallback(new MediaProjection.Callback() {
            // Comes after our own stop() too, when the next run may already be on.
            @Override public void onStop() { if (projection == mine) finish("projection stopped by the system"); }
        }, handler);
        // No VirtualDisplay: Android 16 then keeps the projection alive when the screen locks.
        AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(getApplicationInfo().uid)
                .build();
        AudioRecord rec = new AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(config)
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(AudioPump.RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
                .setBufferSizeInBytes(AudioPump.RATE * 2 * 2)
                .build();
        if (rec.getState() != AudioRecord.STATE_INITIALIZED) {
            rec.release();
            throw new IOException("AudioRecord not initialized");
        }
        return rec;
    }

    /** Ends the run; the last phrase is still awaited. */
    private void finish(String reason) {
        if (stopping || !active) return;
        stopping = true;
        if (log != null) log.add("stop", "reason", reason, "battery_uah", charge());
        message = reason.equals(STOP_BUTTON) ? "" : getString(R.string.stopped, reason);
        changed();
        if (engine != null) engine.finish(this::release);
        else release();
    }

    private void release() {
        if (!active) return;
        active = false;
        stopping = false;
        if (pump != null) { pump.stop(); pump.closeSession(); }
        if (projection != null) projection.stop();
        if (watching) {
            unregisterReceiver(screen);
            getSystemService(AudioManager.class).unregisterAudioDeviceCallback(devices);
            watching = false;
        }
        getSharedPreferences(WordCard.PREFS, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(languageWatch);
        if (log != null) { log.add("end"); log.close(); }
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        pump = null;
        engine = null;
        projection = null;
        log = null;
        wakeLock = null;
        progress = "";
        language = "";
        changed();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf(lastStartId);   // a start that is already on its way survives
    }

    /** The system stops the service: no time to wait for the last phrase. */
    @Override public void onDestroy() {
        if (active) {
            if (log != null && !stopping) log.add("stop", "reason", "service destroyed", "battery_uah", charge());
            if (!stopping) message = getString(R.string.stopped_by_system);
            if (engine != null) engine.abort();
            release();
        }
        super.onDestroy();
    }

    private void deleteOldRuns() {
        File[] runs = getExternalFilesDir(null).listFiles((dir, name) -> name.matches("\\d{8}-\\d{6}"));
        if (runs == null || runs.length <= KEEP_RUNS) return;
        Arrays.sort(runs);
        for (File r : Arrays.copyOf(runs, runs.length - KEEP_RUNS)) {
            File[] files = r.listFiles();
            if (files != null) for (File f : files) f.delete();
            r.delete();
        }
    }

    // ---------------------------------------------------------------- what else happens on the phone

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = String.valueOf(i.getAction());
            if (log == null) return;
            log.add("screen", "state", a.substring(a.lastIndexOf('.') + 1), "locked", locked());
        }
    };

    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { log("added", added); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { log("removed", removed); }
        private void log(String what, AudioDeviceInfo[] list) {
            if (log == null) return;   // a call that was already on its way when the run ended
            StringBuilder types = new StringBuilder();
            for (AudioDeviceInfo d : list) if (d.isSink()) types.append(d.getType()).append(' ');
            if (types.length() > 0) log.add("outputs", what, types.toString().trim());
        }
    };

    private void watch() {
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        registerReceiver(screen, f, Context.RECEIVER_NOT_EXPORTED);
        getSystemService(AudioManager.class).registerAudioDeviceCallback(devices, handler);
        watching = true;
    }

    private boolean locked() { return getSystemService(KeyguardManager.class).isKeyguardLocked(); }

    private int charge() {
        return getSystemService(BatteryManager.class).getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
    }

    // ---------------------------------------------------------------- AudioPump.Listener (pump thread)

    @Override public void onLevel(long t, int rms) {
        handler.post(() -> {
            if (stopping || engine == null) return;
            log.add("level", "rms", rms, "locked", locked());
            engine.onLevel(rms);
            int phase = restartEvery > 0 && ++seconds >= restartEvery ? seconds % restartEvery : -1;
            if (phase == 0 || phase == RESTART_AGAIN_SECONDS) engine.restartForTest();
            silentSeconds = rms == 0 ? silentSeconds + 1 : 0;
            if (silentSeconds >= SILENT_SECONDS) finish("nothing is playing");
        });
    }

    @Override public void onResume(long t, long pausedMs) {
        handler.post(() -> { if (!stopping && engine != null) engine.onResume(pausedMs); });
    }

    @Override public void onEnd(String reason) { handler.post(() -> finish(reason)); }

    // ---------------------------------------------------------------- Engine.Listener

    /** Asked once a phrase, at its start: the book of the words, and no calls to the player every second. */
    private void findBook() {
        if (fromFile) return;
        String book = BookAccess.playing(this);
        if (book == null || book.equals(source)) return;   // paused: the last known one stays
        source = book;
        log.add("book", "title", book);
    }

    @Override public void onProgress(String t) {
        if (t.isEmpty()) {
            bookFound = false;   // the phrase is over, given out or held back
        } else if (!bookFound) {
            findBook();
            bookFound = true;
        }
        progress = t;
        changed();
    }

    @Override public void onPhrase(String t) {
        // A phrase without any progress before it may be one held back since the last book: that title stays.
        if (!bookFound && source.isEmpty()) findBook();
        bookFound = false;
        try {
            feed(this).append(System.currentTimeMillis(), pump.now(), run, source, t.trim(), engine.language());
        } catch (IOException e) {
            Log.e(TAG, "phrase not saved", e);
            log.add("not_saved", "error", String.valueOf(e.getMessage()));
        }
        changed();
    }

    @Override public void onLanguageUnavailable(String unavailable) {
        language = engine.language();
        // The engine has already switched back, so languageWatch sees the same tag and does nothing.
        getSharedPreferences(WordCard.PREFS, MODE_PRIVATE).edit().putString(PREF_LANGUAGE, language).apply();
        Toast.makeText(this, getString(R.string.language_missing, SettingsActivity.name(unavailable)), Toast.LENGTH_SHORT)
                .show();
    }

    @Override public void onFatal(String reason) { finish("engine: " + reason); }

    private static void changed() { if (onChange != null) onChange.run(); }

    private Notification notification() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Transcription", NotificationManager.IMPORTANCE_LOW));
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, CaptureService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("Audiobook Companion")
                .setContentText("Transcribing the sound of other apps")
                .setContentIntent(open)
                .setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
