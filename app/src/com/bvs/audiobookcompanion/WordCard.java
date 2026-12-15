package com.bvs.audiobookcompanion;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The lower half of the screen: senses of the tapped word, marked in the feed above. The chosen senses (the first one unless
 * the owner taps others) go to Anki and to words.tsv. Main thread only; the dictionary and Anki work on their own.
 */
final class WordCard extends LinearLayout {
    static final int REQ_ANKI = 3;
    static final String PREFS = "settings";
    static final String PREF_DECK = "deck";
    static final String DEFAULT_DECK = "English::Audiobooks";
    private static final String TAG = "AbCompanion";
    private static final String EXPORT_NAME = "audiobook_words.tsv";
    private static final String TRANSLATOR = "com.google.android.apps.translate";

    /** One for the process: the dictionary file must not be unpacked by two threads. */
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static WordDict dict;   // worker only

    private final Activity activity;
    private final Runnable onClosed;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** For the bar at the bottom of the screen, shown together with the card. */
    final LinearLayout buttons;
    private final TextView title;
    private final LinearLayout senses;
    private final ScrollView scroll;
    private final Button add;

    private Words words;
    private String sentence = "";
    private String source = "";
    /** Chosen senses and the headword they belong to. */
    private final List<WordDict.Sense> chosen = new ArrayList<>();
    private WordDict.Entry entry;
    private boolean ankiAvailable, fileOnly;
    /** A selected phrase the dictionary does not have: only the translator can handle it. */
    private boolean unknownPhrase;
    private final Map<WordDict.Sense, View> rows = new LinkedHashMap<>();

    WordCard(Activity activity, Runnable onClosed) {
        super(activity);
        this.activity = activity;
        this.onClosed = onClosed;
        setOrientation(VERTICAL);
        setPadding(dp(20), dp(4), dp(8), 0);
        android.graphics.drawable.GradientDrawable back = Ui.rounded(activity, R.color.surface, 0);
        float r = dp(20);
        back.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        setBackground(back);
        setElevation(dp(12));
        setClickable(true);   // taps between the rows must not reach the feed below
        setVisibility(GONE);

        title = text(20);
        LinearLayout top = new LinearLayout(activity);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(title, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        Button translator = Ui.button(activity, false);
        translator.setText(R.string.translator);
        translator.setOnClickListener(v -> translate());
        top.addView(translator, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        addView(top);
        senses = new LinearLayout(activity);
        senses.setOrientation(VERTICAL);
        scroll = new ScrollView(activity);
        scroll.setScrollbarFadingEnabled(false);   // there is more below
        Ui.scrollbar(scroll, activity.getColor(R.color.text));
        scroll.setPadding(0, 0, dp(12), 0);
        scroll.addView(senses);
        addView(scroll, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        buttons = new LinearLayout(activity);
        buttons.setVisibility(GONE);
        add = Ui.bigButton(activity, false);
        add.setOnClickListener(v -> { Ui.buzz(v); add(); });
        LayoutParams third = new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        third.setMarginEnd(dp(12));
        buttons.addView(add, third);
        Button close = Ui.bigButton(activity, true);
        close.setText(R.string.close);
        close.setOnClickListener(v -> { Ui.buzz(v); close(); });
        buttons.addView(close, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 2));
    }

    boolean isOpen() { return getVisibility() == VISIBLE; }

    void setAnkiAvailable(boolean available) {
        ankiAvailable = available;
        add.setText(WordActions.saveLabel(ankiAvailable, fileOnly));
    }

    void close() {
        if (!isOpen()) return;
        words = null;
        setVisibility(GONE);
        buttons.setVisibility(GONE);
        onClosed.run();
    }

    void open(Words w, String source) {
        words = w;
        this.source = source;
        chosen.clear();
        rows.clear();
        entry = null;
        unknownPhrase = false;
        fileOnly = false;
        senses.removeAllViews();
        scroll.scrollTo(0, 0);
        int[] s = w.sentence();
        sentence = w.text.substring(s[0], s[1]);
        message(activity.getString(R.string.dict_loading));
        add.setText(WordActions.saveLabel(ankiAvailable, fileOnly));
        add.setEnabled(false);
        setVisibility(VISIBLE);
        buttons.setVisibility(VISIBLE);
        Context app = activity.getApplicationContext();
        WORKER.execute(() -> {
            List<WordDict.Entry> found = new ArrayList<>();
            String error = null;
            long started = System.nanoTime();
            try {
                WordDict d = dict(app);
                for (String e : w.expressions()) for (WordDict.Entry x : d.lookup(e)) addNew(found, x);
                for (WordDict.Entry x : d.lookup(w.word())) addNew(found, x);
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "dictionary", e);
                error = String.valueOf(e.getMessage());
            }
            Log.d(TAG, "lookup " + (System.nanoTime() - started) / 1000 + " us");
            String failed = error;
            main.post(() -> { if (words == w) show(found, failed); });
        });
    }

    /** The word and what has become of it, in one line while it fits. */
    private void message(String message) {
        String word = words.word();
        // A long selection must not push the message and the senses off the card.
        if (word.length() > 90) word = word.substring(0, 89) + "…";
        SpannableStringBuilder t = new SpannableStringBuilder(word);
        int end = t.length();
        t.setSpan(new StyleSpan(Typeface.BOLD), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        t.setSpan(new ForegroundColorSpan(activity.getColor(R.color.accent)), 0, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (!message.isEmpty()) {
            t.append("   ").append(message);
            t.setSpan(new RelativeSizeSpan(0.7f), end, t.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            t.setSpan(new ForegroundColorSpan(activity.getColor(R.color.muted)), end, t.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        title.setText(t);
    }

    private static void addNew(List<WordDict.Entry> list, WordDict.Entry e) {
        for (WordDict.Entry x : list) if (x.headword.equals(e.headword)) return;
        list.add(e);
    }

    private void show(List<WordDict.Entry> found, String error) {
        for (WordDict.Entry e : found) {
            // The title says it already; further down a headword also ends the senses of the one above.
            if (e != found.get(0) || !e.headword.equalsIgnoreCase(words.word())) {
                TextView head = text(20);
                head.setTypeface(Typeface.DEFAULT_BOLD);
                head.setText(e.headword);
                head.setTextColor(activity.getColor(R.color.accent));
                head.setPadding(0, dp(6), 0, dp(2));
                senses.addView(head);
            }
            for (WordDict.Sense s : e.senses) {
                SpannableStringBuilder t = new SpannableStringBuilder(s.translations);
                int from = t.length();
                t.append("\n").append(s.pos).append(s.pos.isEmpty() || s.gloss.isEmpty() ? "" : " · ").append(s.gloss);
                t.setSpan(new RelativeSizeSpan(0.78f), from, t.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                t.setSpan(new ForegroundColorSpan(activity.getColor(R.color.muted)), from, t.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                TextView row = text(18);
                row.setText(t.length() == from + 1 ? s.translations : t);
                row.setPadding(dp(12), dp(8), dp(12), dp(8));
                row.setMinHeight(dp(56));
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setOnClickListener(v -> { Ui.buzz(v); toggle(e, s); });
                rows.put(s, row);
                senses.addView(row, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }
        if (!found.isEmpty() && !found.get(0).senses.isEmpty()) toggle(found.get(0), found.get(0).senses.get(0));
        message(error != null ? error : found.isEmpty() ? activity.getString(R.string.not_in_dict) : "");
        unknownPhrase = words.isPhrase() && found.isEmpty();
        fileOnly = found.isEmpty() && !unknownPhrase;
        add.setText(WordActions.saveLabel(ankiAvailable, fileOnly));
        add.setEnabled(!unknownPhrase);
    }

    /** Senses of one headword can be combined; one of another headword starts over. */
    private void toggle(WordDict.Entry e, WordDict.Sense s) {
        if (entry != e) chosen.clear();
        entry = e;
        if (!chosen.remove(s)) chosen.add(s);
        for (Map.Entry<WordDict.Sense, View> r : rows.entrySet()) {
            r.getValue().setBackground(chosen.contains(r.getKey()) ? Ui.rounded(activity, R.color.selected, 10) : null);
        }
        add.setEnabled(!chosen.isEmpty());
    }

    // ---------------------------------------------------------------- buttons

    private void add() {
        if (words == null) return;
        if (entry != null && ankiAvailable && !AnkiDroid.hasPermission(activity) && !asked) {
            asked = true;
            activity.requestPermissions(new String[]{AnkiDroid.PERMISSION}, REQ_ANKI);
            return;   // goes on in onPermission()
        }
        save();
    }

    /** The system asks once per start of the app; after a refusal words still go to the file. */
    private boolean asked;

    void onPermission() { if (isOpen()) save(); }

    private void save() {
        Words w = words;
        if (unknownPhrase) return;
        List<String> translations = new ArrayList<>();
        for (WordDict.Sense s : chosen) translations.add(s.translations);
        Card card = new Card(entry == null ? w.word() : entry.headword, "", String.join("; ", translations),
                sentence, source);
        Context app = activity.getApplicationContext();
        String deck = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(PREF_DECK, DEFAULT_DECK);
        boolean available = ankiAvailable;
        add.setEnabled(false);
        message(activity.getString(R.string.adding));
        WORKER.execute(() -> {
            String result = save(app, card, deck, available);
            main.post(() -> { if (words == w) message(result); });
        });
    }

    static File wordsFile(Context c) { return new File(c.getExternalFilesDir(null), "words.tsv"); }

    private static String save(Context c, Card card, String deck, boolean ankiAvailable) {
        File file = wordsFile(c);
        try {
            new WordsTsv(file).add(card, LocalDate.now());
        } catch (IOException e) {
            Log.e(TAG, "words.tsv", e);
            return c.getString(R.string.not_saved, e.getMessage());
        }
        String copy = export(c, file);
        if (card.translation.isEmpty()) return onlyFile(c, copy, R.string.no_translation);
        if (!ankiAvailable) return onlyFile(c, copy, R.string.no_ankidroid);
        switch (new AnkiDroid(c, deck).add(card)) {
            case ADDED: return c.getString(R.string.added, deck);
            case DUPLICATE: return c.getString(R.string.duplicate);
            case NO_ANKIDROID: return onlyFile(c, copy, R.string.no_ankidroid);
            case NO_PERMISSION: return onlyFile(c, copy, R.string.no_permission);
            default: return onlyFile(c, copy, R.string.anki_failed);
        }
    }

    private static String onlyFile(Context c, String copy, int why) {
        return copy == null ? c.getString(R.string.only_file_inside, c.getString(why))
                : c.getString(R.string.only_file, copy, c.getString(why));
    }

    /**
     * A copy in Downloads, for the import of AnkiDroid: other apps can't open a file in Android/data.
     * The old copy goes only when the new one can be seen.
     * Returns the name of the copy, null if there is none.
     */
    private static String export(Context c, File file) {
        ContentResolver resolver = c.getContentResolver();
        Uri copy = null;
        try {
            Map<Uri, String> old = exported(resolver);
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, EXPORT_NAME);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "text/tab-separated-values");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            copy = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values);
            if (copy == null) throw new IOException("no entry in Downloads");
            try (OutputStream out = resolver.openOutputStream(copy)) {
                if (out == null) throw new IOException("no file in Downloads");
                Files.copy(file.toPath(), out);
            }
            values.clear();
            values.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(copy, values, null, null) != 1) throw new IOException("not published in Downloads");
            return replaceOld(resolver, old, copy);
        } catch (IOException | RuntimeException e) {
            Log.e(TAG, "copy in Downloads", e);
            try {
                if (copy != null) resolver.delete(copy, null, null);
            } catch (RuntimeException e2) {
                Log.e(TAG, "unfinished copy in Downloads", e2);
            }
            return null;
        }
    }

    /**
     * The new copy is already there, with "(1)" or "(2)" in its name if the plain one was taken. Then it gets the name
     * of our old copy, so the name stays the same from word to word; a file of an earlier install can't be touched
     * and keeps the plain one. Returns the name in the end.
     */
    private static String replaceOld(ContentResolver resolver, Map<Uri, String> old, Uri copy) {
        try {
            String free = null;
            for (Map.Entry<Uri, String> e : old.entrySet()) {
                if (resolver.delete(e.getKey(), null, null) != 1) continue;
                if (free == null || e.getValue().equals(EXPORT_NAME)) free = e.getValue();
            }
            if (free != null && !EXPORT_NAME.equals(name(resolver, copy))) {
                ContentValues name = new ContentValues();
                name.put(MediaStore.MediaColumns.DISPLAY_NAME, free);
                resolver.update(copy, name, null, null);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "old copy in Downloads", e);
        }
        String name = name(resolver, copy);
        return name == null ? EXPORT_NAME : name;
    }

    private static String name(ContentResolver resolver, Uri copy) {
        try (Cursor row = resolver.query(copy, new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
            return row != null && row.moveToFirst() ? row.getString(0) : null;
        } catch (RuntimeException e) {
            Log.w(TAG, "name of the copy in Downloads", e);
            return null;
        }
    }

    /**
     * Our earlier copies, unfinished ones too. Without a permission only our own files are found here.
     * A copy the owner has renamed or moved to a folder is his.
     */
    private static Map<Uri, String> exported(ContentResolver resolver) {
        Uri downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        Bundle query = new Bundle();
        query.putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE);
        query.putString(ContentResolver.QUERY_ARG_SQL_SELECTION, MediaStore.MediaColumns.RELATIVE_PATH + " = ?");
        query.putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
                new String[]{Environment.DIRECTORY_DOWNLOADS + "/"});
        Map<Uri, String> found = new LinkedHashMap<>();
        try (Cursor rows = resolver.query(downloads, new String[]{MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME}, query, null)) {
            while (rows != null && rows.moveToNext()) {
                String name = rows.getString(1);
                if (name != null && name.matches("audiobook_words( \\(\\d+\\))?\\.tsv")) {
                    found.put(ContentUris.withAppendedId(downloads, rows.getLong(0)), name);
                }
            }
        }
        return found;
    }

    /** The whole sentence or the selected phrase in Google Translate. */
    private void translate() {
        String text = words.isPhrase() ? words.word() : sentence;
        try {
            activity.startActivity(new Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain").setPackage(TRANSLATOR)
                    .putExtra(Intent.EXTRA_PROCESS_TEXT, text)
                    .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true));
        } catch (ActivityNotFoundException e) {
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, translateUri(text)));
            } catch (ActivityNotFoundException noBrowser) {
                message(activity.getString(R.string.no_translator));
            }
        }
    }

    static Uri translateUri(String text) {
        return Uri.parse("https://translate.google.com/").buildUpon()
                .appendQueryParameter("sl", "en").appendQueryParameter("tl", "ru")
                .appendQueryParameter("text", text).appendQueryParameter("op", "translate").build();
    }

    // ---------------------------------------------------------------- dictionary

    /** Unpacks the dictionary ahead of the first tap. */
    static void prepare(Context app) {
        WORKER.execute(() -> {
            try { dict(app); } catch (IOException | RuntimeException e) { Log.e(TAG, "dictionary", e); }
        });
    }

    private static WordDict dict(Context app) throws IOException {
        if (dict != null) return dict;
        SharedPreferences p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        File file = new File(app.getNoBackupFilesDir(), "dict.tsv");
        long installed;
        try {
            installed = app.getPackageManager().getPackageInfo(app.getPackageName(), 0).lastUpdateTime;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            throw new IOException(e);
        }
        if (!file.exists() || p.getLong("dict", 0) != installed) {
            File part = new File(file.getPath() + ".part");
            try (InputStream in = app.getAssets().open("dict.tsv")) {
                Files.copy(in, part.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            if (!part.renameTo(file)) throw new IOException("can't rename " + part);
            p.edit().putLong("dict", installed).apply();
        }
        return dict = new WordDict(file);
    }

    // ---------------------------------------------------------------- views

    private TextView text(int sp) {
        TextView t = new TextView(activity);
        t.setTextSize(sp);
        t.setTextColor(activity.getColor(R.color.text));
        return t;
    }

    private int dp(int n) { return Ui.dp(activity, n); }
}
