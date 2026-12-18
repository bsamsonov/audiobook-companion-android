package com.bvs.audiobookcompanion;

import android.app.AlarmManager;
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
import android.graphics.drawable.Icon;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;

/**
 * Keeps the book playing when the screen is off: a foreground service with a media notification and a media session
 * (headset buttons, the lock screen). The sound itself is in {@link ReadAlongPlayer}.
 */
public class ReadAlongService extends Service {
    private static final String CHANNEL = "readalong";
    private static final int ID = 2;
    private static final String ACTION_TOGGLE = "toggle", ACTION_BACK = "back", ACTION_FORWARD = "forward";
    /** Paused for so long: the service goes away, the notification and the media session with it. */
    private static final long IDLE_MS = 10 * 60_000;

    private ReadAlongPlayer player;
    private MediaSession session;
    private boolean foreground;
    /** Has played (or been asked to) since it started: a service started only for a refused Play goes away at once. */
    private boolean played;
    private int lastStart;
    private final Handler main = new Handler(Looper.getMainLooper());
    /**
     * The idle alarm now set, null if none. An alarm, not a Handler: the uptime clock of a Handler stands still while the phone
     * sleeps. A new listener for each alarm: cancel() cannot take back a call already on its way, and a stale one must do nothing.
     */
    private AlarmManager.OnAlarmListener idle;
    private final ReadAlongPlayer.Listener listener = this::update;
    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { player.pause(); }
    };

    @Override public void onCreate() {
        super.onCreate();
        player = ReadAlongPlayer.get(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.read_along),
                NotificationManager.IMPORTANCE_LOW));
        session = new MediaSession(this, "ReadAlong");
        session.setCallback(new MediaSession.Callback() {
            // The start from the background is allowed only for a foreground service: it must be one before the player asks for the focus
            @Override public void onPlay() {
                goForeground();
                player.play();
            }
            @Override public void onPause() { player.pause(); }
            @Override public void onSkipToNext() { player.skip(1); }
            @Override public void onSkipToPrevious() { player.skip(-1); }
            @Override public void onSeekTo(long pos) { player.seek(player.file(), pos); }
        });
        session.setActive(true);
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), Context.RECEIVER_NOT_EXPORTED);
        player.addListener(listener);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        lastStart = startId;
        String action = intent == null ? null : intent.getAction();
        // startForegroundService() must be answered at once, whatever the player says; before the player asks for the focus
        goForeground();
        if (!player.loaded()) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            foreground = false;
            stopSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_TOGGLE.equals(action)) player.toggle();
        else if (ACTION_BACK.equals(action)) player.skip(-1);
        else if (ACTION_FORWARD.equals(action)) player.skip(1);
        update();
        return START_NOT_STICKY;
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        cancelIdle();
        player.removeListener(listener);
        unregisterReceiver(noisy);
        session.release();
        getSystemService(NotificationManager.class).cancel(ID);
        super.onDestroy();
    }

    private void goForeground() {
        if (foreground) return;
        foreground = true;
        startForeground(ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
    }

    /** Leaves the foreground and stops, unless a start came after the last one seen (it brings the service back to the foreground). */
    private void retire() {
        cancelIdle();
        stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
        getSystemService(NotificationManager.class).cancel(ID);
        stopSelf(lastStart);
    }

    private void cancelIdle() {
        if (idle == null) return;
        AlarmManager.OnAlarmListener a = idle;
        idle = null;
        getSystemService(AlarmManager.class).cancel(a);
    }

    private void armIdle() {
        AlarmManager.OnAlarmListener alarm = new AlarmManager.OnAlarmListener() {
            @Override public void onAlarm() {
                if (idle != this || player.playing() || player.wanted()) return;
                idle = null;
                retire();
            }
        };
        idle = alarm;
        // Inexact and without a wakeup: a sleeping phone shows nothing, the notification goes when it wakes after the time
        getSystemService(AlarmManager.class).set(AlarmManager.ELAPSED_REALTIME, SystemClock.elapsedRealtime() + IDLE_MS,
                "readalong-idle", alarm, main);
    }

    private void update() {
        if (!player.loaded()) {
            // No book: nothing to show, nothing to keep alive
            cancelIdle();
            stopForeground(STOP_FOREGROUND_REMOVE);
            foreground = false;
            getSystemService(NotificationManager.class).cancel(ID);
            session.setActive(false);
            stopSelf();
            return;
        }
        boolean playing = player.playing();
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, player.title())
                .putString(MediaMetadata.METADATA_KEY_ARTIST, player.fileName())
                .putLong(MediaMetadata.METADATA_KEY_DURATION, player.duration()).build());
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE
                        | PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, player.ms(), playing ? player.speed() : 0f)
                .build());
        cancelIdle();
        if (playing || player.wanted()) {
            played = true;
            goForeground();
        } else if (!played && player.refused()) {
            // Started for a Play that did not get the audio focus: nothing to keep
            retire();
            return;
        } else {
            // Paused: still in the foreground. Out of it the system stops an idle app's service within a minute or so, and from
            // Android 12 on it could not be let back in from the background: no Play from the notification or a headset.
            played = true;
            armIdle();
        }
        getSystemService(NotificationManager.class).notify(ID, notification());
    }

    private Notification notification() {
        boolean playing = player.playing();
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, ReadAlongActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Action back = action(R.drawable.back, getString(R.string.sentence_back), ACTION_BACK);
        Notification.Action toggle = playing
                ? action(R.drawable.pause, getString(R.string.pause), ACTION_TOGGLE)
                : action(R.drawable.play, getString(R.string.play), ACTION_TOGGLE);
        Notification.Action forward = action(R.drawable.forward, getString(R.string.sentence_forward), ACTION_FORWARD);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.play)
                .setContentTitle(player.title().isEmpty() ? getString(R.string.read_along) : player.title())
                .setContentText(player.fileName())
                .setContentIntent(open)
                .setOngoing(playing)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(back).addAction(toggle).addAction(forward)
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
                .build();
    }

    private Notification.Action action(int icon, String title, String name) {
        PendingIntent intent = PendingIntent.getForegroundService(this, name.hashCode(),
                new Intent(this, ReadAlongService.class).setAction(name), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), title, intent).build();
    }
}
