package com.bvs.audiobookcompanion;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Layout;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Start/Stop, pause and play of the player, and the feed; a tap on a word pauses the player and opens its {@link WordCard} in the lower half, the feed
 * stays in the upper one. From a PC:
 * {@code am start -n com.bvs.audiobookcompanion/.MainActivity --es file clip.wav [--ez formatting false]}
 * recognizes a file from Android/data/(package)/files without capturing anything; {@code --es deck "A::B"}
 * sets the Anki deck for good.
 */
public class MainActivity extends Activity {
    private static final int REQ_PERMISSIONS = 1;
    private static final int REQ_CAPTURE = 2;
    private static final String PREF_BOOK_ASKED = "book_asked";

    private static final int MAX_SCREENS = 3;
    private static final int KEPT_SCREENS = 2;
    private static final int KEEP = Integer.MIN_VALUE;

    // The owner taps while he runs. In dp: how far from a word a tap still means it, how far the finger may slip.
    private static final int REACH_X = 40;
    private static final int REACH_Y = 8;
    private static final int SLIP = 18;
    private static final int QUIET_MS = 350;

    /** Only what the buttons don't tell: why the listening has ended by itself or has not begun, an error of the feed. */
    private TextView message;
    private TextView progress;
    private ListView list;
    private TextView hint;
    private Button button;
    private Button book;
    private Button clear;
    private CheckBox keepScreenOn;
    private WordCard card;
    private Player player;
    private final Feed feed = new Feed();
    /**
     * The end of the feed stays in sight until the owner scrolls away from it, and again once he is back there.
     * Does not change while the card is open.
     */
    private boolean follow = true;
    private boolean touching;
    /** Until then (uptime) touches are dropped: the second tap of a shaking hand would hit what has just come under it. */
    private long quietUntil;
    private boolean dropping;
    /** The word of the open card and its row. Rows are only added at the end while the card is open. */
    private Words marked;
    private int markedRow = -1;
    /** Where that row goes when the card takes its half of the screen. */
    private int markedTop = KEEP;
    private boolean night;
    private final Runnable settled = this::showPlayer;
    private final AudioManager.AudioPlaybackCallback playback = new AudioManager.AudioPlaybackCallback() {
        @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) { followPlayer(); }
    };

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        player = new Player(this);
        int pad = dp(20);
        button = Ui.button(this, true);   // see show()
        button.setOnClickListener(v -> onButton());
        book = Ui.bigButton(this, true);
        book.setOnClickListener(v -> {
            Ui.buzz(v);
            quiet();
            player.toggle();
            followPlayer();
        });
        clear = Ui.button(this, false);
        clear.setText(R.string.clear);
        clear.setOnClickListener(v -> new AlertDialog.Builder(this).setMessage(R.string.clear_question)
                .setPositiveButton(R.string.clear, (d, w) -> clear()).setNegativeButton(R.string.no, null).show());
        // The phone's own "never turn off" may be limited by a device administrator.
        // Works only while this window is visible.
        keepScreenOn = new CheckBox(this);
        keepScreenOn.setText(R.string.keep_screen_on);
        keepScreenOn.setTextSize(15);   // as the buttons of the row
        keepScreenOn.setMaxLines(1);
        keepScreenOn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        keepScreenOn.setTextColor(getColor(R.color.text));
        keepScreenOn.setButtonTintList(android.content.res.ColorStateList.valueOf(getColor(R.color.accent)));
        keepScreenOn.setChecked(getPreferences(MODE_PRIVATE).getBoolean("keepScreenOn", true));
        keepScreenOn.setOnCheckedChangeListener((v, on) -> {
            getPreferences(MODE_PRIVATE).edit().putBoolean("keepScreenOn", on).apply();
            applyKeepScreenOn();
        });
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        button.setMinWidth(dp(88));   // the row does not move when Start becomes Stop
        bar.addView(button, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        // Between the buttons, so that Clear is far from Stop. Only the box and its text react, not the free place around;
        // with a very large font it is the text that gives way, not the buttons.
        FrameLayout middle = new FrameLayout(this);
        middle.addView(keepScreenOn, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48), Gravity.CENTER));
        bar.addView(middle, new LinearLayout.LayoutParams(0, dp(48), 1));
        bar.addView(clear, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)));
        Button settings = Ui.button(this, false);
        settings.setText("⚙");
        settings.setTextSize(22);
        settings.setContentDescription(getString(R.string.settings));
        settings.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        bar.addView(settings, new LinearLayout.LayoutParams(dp(48), dp(48)));
        message = new TextView(this);
        message.setTextSize(15);
        message.setTextColor(getColor(R.color.text));
        message.setPadding(dp(8), dp(4), dp(8), dp(4));
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setBackgroundColor(getColor(R.color.surface));
        top.setPadding(dp(12), dp(8), dp(8), dp(8));
        top.addView(bar);
        top.addView(message);

        // The phrase in progress is the footer: it changes several times a second, the rows above don't.
        progress = line();
        progress.setTextColor(getColor(R.color.live));
        list = new ListView(this) {
            private boolean tap;
            private Hit hit;
            private float x, y;
            /** A long press on a finished phrase: then the finger selects words of that phrase. */
            private Hit anchor, selection;
            private final Runnable select = () -> {
                if (!tap || hit == null || hit.phrase == null || !latin(hit.words.word())) return;
                anchor = selection = hit;
                Ui.buzz(this);
                mark(hit.words, feed.phrases.indexOf(hit.phrase));
            };

            @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
                super.onSizeChanged(w, h, oldW, oldH);   // forgets a position set before
                if (!card.isOpen()) {
                    if (follow) toEnd();
                } else if (markedTop != KEEP) {
                    setSelectionFromTop(markedRow, markedTop - getListPaddingTop());
                    markedTop = KEEP;
                }
            }

            @Override public boolean onInterceptTouchEvent(MotionEvent e) {
                boolean taken = super.onInterceptTouchEvent(e);
                // Taken before the rows have seen it: the tap stops a fling and does nothing else.
                if (taken && e.getActionMasked() == MotionEvent.ACTION_DOWN) tap = false;
                return taken;
            }

            @Override public boolean dispatchTouchEvent(MotionEvent e) {
                int action = e.getActionMasked();
                touching = action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL;
                if (anchor != null) return selecting(e, action);
                if (action == MotionEvent.ACTION_DOWN) {
                    tap = true;
                    x = e.getX();
                    y = e.getY();
                    hit = find(x, y);   // now: the text may change before the finger goes up
                    removeCallbacks(select);
                    postDelayed(select, ViewConfiguration.getLongPressTimeout());
                } else if (action == MotionEvent.ACTION_POINTER_DOWN || Math.hypot(e.getX() - x, e.getY() - y) > dp(SLIP)) {
                    tap = false;
                } else if (tap && action == MotionEvent.ACTION_MOVE) {
                    return true;   // the list would begin to scroll earlier
                }
                if (!tap || !touching) removeCallbacks(select);
                boolean handled = super.dispatchTouchEvent(e);
                if (tap && action == MotionEvent.ACTION_UP) {
                    if (hit != null) openCard(hit);
                    else card.close();   // a tap past the words; a scroll leaves it open
                }
                if (!touching) MainActivity.this.show();   // what came while the finger was down
                return handled;
            }

            /**
             * The list has seen only the down and small moves: it neither scrolls nor flings. The phrase can't change or
             * go away meanwhile, as the feed waits for the finger (see show()).
             */
            private boolean selecting(MotionEvent e, int action) {
                if (action == MotionEvent.ACTION_MOVE) {
                    Hit h = find(e.getX(), e.getY());
                    if (h != null && h.phrase == anchor.phrase) {
                        Words a = anchor.words, b = h.words;
                        Words range = Words.range(a.text, Math.min(a.start, b.start), Math.max(a.end, b.end));
                        if (range.start != selection.words.start || range.end != selection.words.end) {
                            selection = new Hit(range, Math.min(anchor.at, h.at), anchor.phrase);
                            mark(range, feed.phrases.indexOf(anchor.phrase));
                        }
                    }
                    return true;
                }
                if (action != MotionEvent.ACTION_UP && action != MotionEvent.ACTION_CANCEL) return true;
                Hit chosen = selection;
                anchor = selection = null;
                tap = false;
                touching = false;
                MotionEvent cancel = MotionEvent.obtain(e);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                if (action == MotionEvent.ACTION_UP) openCard(chosen);
                else if (card.isOpen()) card.close();   // the card would show another word than the marked one
                else mark(null, -1);
                MainActivity.this.show();
                return true;
            }
        };
        list.setDivider(null);
        list.setClipToPadding(false);
        list.setPadding(0, dp(8), 0, dp(12));
        list.setSelector(android.R.color.transparent);
        list.addFooterView(progress, null, false);
        list.setAdapter(feed);
        list.setOnScrollListener(new AbsListView.OnScrollListener() {
            @Override public void onScrollStateChanged(AbsListView v, int state) {
                if (state != SCROLL_STATE_IDLE && !card.isOpen()) follow = false;
            }
            @Override public void onScroll(AbsListView v, int first, int visible, int total) {}
        });

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.addView(top);
        hint = line();
        hint.setTextSize(17);
        hint.setTextColor(getColor(R.color.muted));
        hint.setText(R.string.hint);
        hint.setPadding(pad, dp(28), pad, 0);
        FrameLayout text = new FrameLayout(this);
        text.addView(list);
        text.addView(hint);
        column.addView(text, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        card = new WordCard(this, () -> {
            book.setVisibility(View.VISIBLE);
            quiet();
            mark(null, -1);
            player.resume();
            followPlayer();
            show();
        });
        // The same weight as the feed: exactly a half each, whatever the number of senses.
        column.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        // What is needed on the run: under the thumb, the way on always in the same place.
        FrameLayout bottom = new FrameLayout(this);
        bottom.setBackgroundColor(getColor(R.color.surface));
        bottom.setPadding(dp(12), dp(8), dp(12), dp(8));
        bottom.setElevation(dp(12));   // as the card: its shadow must not fall on the buttons
        bottom.addView(book, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(Ui.BIG)));
        bottom.addView(card.buttons, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(Ui.BIG)));
        column.addView(bottom);
        FrameLayout root = new FrameLayout(this);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(getColor(R.color.background));
        root.addView(column);
        setContentView(root);
        night = isNight(getResources().getConfiguration());
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(night ? 0 : bars, bars);
        getWindow().setStatusBarColor(getColor(R.color.background));   // Android 15 draws the root there anyway
        getWindow().setNavigationBarColor(getColor(R.color.background));
        WordCard.prepare(getApplicationContext());
        if (saved == null) fromIntent(getIntent());
    }

    private static boolean isNight(Configuration c) {
        return (c.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Only day and night need new views; the card is closed first, so that the player goes on. */
    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (isNight(c) == night) return;
        card.close();
        recreate();
    }

    @Override public void onBackPressed() {
        if (card.isOpen()) card.close();
        else super.onBackPressed();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        fromIntent(intent);
    }

    private void fromIntent(Intent i) {
        String deck = i.getStringExtra("deck");
        if (deck != null) askDeck(deck);
        String file = i.getStringExtra(CaptureService.EXTRA_FILE);
        if (file == null || CaptureService.active) return;
        startForegroundService(new Intent(this, CaptureService.class).putExtra(CaptureService.EXTRA_FILE, file)
                .putExtra(CaptureService.EXTRA_FORMATTING, i.getBooleanExtra(CaptureService.EXTRA_FORMATTING, true))
                .putExtra(CaptureService.EXTRA_RESTART, i.getIntExtra(CaptureService.EXTRA_RESTART, 0))
                .putExtra(CaptureService.EXTRA_WAV, i.getBooleanExtra(CaptureService.EXTRA_WAV, false)));
    }

    /** Any app can send this intent, so only the owner decides where the cards go. */
    private void askDeck(String deck) {
        new AlertDialog.Builder(this).setMessage(getString(R.string.deck_question, deck))
                .setPositiveButton(R.string.yes, (d, w) -> getSharedPreferences(WordCard.PREFS, MODE_PRIVATE).edit()
                        .putString(WordCard.PREF_DECK, deck).apply())
                .setNegativeButton(R.string.no, null).show();
    }

    @Override protected void onStart() {
        super.onStart();
        CaptureService.onChange = this::show;
        getSystemService(AudioManager.class).registerAudioPlaybackCallback(playback, null);
        if (!card.isOpen()) follow = true;   // back from the translator: the line of the card stays in place
        show();
        list.post(this::show);   // the feed can be trimmed only after the layout
    }

    @Override protected void onResume() {
        super.onResume();
        card.setAnkiAvailable(AnkiDroid.isAvailable(this));
    }

    @Override protected void onStop() {
        getSystemService(AudioManager.class).unregisterAudioPlaybackCallback(playback);
        CaptureService.onChange = null;
        super.onStop();
    }

    private void quiet() { quietUntil = SystemClock.uptimeMillis() + QUIET_MS; }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN) dropping = e.getEventTime() < quietUntil;
        return dropping || super.dispatchTouchEvent(e);
    }

    private void onButton() {
        if (CaptureService.active) {
            // A start needs the consent to the capture again, so not by accident.
            new AlertDialog.Builder(this).setMessage(R.string.stop_question)
                    .setPositiveButton(R.string.stop, (d, w) -> {
                        if (!CaptureService.active) return;
                        startService(new Intent(this, CaptureService.class).setAction(CaptureService.ACTION_STOP));
                    }).setNegativeButton(R.string.no, null).show();
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS},
                    REQ_PERMISSIONS);
        } else {
            askToStart();
        }
    }

    private void askToStart() { if (!askBook()) askCapture(); }

    /** Once: the title of the book for the cards. Everything else works without it. */
    private boolean askBook() {
        SharedPreferences p = getSharedPreferences(WordCard.PREFS, MODE_PRIVATE);
        if (BookAccess.granted(this) || p.getBoolean(PREF_BOOK_ASKED, false)) return false;
        p.edit().putBoolean(PREF_BOOK_ASKED, true).apply();
        new AlertDialog.Builder(this).setMessage(R.string.book_question)
                .setPositiveButton(R.string.open_settings, (d, w) -> {
                    Intent page = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                                    BookAccess.component(this).flattenToString());
                    if (!open(page) && !open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))) askCapture();
                }).setNegativeButton(R.string.no, (d, w) -> askCapture()).show();
        return true;
    }

    @Override public void onRequestPermissionsResult(int req, String[] names, int[] results) {
        if (req == WordCard.REQ_ANKI) card.onPermission();   // refused: the word goes to the file only
        if (req == REQ_PERMISSIONS && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) askToStart();
    }

    private boolean open(Intent page) {
        try {
            startActivity(page);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }

    private void askCapture() {
        // The whole display, not one app: no app picker in the dialog.
        startActivityForResult(getSystemService(MediaProjectionManager.class)
                .createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()), REQ_CAPTURE);
    }

    @Override protected void onActivityResult(int req, int result, Intent data) {
        if (req != REQ_CAPTURE) return;
        if (result != RESULT_OK || data == null) {
            CaptureService.message = getString(R.string.not_allowed);
            show();
            return;
        }
        startForegroundService(new Intent(this, CaptureService.class)
                .putExtra(CaptureService.EXTRA_RESULT, result).putExtra(CaptureService.EXTRA_DATA, data));
    }

    private void applyKeepScreenOn() {
        if (CaptureService.active && keepScreenOn.isChecked()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void show() {
        applyKeepScreenOn();
        button.setText(CaptureService.active ? R.string.stop : R.string.start);
        Ui.style(button, CaptureService.active ? Ui.SECOND : Ui.MAIN);
        button.setEnabled(!CaptureService.stopping);   // the last phrase is still awaited
        showPlayer();
        // New rows make the list cancel the touch, and the message moves the list: the tap on a word would be lost.
        if (touching) return;
        showMessage(CaptureService.message);
        // Not in the scroll listener: after a pull past the end the list never reports that it is idle again.
        checkEnd();
        try {
            FeedStore store = CaptureService.feed(this);
            try {
                if (follow && !card.isOpen()) trim(store);
            } finally {
                feed.update(store);   // the new phrases are shown even if the old ones could not be removed
            }
        } catch (IOException e) {
            failed(e);
        }
        clear.setEnabled(feed.getCount() > 0);
        hint.setVisibility(feed.getCount() == 0 && CaptureService.progress.isEmpty() && !CaptureService.active
                ? View.VISIBLE : View.GONE);
        progress.setText(withMark(CaptureService.progress.strip(), feed.getCount()));
        if (follow && !card.isOpen()) toEnd();   // an open card: the line it came from stays in place
    }

    private void checkEnd() {
        if (!card.isOpen() && !list.canScrollVertically(1)) follow = true;
    }

    /** The footer may be not measured yet, so it is sent far above the top, and the list pulls its bottom edge back down. */
    private void toEnd() { list.setSelectionFromTop(list.getCount() - 1, -100_000); }

    private void openCard(Hit hit) {
        // The dictionary is English: a book in another language is only a transcript, and a tap must not stop the player.
        if (!latin(hit.words.word())) {
            card.close();   // as a tap past the words
            return;
        }
        int position = hit.phrase == null ? feed.getCount() : feed.phrases.indexOf(hit.phrase);
        // The same word once more: as Continue, the card closes and the book goes on.
        if (card.isOpen() && marked != null && markedRow == position
                && marked.start == hit.words.start && marked.end == hit.words.end) {
            card.close();
            return;
        }
        checkEnd();
        markedTop = KEEP;
        if (!card.isOpen()) quiet();
        bringInSight(hit);
        Ui.buzz(list);
        player.pause();
        followPlayer();
        mark(hit.words, position);
        book.setVisibility(View.INVISIBLE);
        card.open(hit.words, hit.phrase == null ? CaptureService.source : hit.phrase.source);
    }

    static boolean latin(String word) {
        return word.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.LATIN);
    }

    /** The row is looked for anew: a layout while the finger was down may have given the view to another phrase. */
    private void bringInSight(Hit hit) {
        View row = null;
        for (int i = 0; i < list.getChildCount() && row == null; i++) {
            if (phraseOf(list.getChildAt(i)) == hit.phrase) row = list.getChildAt(i);
        }
        if (row == null) return;
        TextView text = textOf(row);
        Layout l = text.getLayout();
        if (l == null || hit.at >= text.length()) return;
        int line = l.getLineForOffset(hit.at);
        int textTop = row.getTop() + (row == text ? 0 : text.getTop()) + text.getTotalPaddingTop();
        int top = textTop + l.getLineTop(line);
        int bottom = textTop + l.getLineBottom(line);
        if (card.isOpen()) {
            // From word to word the feed moves only if the line is cut.
            if (top < 0) list.scrollListBy(top);
            else if (bottom > list.getHeight()) list.scrollListBy(bottom - list.getHeight());
        } else {
            // One more line below stays in sight; of the next phrase, if this is the last line.
            bottom += text.getLineHeight() + (line == l.getLineCount() - 1 ? text.getPaddingBottom() + text.getPaddingTop() : 0);
            int up = Math.min(top, Math.max(0, bottom - list.getHeight() / 2));
            markedTop = row.getTop() - up;
        }
    }

    private TextView textOf(View row) { return row == progress ? progress : (TextView) ((ViewGroup) row).getChildAt(1); }

    /** Null for the phrase in progress. Not by the number of the row: the feed may be ahead of the rows on the screen. */
    private FeedStore.Phrase phraseOf(View row) { return (FeedStore.Phrase) row.getTag(); }

    private void mark(Words words, int row) {
        marked = words;
        markedRow = row;
        feed.notifyDataSetChanged();
    }

    /** The phrase in progress still changes, so the word is looked for anew. */
    private CharSequence withMark(String text, int row) {
        Words w = marked == null || row != markedRow ? null : marked.in(text);
        if (w == null) return text;
        SpannableString s = new SpannableString(text);
        s.setSpan(new BackgroundColorSpan(getColor(R.color.selected)), w.start, w.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    private void showPlayer() {
        boolean playing = player.playing();
        book.setText(Ui.withIcon(this, playing ? R.drawable.pause : R.drawable.play,
                getString(playing ? R.string.pause : R.string.play)));
        book.setContentDescription(getString(playing ? R.string.book_pause : R.string.book_play));
    }

    /** Shows the player now and once more when it has settled: it may not obey, or obey late. */
    private void followPlayer() {
        showPlayer();
        book.removeCallbacks(settled);
        book.postDelayed(settled, Player.SETTLE_MS + 100);
    }

    private void failed(IOException e) {
        showMessage(getString(R.string.feed_failed, e.getMessage()));
    }

    private void showMessage(String text) {
        message.setText(text);
        message.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void clear() {
        card.close();
        follow = true;
        try {
            CaptureService.feed(this).dropBefore(Long.MAX_VALUE);
            show();
        } catch (IOException e) {
            failed(e);
        }
    }

    /**
     * Once the feed is about {@link #MAX_SCREENS} screens long, only the last {@link #KEPT_SCREENS} stay. Screens of the
     * phone, not of a small window. Never while the owner reads further up: only at the end of the feed.
     */
    private void trim(FeedStore store) throws IOException {
        int width = list.getWidth() - progress.getPaddingLeft() - progress.getPaddingRight();
        if (width <= 0) return;   // not laid out yet
        int screen = getWindowManager().getMaximumWindowMetrics().getBounds().height();
        List<FeedStore.Phrase> all = store.last(store.size());
        long height = 0, keepFrom = 0;
        for (int i = all.size() - 1; i >= 0; i--) {
            FeedStore.Phrase p = all.get(i);
            int lines = 1 + (int) (progress.getPaint().measureText(p.text) / width);
            height += (long) lines * progress.getLineHeight() + progress.getPaddingTop() + progress.getPaddingBottom();
            if (i == 0 || !all.get(i - 1).run.equals(p.run)) {   // the date above a run, see Feed
                height += progress.getLineHeight() + progress.getPaddingTop() + progress.getPaddingBottom();
            }
            if (height <= (long) KEPT_SCREENS * screen) keepFrom = p.id;
            if (height > (long) MAX_SCREENS * screen) {
                store.dropBefore(keepFrom == 0 ? all.get(all.size() - 1).id : keepFrom);
                return;
            }
        }
    }

    private TextView line() {
        TextView t = new TextView(this);
        t.setTextSize(20);
        t.setLineSpacing(0, 1.3f);
        t.setPadding(dp(20), dp(7), dp(20), dp(7));
        return t;
    }

    private int dp(int n) { return Ui.dp(this, n); }

    /** What a tap means: the word, a place in its tapped line (a hyphen may break a word), its phrase or null for the one in progress. */
    private record Hit(Words words, int at, FeedStore.Phrase phrase) {}

    /** The word nearest to this place of the list, null if none is in reach. */
    private Hit find(float x, float y) {
        Hit best = null;
        double nearest = 1;   // the edge of the reach
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            TextView text = textOf(row);
            Layout l = text.getLayout();
            if (l == null) continue;
            String s = text.getText().toString();
            float left = x - text.getTotalPaddingLeft();
            float top = y - row.getTop() - (row == text ? 0 : text.getTop()) - text.getTotalPaddingTop();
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
                    best = new Hit(w, Math.max(w.start, from), phraseOf(row));
                }
            }
        }
        return best;
    }

    private static double outside(float v, float from, float to) { return Math.max(0, Math.max(from - v, v - to)); }

    /** Finished phrases; a run starts with its date and source. */
    private final class Feed extends BaseAdapter {
        private SimpleDateFormat date;   // made with the first head: there are no resources yet when the feed is created
        private List<FeedStore.Phrase> phrases = List.of();
        private int changes = -1;

        void update(FeedStore store) {
            if (store.changes() == changes) return;
            changes = store.changes();
            phrases = store.last(store.size());
            notifyDataSetChanged();
        }

        @Override public int getCount() { return phrases.size(); }
        @Override public Object getItem(int i) { return phrases.get(i); }
        @Override public long getItemId(int i) { return phrases.get(i).id; }
        @Override public boolean isEnabled(int i) { return false; }

        @Override public View getView(int i, View old, ViewGroup parent) {
            LinearLayout row = (LinearLayout) old;
            if (row == null) {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                TextView head = line();
                head.setTextSize(13);
                head.setTextColor(getColor(R.color.muted));
                row.addView(head);
                TextView text = line();
                text.setTextColor(getColor(R.color.text));
                row.addView(text);
            }
            FeedStore.Phrase p = phrases.get(i);
            row.setTag(p);
            boolean first = i == 0 || !phrases.get(i - 1).run.equals(p.run);
            TextView head = (TextView) row.getChildAt(0);
            head.setVisibility(first ? View.VISIBLE : View.GONE);
            if (first && date == null) date = new SimpleDateFormat("d MMMM, HH:mm", Locale.forLanguageTag(getString(R.string.language)));
            if (first) head.setText(date.format(new Date(p.wall)) + (p.source.isEmpty() ? "" : " · " + p.source));
            TextView text = (TextView) row.getChildAt(1);
            text.setText(withMark(p.text, i));
            return row;
        }
    }
}
