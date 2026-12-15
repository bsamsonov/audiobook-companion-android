package com.bvs.audiobookcompanion;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.service.notification.NotificationListenerService;
import android.util.Log;

/**
 * What is playing now. Android tells it only to apps with access to notifications, and that needs a listener service.
 * The service itself does nothing: the manifest asks the system to send it no notifications at all.
 */
public final class BookAccess extends NotificationListenerService {
    static ComponentName component(Context c) { return new ComponentName(c, BookAccess.class); }

    static boolean granted(Context c) {
        return c.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(component(c));
    }

    /** Null when nothing plays, "" when the player tells nothing or there is no access. */
    static String playing(Context c) {
        if (!granted(c)) return "";
        String playing = null;
        try {
            for (MediaController m : c.getSystemService(MediaSessionManager.class).getActiveSessions(component(c))) {
                PlaybackState state = m.getPlaybackState();
                if (state == null || state.getState() != PlaybackState.STATE_PLAYING
                        && state.getState() != PlaybackState.STATE_BUFFERING) continue;
                // Cast to another device: it can't be what is captured here.
                MediaController.PlaybackInfo info = m.getPlaybackInfo();
                if (info == null || info.getPlaybackType() != MediaController.PlaybackInfo.PLAYBACK_TYPE_LOCAL) continue;
                playing = "";
                MediaMetadata d = m.getMetadata();
                if (d == null) continue;
                String title = d.getString(MediaMetadata.METADATA_KEY_TITLE);
                if (title == null || title.isBlank()) title = d.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
                String book = BookTitle.of(title, d.getString(MediaMetadata.METADATA_KEY_ALBUM),
                        d.getString(MediaMetadata.METADATA_KEY_ARTIST));
                if (!book.isEmpty()) return book;
            }
        } catch (RuntimeException e) {   // the access may be taken away between the check and the call
            Log.w("AbCompanion", "title of the book", e);
        }
        // Sound without a media session (a voice message) is not told from a pause: the sound outlives the state for a
        // moment, and that is when the owner taps a word.
        return playing;
    }
}
