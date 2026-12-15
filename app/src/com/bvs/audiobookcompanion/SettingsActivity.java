package com.bvs.audiobookcompanion;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.os.Bundle;
import android.speech.RecognitionSupport;
import android.speech.RecognitionSupportCallback;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

/** The language of recognition and the transfer of saved words to Anki. */
public final class SettingsActivity extends Activity {
    private static final ExecutorService ANKI_WORKER = Executors.newSingleThreadExecutor();

    private record Transfer(CompletableFuture<WordActions.Counts> result) {}

    private SharedPreferences settings;
    private RadioGroup languages;
    /** null while unknown: the query has not answered or failed, so nothing is marked missing. */
    private List<String> installedLanguages;
    private final SharedPreferences.OnSharedPreferenceChangeListener languageWatch = (p, key) -> {
        if (!CaptureService.PREF_LANGUAGE.equals(key)) return;
        RadioButton selected = languages.findViewById(languages.getCheckedRadioButtonId());
        if (selected != null && language(this).equals(selected.getTag())) return;
        // The run has rolled back from a model that is gone: ask the phone again, the list may be stale.
        showLanguages(installedLanguages);
        if (this.recognizer == null) findLanguages();
    };
    private TextView languageNote, ankiStatus, transferStatus;
    private Button transferButton;
    private Transfer transfer;
    private boolean transferring, asked;
    private SpeechRecognizer recognizer;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        settings = getSharedPreferences(WordCard.PREFS, MODE_PRIVATE);
        int pad = Ui.dp(this, 16);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(pad, 0, pad, pad);

        content.addView(label(R.string.settings_language, 20, R.color.text));
        languages = new RadioGroup(this);
        content.addView(languages, MATCH_PARENT, WRAP_CONTENT);
        languageNote = label(0, 15, R.color.muted);
        content.addView(languageNote);
        showLanguages(null);
        settings.registerOnSharedPreferenceChangeListener(languageWatch);
        findLanguages();

        content.addView(nightSwitch(), MATCH_PARENT, WRAP_CONTENT);

        TextView anki = label(R.string.settings_anki, 20, R.color.text);
        anki.setPadding(0, Ui.dp(this, 28), 0, Ui.dp(this, 8));
        content.addView(anki);
        ankiStatus = label(0, 15, R.color.muted);
        content.addView(ankiStatus);
        transferButton = Ui.bigButton(this, false);
        transferButton.setMaxLines(2);
        transferButton.setText(R.string.settings_transfer);
        transferButton.setOnClickListener(v -> requestTransfer());
        content.addView(transferButton, MATCH_PARENT, Ui.dp(this, 64));
        transferStatus = label(0, 15, R.color.muted);
        transferStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(transferStatus);

        ScrollView scroll = new ScrollView(this);
        Ui.scrollbar(scroll, getColor(R.color.text));
        scroll.addView(content);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.addView(header(), MATCH_PARENT, WRAP_CONTENT);
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH_PARENT, 0, 1));
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(getColor(R.color.background));
        setContentView(root);
        getWindow().setStatusBarColor(getColor(R.color.background));   // as on the main screen
        getWindow().setNavigationBarColor(getColor(R.color.background));
        boolean night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getInsetsController().setSystemBarsAppearance(night ? 0 : bars, bars);

        if (saved != null) transferStatus.setText(saved.getCharSequence("transferStatus"));
        if (getLastNonConfigurationInstance() instanceof Transfer running) watchTransfer(running);
    }

    private LinearLayout header() {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(getColor(R.color.surface));
        header.setMinimumHeight(Ui.dp(this, 64));
        Button back = Ui.button(this, false);
        back.setText("←");
        back.setTextSize(24);
        back.setContentDescription(getString(R.string.back));
        back.setOnClickListener(v -> finish());
        header.addView(back, new LinearLayout.LayoutParams(Ui.dp(this, 64), Ui.dp(this, 64)));
        TextView title = label(R.string.settings, 20, R.color.text);
        title.setPadding(0, 0, 0, 0);
        header.addView(title);
        return header;
    }

    private TextView label(int text, int size, int color) {
        TextView t = new TextView(this);
        if (text != 0) t.setText(text);
        t.setTextSize(size);
        t.setTextColor(getColor(color));
        t.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 4));
        return t;
    }

    // ---------------------------------------------------------------- night

    /** Night colors for this app only, whatever the phone's theme; Android keeps the choice and redraws the screens. */
    private Switch nightSwitch() {
        Switch night = new Switch(this);
        night.setText(R.string.settings_night);
        night.setTextSize(18);
        night.setTextColor(getColor(R.color.text));
        night.setMinHeight(Ui.dp(this, 56));
        night.setPadding(0, Ui.dp(this, 20), 0, 0);
        int[][] states = {{android.R.attr.state_checked}, {}};
        night.setThumbTintList(new android.content.res.ColorStateList(states,
                new int[] {getColor(R.color.accent), getColor(R.color.muted)}));
        night.setTrackTintList(new android.content.res.ColorStateList(states,
                new int[] {getColor(R.color.accent) & 0x80FFFFFF, getColor(R.color.muted) & 0x80FFFFFF}));
        int mode = getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        night.setChecked(mode == android.content.res.Configuration.UI_MODE_NIGHT_YES);
        night.setOnCheckedChangeListener((v, checked) -> getSystemService(android.app.UiModeManager.class)
                .setApplicationNightMode(checked ? android.app.UiModeManager.MODE_NIGHT_YES : android.app.UiModeManager.MODE_NIGHT_NO));
        return night;
    }

    // ---------------------------------------------------------------- language

    /** Only what the phone can recognize offline right now; asked of the same recognizer the runs use. */
    private void findLanguages() {
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) return;
        recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(this);
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        recognizer.checkRecognitionSupport(intent, getMainExecutor(), new RecognitionSupportCallback() {
            @Override public void onSupportResult(RecognitionSupport s) {
                if (!isDestroyed()) showLanguages(s.getInstalledOnDeviceLanguages());
                dropRecognizer();
            }
            @Override public void onError(int error) { dropRecognizer(); }
        });
    }

    private void dropRecognizer() {
        if (recognizer != null) recognizer.destroy();
        recognizer = null;
    }

    private void showLanguages(List<String> installed) {
        installedLanguages = installed;
        String current = language(this);
        List<String> tags = new ArrayList<>();
        tags.add(CaptureService.DEFAULT_LANGUAGE);
        if (installed != null) for (String tag : installed) if (!tags.contains(tag)) tags.add(tag);
        if (!tags.contains(current)) tags.add(current);   // chosen before its model was removed
        languages.setOnCheckedChangeListener(null);
        languages.clearCheck();   // else check() of the same id after removeAllViews() is a no-op
        languages.removeAllViews();
        for (int i = 0; i < tags.size(); i++) {
            String tag = tags.get(i);
            boolean available = installed == null || installed.contains(tag);
            RadioButton b = new RadioButton(this);
            b.setId(i + 1);
            b.setTag(tag);
            b.setText(available ? name(tag) : name(tag) + " — " + getString(R.string.settings_language_missing));
            b.setEnabled(available);
            b.setTextSize(18);
            b.setTextColor(getColor(available ? R.color.text : R.color.muted));
            b.setButtonTintList(android.content.res.ColorStateList.valueOf(getColor(available ? R.color.accent : R.color.muted)));
            b.setMinHeight(Ui.dp(this, 56));
            languages.addView(b, MATCH_PARENT, WRAP_CONTENT);
            if (tag.equals(current)) languages.check(b.getId());
        }
        languages.setOnCheckedChangeListener((g, id) -> {
            settings.edit().putString(CaptureService.PREF_LANGUAGE, (String) g.findViewById(id).getTag()).apply();
            showNote();
        });
        showNote();
    }

    private void showNote() {
        boolean english = Words.isEnglish(language(this));
        String note = getString(english ? R.string.settings_language_en : R.string.settings_language_other);
        languageNote.setText(note);
    }

    /** "English (United States)" in the language of the interface. */
    static String name(String tag) {
        Locale l = Locale.forLanguageTag(tag);
        String name = l.getDisplayName();
        return name.isEmpty() ? tag : Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    static String language(Context c) {
        return c.getSharedPreferences(WordCard.PREFS, MODE_PRIVATE)
                .getString(CaptureService.PREF_LANGUAGE, CaptureService.DEFAULT_LANGUAGE);
    }

    // ---------------------------------------------------------------- transfer to Anki

    @Override protected void onResume() {
        super.onResume();
        showNote();
        updateAnkiControls();
    }

    private void updateAnkiControls() {
        boolean available = AnkiDroid.isAvailable(this);
        int message = !available ? R.string.no_ankidroid
                : AnkiDroid.hasPermission(this) ? R.string.settings_transfer_about : R.string.settings_anki_no_access;
        ankiStatus.setText(message);
        transferButton.setVisibility(available ? View.VISIBLE : View.GONE);
        transferButton.setEnabled(!transferring);
        transferStatus.setVisibility(transferStatus.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private void requestTransfer() {
        if (transferring || !AnkiDroid.isAvailable(this)) return;
        if (AnkiDroid.hasPermission(this)) {
            startTransfer();
        } else if (!asked) {
            asked = true;
            requestPermissions(new String[]{AnkiDroid.PERMISSION}, WordCard.REQ_ANKI);
        } else {
            updateAnkiControls();
        }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request != WordCard.REQ_ANKI) return;
        asked = false;
        if (AnkiDroid.hasPermission(this)) startTransfer();
        else updateAnkiControls();
    }

    private void startTransfer() {
        Context app = getApplicationContext();
        String deck = settings.getString(WordCard.PREF_DECK, WordCard.DEFAULT_DECK);
        watchTransfer(new Transfer(CompletableFuture.supplyAsync(() -> {
            try {
                WordsTsv.Rows rows = new WordsTsv(WordCard.wordsFile(app)).read();
                return WordActions.transfer(rows, new AnkiDroid(app, deck)::add);
            } catch (IOException error) {
                throw new CompletionException(error);
            }
        }, ANKI_WORKER)));
    }

    private void watchTransfer(Transfer running) {
        transfer = running;
        transferring = true;
        transferStatus.setText(R.string.adding);
        updateAnkiControls();
        running.result().whenComplete((counts, error) -> runOnUiThread(() -> {
            if (transfer != running || isDestroyed() || isFinishing()) return;
            transferring = false;
            transferStatus.setText(error != null ? getText(R.string.settings_transfer_failed)
                    : getString(counts.stopped() ? R.string.settings_transfer_stopped : R.string.settings_transfer_result,
                            counts.added(), counts.duplicates(), counts.skipped()));
            updateAnkiControls();
        }));
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (!transferring) state.putCharSequence("transferStatus", transferStatus.getText());
    }

    @Override public Object onRetainNonConfigurationInstance() { return transfer; }

    @Override protected void onDestroy() {
        settings.unregisterOnSharedPreferenceChangeListener(languageWatch);
        dropRecognizer();
        super.onDestroy();
    }
}
