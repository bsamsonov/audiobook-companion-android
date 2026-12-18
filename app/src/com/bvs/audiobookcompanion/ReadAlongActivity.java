package com.bvs.audiobookcompanion;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ImageSpan;
import android.text.style.UnderlineSpan;
import android.util.Log;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Listening and reading together: the text of the book as a tape, the sentence that is heard now highlighted, a tap on a word
 * pauses the book and opens the translation. The audio is {@link ReadAlongPlayer}; the highlight comes from a {@link SyncMap}.
 * Debug: {@code adb logcat -s ReadAlong} tells the place of the player at every change of the sentence.
 */
public class ReadAlongActivity extends Activity {
    private static final String TAG = "ReadAlong";
    private static final int REQ_TREE = 10, REQ_NOTIFICATIONS = 11;
    private static final String PREF_TREE = "last_tree", PREF_NOTIFICATIONS_ASKED = "notifications_asked";
    /** The book text size in px, as in Reader Companion; the headings are scaled from it. */
    private static final String PREF_FONT = "font_px";
    private static final int DEFAULT_FONT_PX = 65, MIN_FONT_PX = 40, MAX_FONT_PX = 120;
    private static final int TICK_MS = 75;
    private static final int KEEP = Integer.MIN_VALUE;
    private static final float SPEED_MIN = 0.5f, SPEED_MAX = 2.5f, SPEED_STEP = 0.05f;
    private static final int SPEED_STEPS = Math.round((SPEED_MAX - SPEED_MIN) / SPEED_STEP);
    /** In dp: how far from a word a tap still means it. */
    private static final int REACH_X = 40, REACH_Y = 8;
    /** Pressing Back within this time of the start of the sentence goes to the one before it. */
    private static final long RESTART_MS = 2500;

    /** The book as the screen needs it. */
    private static final class Loaded {
        String key, title, folder, note = "";
        Book book;
        Sentences sentences;
        SyncMap map;
        List<Uri> audio = new ArrayList<>();
        List<String> names = new ArrayList<>();
    }

    /** Survives the restart of the screen (day and night); the book is parsed once. */
    private static Loaded kept;

    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    private final Handler main = new Handler(Looper.getMainLooper());
    private ReadAlongPlayer player;
    private SharedPreferences prefs;
    private Loaded loaded;
    private boolean night;
    private boolean destroyed;
    private boolean started;

    private TextView title, status, hint;
    private Button choose, toCurrent, fromHere, play;
    private Button back, forward;
    private LinearLayout overlay;
    private ListView list;
    private WordCard card;
    private final Tape tape = new Tape();

    /** The sentence heard now (index in {@link Sentences}), -1 before the first word or without a map. */
    private int current = -1;
    /** The text follows the voice until the owner scrolls it away. */
    private boolean autoScroll = true;
    private boolean resumeAfterCard;
    private Words marked;
    private int markedBlock = -1;
    /** The word of the open card, for a second tap on it. */
    private Words shown;
    private int shownBlock = -1;
    private int markedTop = KEEP;
    private long lastLogged = -1;
    /** The word heard now: underlined in place, the line is not rebuilt for it. */
    private final UnderlineSpan underline = new UnderlineSpan();
    private int heardBlock = -1, heardStart, heardEnd;
    /** The row the underline sits on. */
    private TextView underlined;
    private int controlsState = -1;
    private int fontPx = DEFAULT_FONT_PX;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            tick();
            if (started) main.postDelayed(this, TICK_MS);
        }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        player = ReadAlongPlayer.get(this);
        prefs = getSharedPreferences(ReadAlongPlayer.PREFS, MODE_PRIVATE);
        fontPx = Math.max(MIN_FONT_PX, Math.min(MAX_FONT_PX, prefs.getInt(PREF_FONT, DEFAULT_FONT_PX)));
        int pad = dp(20);

        title = new TextView(this);
        title.setTextSize(18);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(getColor(R.color.text));
        title.setSingleLine();
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        ImageButton settings = new ImageButton(this);
        settings.setImageResource(R.drawable.gear);
        settings.setImageTintList(ColorStateList.valueOf(getColor(R.color.accent)));
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        settings.setBackgroundResource(ripple.resourceId);
        settings.setContentDescription(getString(R.string.settings));
        settings.setOnClickListener(v -> showMenu());
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setBackgroundColor(getColor(R.color.surface));
        top.setPadding(dp(20), dp(8), dp(8), dp(8));
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        top.addView(settings, new LinearLayout.LayoutParams(dp(56), dp(48)));

        status = new TextView(this);
        status.setTextSize(14);
        status.setTextColor(getColor(R.color.muted));
        status.setPadding(pad, dp(4), pad, dp(4));
        status.setVisibility(View.GONE);

        list = new ListView(this) {
            private final GestureDetector taps = new GestureDetector(ReadAlongActivity.this,
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override public boolean onSingleTapUp(MotionEvent e) {
                            Hit hit = find(e.getX(), e.getY());
                            if (hit != null) openCard(hit);
                            else card.close();   // a tap past the words
                            return false;
                        }
                    });

            @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                super.onSizeChanged(w, h, oldW, oldH);   // forgets a position set before
                if (card.isOpen()) {
                    if (markedTop != KEEP) {
                        setSelectionFromTop(markedBlock, markedTop - getListPaddingTop());
                        markedTop = KEEP;
                    }
                } else if (autoScroll) {
                    post(() -> follow(true));
                }
            }

            @Override public boolean dispatchTouchEvent(MotionEvent e) {
                taps.onTouchEvent(e);
                return super.dispatchTouchEvent(e);
            }
        };
        list.setDivider(null);
        list.setClipToPadding(false);
        list.setPadding(0, dp(8), 0, dp(24));
        list.setSelector(android.R.color.transparent);
        list.setAdapter(tape);
        Ui.scrollbar(list, getColor(R.color.text));
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int state) {
                // Only the finger: the scrolling of the app itself is a fling
                if (state == SCROLL_STATE_TOUCH_SCROLL && !card.isOpen()) setAutoScroll(false);
            }
            @Override public void onScroll(AbsListView v, int first, int visible, int total) {}
        });

        toCurrent = Ui.button(this, false);
        Ui.style(toCurrent, Ui.SECOND);   // over the text it needs a ground
        toCurrent.setText(R.string.back_to_current);
        toCurrent.setOnClickListener(v -> {
            setAutoScroll(true);
            follow(true);
        });
        fromHere = Ui.button(this, true);
        fromHere.setText(R.string.play_from_here);
        fromHere.setOnClickListener(v -> playFromHere());
        overlay = new LinearLayout(this);
        overlay.setGravity(Gravity.CENTER);
        overlay.setPadding(dp(12), dp(8), dp(12), dp(12));
        overlay.addView(toCurrent, new LinearLayout.LayoutParams(0, dp(48), 1));
        View gap = new View(this);
        overlay.addView(gap, new LinearLayout.LayoutParams(dp(12), 1));
        overlay.addView(fromHere, new LinearLayout.LayoutParams(0, dp(48), 1));
        overlay.setVisibility(View.GONE);

        choose = Ui.bigButton(this, true);
        choose.setText(R.string.choose_book);
        choose.setOnClickListener(v -> chooseBook());
        hint = new TextView(this);
        hint.setTextSize(16);
        hint.setTextColor(getColor(R.color.muted));
        LinearLayout empty = new LinearLayout(this);
        empty.setOrientation(LinearLayout.VERTICAL);
        empty.setPadding(pad, dp(28), pad, 0);
        empty.addView(choose, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(Ui.BIG)));
        hint.setText(R.string.choose_book_hint);
        hint.setPadding(0, dp(16), 0, 0);
        empty.addView(hint);
        empty.setTag("empty");

        FrameLayout text = new FrameLayout(this);
        text.addView(list);
        text.addView(empty);
        text.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.addView(top);
        column.addView(status);
        column.addView(text, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        card = new WordCard(this, this::cardClosed);
        // The same weight as the text: a half each, whatever the number of senses
        column.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        // What is needed on the run: under the thumb, always in the same place
        back = Ui.bigButton(this, false);
        back.setText(icon(R.drawable.back));
        back.setContentDescription(getString(R.string.sentence_back));
        back.setOnClickListener(v -> { Ui.buzz(v); skip(-1); });
        forward = Ui.bigButton(this, false);
        forward.setText(icon(R.drawable.forward));
        forward.setContentDescription(getString(R.string.sentence_forward));
        forward.setOnClickListener(v -> { Ui.buzz(v); skip(1); });
        play = Ui.bigButton(this, true);
        play.setOnClickListener(v -> { Ui.buzz(v); toggle(); });
        LinearLayout controls = new LinearLayout(this);
        controls.setTag("controls");
        LinearLayout.LayoutParams side = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        side.setMarginEnd(dp(12));
        controls.addView(back, side);
        LinearLayout.LayoutParams middle = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 2);
        middle.setMarginEnd(dp(12));
        controls.addView(play, middle);
        controls.addView(forward, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1));
        FrameLayout bottom = new FrameLayout(this);
        bottom.setBackgroundColor(getColor(R.color.surface));
        bottom.setPadding(dp(12), dp(8), dp(12), dp(8));
        bottom.setElevation(dp(12));
        bottom.addView(controls, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(Ui.BIG)));
        bottom.addView(card.buttons, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(Ui.BIG)));
        column.addView(bottom);

        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);   // Android 15 draws edge to edge: the bars are padded here
        root.setBackgroundColor(getColor(R.color.background));
        root.addView(column);
        setContentView(root);
        night = isNight(getResources().getConfiguration());
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(night ? 0 : bars, bars);
        getWindow().setStatusBarColor(getColor(R.color.background));
        getWindow().setNavigationBarColor(getColor(R.color.background));
        WordCard.prepare(getApplicationContext());
        player.setSkipper(this::skip);

        if (kept != null && kept.key.equals(prefs.getString(PREF_TREE, ""))) show(kept);
        else showEmpty(true);
        if (kept == null) {
            String tree = prefs.getString(PREF_TREE, "");
            if (!tree.isEmpty()) open(Uri.parse(tree));
        }
        updateControls();
    }

    private static boolean isNight(Configuration c) {
        return (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (isNight(c) == night) return;
        card.close();   // so that the book goes on
        recreate();
    }

    @Override protected void onResume() {
        super.onResume();
        card.setAnkiAvailable(AnkiDroid.isAvailable(this));
    }

    @Override public void onRequestPermissionsResult(int req, String[] names, int[] results) {
        if (req == WordCard.REQ_ANKI) card.onPermission();   // refused: the word goes to the file only
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        current = -2;   // forces the sentence to be found anew and the text to be put in place
        main.removeCallbacks(ticker);
        main.post(ticker);
    }

    @Override protected void onStop() {
        started = false;
        main.removeCallbacks(ticker);
        player.save();
        super.onStop();
    }

    @Override protected void onDestroy() {
        destroyed = true;
        if (speedDialog != null) speedDialog.dismiss();   // a speed being tried goes back, the window does not leak
        closeContents();
        player.setSkipper(null);
        super.onDestroy();
    }

    @Override public void onBackPressed() {
        if (card.isOpen()) card.close();
        else super.onBackPressed();
    }

    // ---------------------------------------------------------------- choosing and loading

    private void chooseBook() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(i, REQ_TREE);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQ_TREE || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri tree = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException e) {
            Log.w(TAG, "persistable permission", e);
        }
        closeCardForGood();
        closeContents();
        player.stop();
        kept = null;
        prefs.edit().putString(PREF_TREE, tree.toString()).apply();
        open(tree);
    }

    private void open(Uri tree) {
        showStatus(getString(R.string.book_loading));
        WORKER.execute(() -> {
            Loaded l = null;
            String error = null;
            try {
                l = read(tree);
            } catch (IOException | RuntimeException e) {
                Log.e(TAG, "load " + tree, e);
                error = String.valueOf(e.getMessage());
            }
            Loaded result = l;
            String failed = error;
            main.post(() -> {
                if (destroyed) return;
                if (result == null) {
                    // Not the previous book either: the notification and the session must not show it
                    loaded = null;
                    kept = null;
                    current = -1;
                    heardBlock = -1;
                    underlined = null;
                    closeCardForGood();
                    closeContents();
                    player.unload();
                    title.setText("");
                    tape.notifyDataSetChanged();
                    updateControls();
                    overlay.setVisibility(View.GONE);
                    autoScroll = true;
                    showStatus(getString(R.string.book_failed, failed));
                    showEmpty(true);
                    return;
                }
                kept = result;
                show(result);
            });
        });
    }

    /** Off the main thread: the folder, its audio in order, one book, the sync map. */
    private Loaded read(Uri tree) throws IOException {
        ContentResolver cr = getContentResolver();
        String root = DocumentsContract.getTreeDocumentId(tree);
        Loaded l = new Loaded();
        l.key = tree.toString();
        l.folder = name(cr, DocumentsContract.buildDocumentUriUsingTree(tree, root));
        List<String[]> audio = new ArrayList<>();   // {name, document id}
        String book = null, bookId = null, sync = null, syncId = null;
        int bookRank = 99;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, root);
        try (Cursor c = cr.query(children, new String[]{DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (c == null) throw new IOException("cannot list the folder");
            while (c.moveToNext()) {
                String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                if (name == null || DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) continue;
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".sync.tsv")) {
                    sync = name;
                    syncId = id;
                } else if (lower.matches(".*\\.(m3u|m3u8|pls)") || "audio/x-mpegurl".equals(mime) || "audio/x-scpls".equals(mime)
                        || "audio/mpegurl".equals(mime)) {
                    continue;   // a playlist is not a sound
                } else if (mime != null && mime.startsWith("audio/") || lower.matches(".*\\.(mp3|m4a|m4b|ogg|opus|aac|flac|wav)")) {
                    audio.add(new String[]{name, id});
                } else {
                    int rank = lower.endsWith(".epub") ? 0 : lower.endsWith(".fb2") ? 1 : lower.endsWith(".fb2.zip") ? 2
                            : lower.endsWith(".zip") ? 3 : 99;
                    if (rank < bookRank) {
                        bookRank = rank;
                        book = name;
                        bookId = id;
                    }
                }
            }
        }
        if (audio.isEmpty()) throw new IOException(getString(R.string.no_audio));
        audio.sort(Comparator.comparing((String[] a) -> a[0], ReadAlongActivity::naturalOrder));

        if (book != null) {
            Uri uri = DocumentsContract.buildDocumentUriUsingTree(tree, bookId);
            try (InputStream in = cr.openInputStream(uri)) {
                l.book = Books.open(in, book);
            }
            l.sentences = Sentences.of(l.book);
        } else {
            l.note = getString(R.string.no_text);
        }

        if (l.book != null) {
            if (syncId != null) {
                try (InputStream in = cr.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, syncId))) {
                    l.map = SyncMap.read(in);
                }
            } else {
                File dir = getExternalFilesDir("sync");
                File f = dir == null ? null : new File(dir, l.folder + ".sync.tsv");
                if (f != null && f.isFile()) {
                    try (InputStream in = new FileInputStream(f)) {
                        l.map = SyncMap.read(in);
                    }
                }
            }
            if (l.map != null && l.map.size() == 0) l.map = null;
            if (l.map == null) l.note = getString(R.string.no_sync);
        }

        // The playing order is the map's own when it names the files; otherwise the order of the names
        if (l.map != null && !l.map.names.isEmpty()) {
            List<String[]> ordered = new ArrayList<>();
            for (String name : l.map.names) {
                for (String[] a : audio) if (a[0].equals(name)) { ordered.add(a); break; }
            }
            if (ordered.size() == l.map.names.size() && ordered.size() == audio.size()) audio = ordered;
            else {
                l.map = null;
                l.note = getString(R.string.sync_mismatch);
            }
        }
        for (String[] a : audio) {
            l.names.add(a[0]);
            l.audio.add(DocumentsContract.buildDocumentUriUsingTree(tree, a[1]));
        }
        String bookTitle = l.book == null ? "" : l.book.title;
        l.title = bookTitle == null || bookTitle.isBlank() ? l.folder : bookTitle;
        return l;
    }

    private static String name(ContentResolver cr, Uri document) {
        try (Cursor c = cr.query(document, new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } catch (RuntimeException e) {
            Log.w(TAG, "folder name", e);
        }
        return "book";
    }

    /** "ch2" before "ch10". */
    static int naturalOrder(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char x = a.charAt(i), y = b.charAt(j);
            if (Character.isDigit(x) && Character.isDigit(y)) {
                int si = i, sj = j;
                while (si < a.length() && a.charAt(si) == '0') si++;
                while (sj < b.length() && b.charAt(sj) == '0') sj++;
                int ei = si, ej = sj;
                while (ei < a.length() && Character.isDigit(a.charAt(ei))) ei++;
                while (ej < b.length() && Character.isDigit(b.charAt(ej))) ej++;
                if (ei - si != ej - sj) return Integer.compare(ei - si, ej - sj);
                int d = a.substring(si, ei).compareTo(b.substring(sj, ej));
                if (d != 0) return d;
                i = ei;
                j = ej;
            } else {
                int d = Character.compare(Character.toLowerCase(x), Character.toLowerCase(y));
                if (d != 0) return d;
                i++;
                j++;
            }
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    /** The book goes away: the card must not bring it back with its Continue. */
    private void closeCardForGood() {
        resumeAfterCard = false;
        card.close();
    }

    private void show(Loaded l) {
        closeCardForGood();
        closeContents();
        loaded = l;
        title.setText(l.title);
        showStatus(l.note);
        showEmpty(false);
        player.load(l.key, l.title, l.audio, l.names);
        marked = shown = null;
        markedBlock = shownBlock = -1;
        current = -2;
        heardBlock = -1;
        underlined = null;
        autoScroll = true;
        overlay.setVisibility(View.GONE);
        tape.notifyDataSetChanged();
        updateControls();
        tick();
        list.post(() -> follow(true));
    }

    private void showEmpty(boolean on) {
        View empty = ((ViewGroup) list.getParent()).findViewWithTag("empty");
        empty.setVisibility(on ? View.VISIBLE : View.GONE);
        list.setVisibility(on ? View.GONE : View.VISIBLE);
    }

    private void showStatus(String text) {
        status.setText(text);
        status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    // ---------------------------------------------------------------- menu

    private void showMenu() {
        String[] items = {getString(R.string.contents), getString(R.string.speed_value, speedText(player.speed())),
                getString(R.string.font_size), getString(R.string.change_book), getString(R.string.settings)};
        boolean contents = loaded != null && loaded.book != null && !loaded.book.toc.isEmpty();
        // The list of setItems() cannot grey one item out
        ArrayAdapter<String> rows = new ArrayAdapter<>(this, android.R.layout.select_dialog_item, android.R.id.text1, items) {
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int i) { return i > 0 || contents; }

            @Override public View getView(int i, View old, ViewGroup parent) {
                View row = super.getView(i, old, parent);
                row.setAlpha(isEnabled(i) ? 1f : 0.4f);
                return row;
            }
        };
        new AlertDialog.Builder(this).setAdapter(rows, (d, which) -> {
            if (which == 0) showContents();
            else if (which == 1) chooseSpeed();
            else if (which == 2) chooseFont();
            else if (which == 3) chooseBook();
            else startActivity(new Intent(this, SettingsActivity.class));
        }).show();
    }

    // ---------------------------------------------------------------- contents

    private Dialog contentsDialog;

    private void showContents() {
        Loaded l = loaded;
        if (l == null || l.book == null || l.book.toc.isEmpty()) return;
        closeContents();
        int block = heardBlock >= 0 ? heardBlock : list.getFirstVisiblePosition();
        contentsDialog = TocDialog.show(this, l.book.toc, block,
                chapter -> Chapters.startClock(l.map, l.book.toc, chapter),
                chapter -> {
                    if (loaded != l) return;
                    if (!card.isOpen()) {
                        goToChapter(chapter);
                        return;
                    }
                    // The card paused the voice: it plays on only after the jump, not for a moment at the old place
                    boolean resume = resumeAfterCard;
                    resumeAfterCard = false;
                    autoScroll = false;   // or the new size would scroll after the voice over the place of the jump
                    card.close();
                    list.post(() -> {   // after the text has got its full height back: a new size forgets the place set
                        if (destroyed || loaded != l) return;
                        goToChapter(chapter);
                        if (resume) {
                            player.play();
                            updateControls();
                        }
                    });
                });
        contentsDialog.setOnDismissListener(d -> { if (contentsDialog == d) contentsDialog = null; });
    }

    private void closeContents() {
        if (contentsDialog != null) contentsDialog.dismiss();
        contentsDialog = null;
    }

    /** The heading goes to the top; the player, playing or paused, to the start of the chapter if the audio has it. */
    private void goToChapter(TocEntry chapter) {
        long[] at = loaded.map == null ? null : Chapters.timeOf(loaded.map, loaded.book.toc, chapter);
        list.smoothScrollBy(0, 0);   // a scroll still going on would carry the text past the heading
        if (at != null) seekTo(at, false);
        else setAutoScroll(false);   // not read aloud: the voice must not pull the text back
        list.setSelectionFromTop(chapter.block, 0);
        // Moves the text only if the voice starts far below the heading
        if (at != null) list.post(() -> follow(false));
    }

    /** A slider with a sample line; the book itself is redrawn when the dialog closes, so the place is not lost while dragging. */
    private void chooseFont() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), 0);
        TextView label = new TextView(this);
        SeekBar bar = new SeekBar(this);
        bar.setMin(MIN_FONT_PX);
        bar.setMax(MAX_FONT_PX);
        bar.setProgress(fontPx);
        bar.setContentDescription(getString(R.string.font_size));
        TextView sample = new TextView(this);
        sample.setText(R.string.font_sample);
        sample.setPadding(0, dp(12), 0, dp(12));
        label.setText(getString(R.string.font_size_value, fontPx));
        sample.setTextSize(TypedValue.COMPLEX_UNIT_PX, fontPx);
        box.addView(label);
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));   // the whole row takes the touch
        box.addView(sample);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int size, boolean fromUser) {
                label.setText(getString(R.string.font_size_value, size));
                sample.setTextSize(TypedValue.COMPLEX_UNIT_PX, size);
                if (fromUser) prefs.edit().putInt(PREF_FONT, size).apply();
            }

            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        new AlertDialog.Builder(this).setTitle(R.string.font_size).setView(box)
                .setPositiveButton(android.R.string.ok, null)
                .setOnDismissListener(d -> {
                    int size = Math.max(MIN_FONT_PX, Math.min(MAX_FONT_PX, prefs.getInt(PREF_FONT, DEFAULT_FONT_PX)));
                    if (size == fontPx) return;
                    fontPx = size;
                    tape.notifyDataSetChanged();   // the underline is put back by getView
                    if (autoScroll && !card.isOpen()) list.post(() -> follow(true));
                }).show();
    }

    private AlertDialog speedDialog;

    /**
     * A slider with the speed in its label; the speed changes while the thumb moves, so it is heard at once. Cancel (and Back,
     * and a tap outside) puts the old one back, OK keeps the new one. A paused book stays paused: the player applies the speed
     * only to a playing one and starts with it later.
     */
    private void chooseSpeed() {
        float old = player.speed();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));
        TextView label = new TextView(this);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        SeekBar bar = new SeekBar(this);
        bar.setMax(SPEED_STEPS);
        bar.setProgress(speedStep(old));
        bar.setContentDescription(getString(R.string.speed));
        label.setText(getString(R.string.speed_value, speedText(speedOf(bar.getProgress()))));
        box.addView(label);
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));   // the whole row takes the touch
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int step, boolean fromUser) {
                float s = speedOf(step);
                label.setText(getString(R.string.speed_value, speedText(s)));
                if (fromUser) player.previewSpeed(s);
            }

            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        boolean[] kept = {false};
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(R.string.speed).setView(box)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    kept[0] = true;
                    player.setSpeed(speedOf(bar.getProgress()));   // also snaps an old value that is not on the grid
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener(d -> { speedDialog = null; if (!kept[0]) player.previewSpeed(old); })
                .create();
        dialog.setOnShowListener(d -> {
            for (int which : new int[]{AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE}) {
                Button b = dialog.getButton(which);
                b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
                b.setMinHeight(dp(56));
                b.setMinWidth(dp(110));
            }
        });
        speedDialog = dialog;
        dialog.show();
    }

    private static float speedOf(int step) { return Math.round((SPEED_MIN + step * SPEED_STEP) * 100f) / 100f; }

    private static int speedStep(float speed) {
        return Math.max(0, Math.min(SPEED_STEPS, Math.round((speed - SPEED_MIN) / SPEED_STEP)));
    }

    private static String speedText(float s) {
        return String.format(Locale.ROOT, "%.2f", s).replaceAll("0+$", "").replaceAll("\\.$", ".0");
    }

    // ---------------------------------------------------------------- playing

    private void toggle() {
        if (!player.loaded()) return;
        if (!player.wanted() && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !prefs.getBoolean(PREF_NOTIFICATIONS_ASKED, false)) {
            // Without it the book plays all the same, only the notification with the pause button is hidden
            prefs.edit().putBoolean(PREF_NOTIFICATIONS_ASKED, true).apply();
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
        }
        player.toggle();
        updateControls();
    }

    private void updateControls() {
        boolean playing = player.wanted();
        boolean ready = player.loaded();
        // Called every tick: touch the buttons only when something about them changed
        boolean sync = loaded != null && loaded.map != null && loaded.sentences != null;
        int state = (playing ? 1 : 0) | (ready ? 2 : 0) | (sync ? 4 : 0);
        if (state != controlsState) {
            controlsState = state;
            // The same buttons jump a sentence with a map and 15 seconds without one
            back.setContentDescription(getString(sync ? R.string.sentence_back : R.string.skip_back_15));
            forward.setContentDescription(getString(sync ? R.string.sentence_forward : R.string.skip_forward_15));
            play.setText(Ui.withIcon(this, playing ? R.drawable.pause : R.drawable.play,
                    getString(playing ? R.string.pause : R.string.play)));
            play.setEnabled(ready);
        // Without a map the buttons jump by 15 seconds instead of a sentence, so they are live whenever a book is
            back.setEnabled(ready);
            forward.setEnabled(ready);
            back.setAlpha(ready ? 1f : 0.4f);
            forward.setAlpha(ready ? 1f : 0.4f);
        }
        String error = player.error();
        if (!error.isEmpty()) showStatus(error);
    }

    private void tick() {
        updateControls();
        if (loaded == null || loaded.map == null || loaded.sentences == null) return;
        Position p = loaded.map.at(player.file(), player.ms());
        int s = p == null ? -1 : loaded.sentences.indexOf(p);
        hear(p);
        if (s == current) return;
        boolean first = current == -2;
        current = s;
        Log.d(TAG, "file=" + player.file() + " ms=" + player.ms() + " word=" + p + " sentence=" + s);
        tape.notifyDataSetChanged();
        if (autoScroll && !card.isOpen()) follow(first);
    }

    /**
     * The word heard now gets the underline. A word the map does not have is never "heard": the last one stays underlined
     * until the next one with a time, so nothing blinks.
     */
    private void hear(Position p) {
        if (p == null) {
            if (heardBlock >= 0) {
                heardBlock = -1;
                attach(null);
            }
            return;
        }
        if (p.block < 0 || p.block >= loaded.book.blocks.size()) return;
        Words w = Words.heard(loaded.book.blocks.get(p.block).text, p.offset);
        if (w == null || p.block == heardBlock && w.start == heardStart) return;
        heardBlock = p.block;
        heardStart = w.start;
        heardEnd = w.end;
        Log.v(TAG, "underline file=" + player.file() + " ms=" + player.ms() + " word=" + p + " " + w.word());
        int i = heardBlock - list.getFirstVisiblePosition();
        attach(i >= 0 && i < list.getChildCount() && list.getChildAt(i) instanceof TextView t ? t : null);
    }

    /** Moves the underline onto the row (null: nowhere on the screen, it is put on when the row appears). */
    private void attach(TextView row) {
        if (underlined != null && underlined.getText() instanceof Spannable old) old.removeSpan(underline);
        underlined = null;
        if (row != null && heardBlock >= 0 && row.getText() instanceof Spannable now && heardEnd <= now.length()) {
            now.setSpan(underline, heardStart, heardEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            underlined = row;
        }
    }

    /** The headset's and the buttons' skip over sentences. */
    private void skip(int direction) {
        if (loaded == null || loaded.map == null || loaded.sentences == null) {
            player.seekBy(direction * ReadAlongPlayer.JUMP_MS);
            return;
        }
        Sentences sentences = loaded.sentences;
        Position p = loaded.map.at(player.file(), player.ms());
        int s = p == null ? -1 : sentences.indexOf(p);
        int target;
        long[] at = null;   // the time of the start of the sentence heard now
        if (direction > 0) {
            target = s + 1;
        } else {
            at = s < 0 ? null : loaded.map.timeOf(sentences.start(s));
            // Not far into the sentence: the one before; otherwise this one once more
            boolean far = at != null && at[0] == player.file() && player.ms() - at[1] > RESTART_MS;
            target = far ? s : s - 1;
        }
        target = Math.max(0, Math.min(target, sentences.size() - 1));
        long[] t = loaded.map.timeOf(sentences.start(target));
        // A sentence with no word of its own in the map is heard at the time of the next one: go on back until it is before now
        // (not before the playing place: a sentence without words of its own gets the time of the next one, that is of this one)
        long[] limit = at != null ? at : new long[]{player.file(), player.ms()};
        while (direction < 0 && target < s && target > 0 && (t == null || t[0] > limit[0] || t[0] == limit[0] && t[1] >= limit[1])) {
            target--;
            t = loaded.map.timeOf(sentences.start(target));
        }
        if (t == null) return;
        player.seek((int) t[0], t[1]);
        setAutoScroll(true);
        tick();
    }

    /** From the first sentence that begins on the screen. */
    private void playFromHere() {
        if (loaded == null || loaded.map == null || loaded.sentences == null) return;
        int block = list.getFirstVisiblePosition();
        View row = list.getChildAt(0);
        int offset = 0;
        boolean cut = false;
        if (row instanceof TextView text && text.getLayout() != null) {
            int y = list.getListPaddingTop() - row.getTop() - text.getTotalPaddingTop();
            if (y > 0) {
                cut = true;
                offset = text.getLayout().getLineStart(text.getLayout().getLineForVertical(y));
            }
        }
        Sentences sentences = loaded.sentences;
        Position at = new Position(block, offset);
        int s = Math.max(0, sentences.indexOf(at));
        if (cut && sentences.start(s).compareTo(at) < 0 && s + 1 < sentences.size()) s++;
        // Nothing begins in this block (an empty one): the sentence found is above the screen, the next one is the first on it
        if (!cut && sentences.start(s).block < block && s + 1 < sentences.size()) s++;
        long[] t = loaded.map.timeOf(sentences.start(s));
        if (t == null) return;
        seekTo(t, true);
        follow(true);
    }

    /** The player goes to {file, ms} and the text follows the voice again; where to scroll it now is the caller's business. */
    private void seekTo(long[] at, boolean play) {
        player.seek((int) at[0], at[1]);
        if (play && !player.wanted()) player.play();
        autoScroll = false;   // the tick finds the new sentence without scrolling to it
        tick();
        setAutoScroll(true);
        updateControls();
    }

    private void setAutoScroll(boolean on) {
        autoScroll = on;
        boolean sync = loaded != null && loaded.map != null && loaded.sentences != null;
        overlay.setVisibility(!on && sync && !card.isOpen() ? View.VISIBLE : View.GONE);
    }

    // ---------------------------------------------------------------- the text

    /** Keeps the current sentence in the upper part of the text; moves it only when it has left that part (or {@code force}). */
    private void follow(boolean force) {
        if (loaded == null || loaded.sentences == null || current < 0 || list.getHeight() == 0) return;
        Position start = loaded.sentences.start(current);
        int first = list.getFirstVisiblePosition(), last = list.getLastVisiblePosition();
        View row = start.block >= first && start.block <= last ? list.getChildAt(start.block - first) : null;
        if (row instanceof TextView text && text.getLayout() != null) {
            place(text, start.offset, force);
        } else {
            list.setSelectionFromTop(start.block, list.getHeight() / 5);
            list.post(() -> {
                int f = list.getFirstVisiblePosition();
                View r = list.getChildAt(start.block - f);
                if (r instanceof TextView t && t.getLayout() != null) place(t, start.offset, true);
            });
        }
    }

    private void place(TextView text, int offset, boolean force) {
        Layout l = text.getLayout();
        int line = l.getLineForOffset(Math.min(offset, text.length()));
        int inRow = text.getTotalPaddingTop() + l.getLineTop(line);
        int top = text.getTop() + inRow;
        int h = list.getHeight();
        boolean inZone = top >= 0 && top <= h * 0.4;
        int goal = h / 5;
        if (force ? Math.abs(top - goal) < dp(4) : inZone) return;
        // A smooth scroll moves less than a screen per frame and drops the rest: with a slow frame a longer one ends short
        if (Math.abs(top - goal) < h - list.getPaddingTop() - list.getPaddingBottom()) {
            list.smoothScrollBy(top - goal, 300);
        } else {
            list.smoothScrollBy(0, 0);   // a scroll still going on would carry the text past the place
            list.setSelectionFromTop(list.getPositionForView(text), goal - inRow - list.getPaddingTop());
        }
    }

    private final class Hit {
        final Words words;
        final int at, block;
        Hit(Words words, int at, int block) {
            this.words = words;
            this.at = at;
            this.block = block;
        }
    }

    /** The word nearest to this place of the list, null if none is in reach. */
    private Hit find(float x, float y) {
        Hit best = null;
        double nearest = 1;   // the edge of the reach
        int first = list.getFirstVisiblePosition();
        for (int i = 0; i < list.getChildCount(); i++) {
            if (!(list.getChildAt(i) instanceof TextView text)) continue;
            Layout l = text.getLayout();
            if (l == null) continue;
            String s = text.getText().toString();
            float left = x - text.getTotalPaddingLeft();
            float top = y - text.getTop() - text.getTotalPaddingTop();
            for (int line = 0; line < l.getLineCount(); line++) {
                double dy = outside(top, l.getLineTop(line), l.getLineBottom(line)) / dp(REACH_Y);
                if (dy > nearest) continue;
                int from = l.getLineStart(line), to = l.getLineEnd(line);
                for (Words w = Words.next(s, from); w != null && w.start < to; w = Words.next(s, w.end)) {
                    float a = w.start <= from ? 0 : l.getPrimaryHorizontal(w.start);
                    float b = w.end >= to ? l.getLineRight(line) : l.getPrimaryHorizontal(w.end);
                    double d = Math.hypot(outside(left, a, b) / dp(REACH_X), dy);
                    if (d > nearest || best != null && d == nearest) continue;
                    nearest = d;
                    best = new Hit(w, Math.max(w.start, from), first + i);
                }
            }
        }
        return best;
    }

    private static double outside(float v, float from, float to) { return Math.max(0, Math.max(from - v, v - to)); }

    // ---------------------------------------------------------------- the card

    private void openCard(Hit hit) {
        // The dictionary is English: a book in another language is only text, and a tap must not stop the book
        String lang = loaded == null || loaded.book == null || loaded.book.lang == null ? "" : loaded.book.lang;
        if (!Words.canTranslate(lang, hit.words.word())) {
            card.close();
            return;
        }
        // The same word once more: as Continue
        if (card.isOpen() && shown != null && shownBlock == hit.block
                && shown.start == hit.words.start && shown.end == hit.words.end) {
            card.close();
            return;
        }
        if (!card.isOpen()) {
            resumeAfterCard = player.wanted();
            player.pause();
            updateControls();
        }
        Ui.buzz(list);
        bringInSight(hit);
        marked = shown = hit.words;
        markedBlock = shownBlock = hit.block;
        tape.notifyDataSetChanged();
        controls().setVisibility(View.INVISIBLE);
        overlay.setVisibility(View.GONE);
        card.open(hit.words, loaded.title);
    }

    private View controls() { return (View) ((ViewGroup) play.getParent()); }

    /** The tapped line must stay in sight when the card takes half of the screen. */
    private void bringInSight(Hit hit) {
        View row = list.getChildAt(hit.block - list.getFirstVisiblePosition());
        if (!(row instanceof TextView text) || text.getLayout() == null) return;
        Layout l = text.getLayout();
        int line = l.getLineForOffset(Math.min(hit.at, text.length()));
        int textTop = text.getTop() + text.getTotalPaddingTop();
        int top = textTop + l.getLineTop(line), bottom = textTop + l.getLineBottom(line);
        if (card.isOpen()) {
            // From word to word the text moves only if the line is cut
            if (top < 0) list.scrollListBy(top);
            else if (bottom > list.getHeight()) list.scrollListBy(bottom - list.getHeight());
        } else {
            int need = bottom + text.getLineHeight() - list.getHeight() / 2;
            if (need > 0) markedTop = text.getTop() - Math.min(need, top);
        }
    }

    private void cardClosed() {
        marked = null;
        markedBlock = -1;
        shown = null;
        shownBlock = -1;
        controls().setVisibility(View.VISIBLE);
        tape.notifyDataSetChanged();
        setAutoScroll(autoScroll);
        if (resumeAfterCard && !destroyed) player.play();
        resumeAfterCard = false;
        updateControls();
    }

    // ---------------------------------------------------------------- views

    private CharSequence icon(int res) {
        SpannableString s = new SpannableString("i");
        Drawable d = getDrawable(res).mutate();
        d.setTint(getColor(R.color.accent));
        d.setBounds(0, 0, dp(32), dp(32));
        s.setSpan(new ImageSpan(d, ImageSpan.ALIGN_CENTER), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    private int dp(int n) { return Ui.dp(this, n); }

    /** A block of the book per row; the sentence that is heard is highlighted. */
    private final class Tape extends BaseAdapter {
        @Override public int getCount() { return loaded == null || loaded.book == null ? 0 : loaded.book.blocks.size(); }
        @Override public Object getItem(int i) { return loaded.book.blocks.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public boolean isEnabled(int i) { return false; }

        @Override public View getView(int i, View old, ViewGroup parent) {
            TextView view = (TextView) old;
            if (view == null) {
                view = new TextView(ReadAlongActivity.this);
                view.setTextColor(getColor(R.color.text));
                view.setLineSpacing(dp(4), 1f);
            }
            Block block = loaded.book.blocks.get(i);
            boolean heading = block.kind == Block.HEADING, subtitle = block.kind == Block.SUBTITLE;
            view.setTextSize(TypedValue.COMPLEX_UNIT_PX, heading ? fontPx * 26f / 18 : subtitle ? fontPx * 21f / 18 : fontPx);
            int style = heading || subtitle ? Typeface.BOLD
                    : block.kind == Block.EPIGRAPH || block.kind == Block.CITE ? Typeface.ITALIC : Typeface.NORMAL;
            view.setTypeface(Typeface.DEFAULT, style);
            view.setPadding(dp(20), dp(heading ? 20 : 6), dp(20), dp(heading ? 10 : 6));
            if (view == underlined) underlined = null;   // its text is replaced, the span goes with it
            view.setText(spans(i, block.text), TextView.BufferType.SPANNABLE);
            if (i == heardBlock) attach(view);
            return view;
        }

        private CharSequence spans(int row, String text) {
            boolean sentence = current >= 0 && loaded.sentences != null && loaded.sentences.start(current).block == row;
            boolean word = marked != null && markedBlock == row && marked.end <= text.length();
            if (!sentence && !word) return text;
            SpannableString s = new SpannableString(text);
            if (sentence) {
                int a = loaded.sentences.start(current).offset, b = Math.min(loaded.sentences.end(current).offset, text.length());
                if (a < b) s.setSpan(new BackgroundColorSpan(getColor(R.color.selected)), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (word) s.setSpan(new BackgroundColorSpan(getColor(R.color.read_mark)), marked.start, marked.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            return s;
        }
    }
}
