package com.bvs.audiobookcompanion;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.LongSupplier;

/** events.jsonl of a run: one object per line, "t" = audio time in ms, "e" = event, "w" = wall clock. */
final class EventLog {
    private final Writer out;
    private final LongSupplier clock;

    EventLog(File f, LongSupplier clock) throws IOException {
        out = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8);
        this.clock = clock;
    }

    /** {@code kv}: key, value, key, value... Flushed at once: the process may be killed. */
    synchronized void add(String event, Object... kv) {
        try {
            JSONObject o = new JSONObject().put("t", clock.getAsLong()).put("e", event).put("w", System.currentTimeMillis());
            for (int i = 0; i + 1 < kv.length; i += 2) {
                Object v = kv[i + 1];
                o.put((String) kv[i], v instanceof List ? new JSONArray((List<?>) v) : v);
            }
            out.write(o.toString());
            out.write('\n');
            out.flush();
            // No book text in logcat, only event names.
            if (!event.equals("level") && !event.equals("partial")) Log.d("AbCompanion", event + " t=" + o.getLong("t"));
        } catch (JSONException | IOException e) {
            Log.w("AbCompanion", "event not written: " + e);
        }
    }

    synchronized void close() {
        try { out.close(); } catch (IOException ignored) {}
    }
}
