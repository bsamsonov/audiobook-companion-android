package com.bvs.audiobookcompanion;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.util.Log;

final class AnkiDroid {
    static final String PERMISSION = "com.ichi2.anki.permission.READ_WRITE_DATABASE";
    enum Result { ADDED, DUPLICATE, NO_ANKIDROID, NO_PERMISSION, FAILED }

    private static final String AUTHORITY = "com.ichi2.anki.flashcards";
    private static final String TAG = "AnkiDroid";
    private static final Uri ROOT = Uri.parse("content://" + AUTHORITY);
    private static final Uri MODELS = Uri.withAppendedPath(ROOT, "models");
    private static final Uri DECKS = Uri.withAppendedPath(ROOT, "decks");
    private static final Uri NOTES = Uri.withAppendedPath(ROOT, "notes");
    private static final Uri NOTES_V2 = Uri.withAppendedPath(ROOT, "notes_v2");
    private static final String MODEL_NAME = "English Audiobooks (audiobook_companion)";
    private static final String FIELD_NAMES = String.join(AnkiFormat.SEPARATOR,
            "Word", "IPA", "Translation", "Example", "Source");
    private static final String CSS = """

            .card { font-family: sans-serif; font-size: 22px; text-align: center; }
            .word { font-size: 30px; font-weight: bold; }
            .ipa { color: #888; font-size: 18px; }
            .example { font-style: italic; margin-top: 14px; font-size: 18px; }
            .source { color: #aaa; font-size: 12px; margin-top: 18px; }
            """;
    private static final String ENGLISH = "<div class=\"word\">{{Word}}</div>"
            + "{{#IPA}}<div class=\"ipa\">{{IPA}}</div>{{/IPA}}"
            + "{{#Example}}<div class=\"example\">{{Example}}</div>{{/Example}}"
            + "{{tts en_US:Word}}";
    private static final String RUSSIAN = "<div>{{Translation}}</div>";
    private static final String FRONT = "{{FrontSide}}<hr id=\"answer\">";
    private static final String SOURCE = "<div class=\"source\">{{Source}}</div>";
    private static final String[][] TEMPLATES = {
            {"EN -> RU", ENGLISH, FRONT + RUSSIAN + SOURCE},
            {"RU -> EN", RUSSIAN, FRONT + ENGLISH + SOURCE}
    };

    private final Context context;
    private final String deckName;

    AnkiDroid(Context context, String deckName) {
        this.context = context.getApplicationContext();
        this.deckName = deckName;
    }

    @SuppressWarnings("deprecation")
    static boolean isAvailable(Context context) {
        return context.getPackageManager().resolveContentProvider(AUTHORITY, 0) != null;
    }

    static boolean hasPermission(Context context) {
        return context.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Blocking. Reports provider failures without logging note fields. */
    Result add(Card card) {
        return Retry.run(() -> addOnce(card), Result.FAILED, 2, 1500);
    }

    private Result addOnce(Card card) {
        synchronized (AnkiDroid.class) {
            String stage = "Checking provider access";
            try {
                if (!isAvailable(context)) return Result.NO_ANKIDROID;
                if (!hasPermission(context)) return Result.NO_PERMISSION;
                if (card == null || card.word == null || Whitespace.isBlank(card.word)) throw new Failure("Word is empty");

                ContentResolver resolver = context.getContentResolver();
                stage = "Reading note type";
                Uri model = findModel(resolver);
                if (model != null) {
                    checkTemplates(resolver, model);
                    stage = "Checking for duplicate notes";
                    if (isDuplicate(resolver, ContentUris.parseId(model), card.word)) return Result.DUPLICATE;
                }
                if (card.translation == null || Whitespace.isBlank(card.translation)) throw new Failure("Translation is empty");

                stage = "Preparing deck";
                long deckId = findOrCreateDeck(resolver);
                if (model == null) {
                    stage = "Creating note type";
                    model = createModel(resolver, deckId);
                    checkTemplates(resolver, model);
                }
                stage = "Adding note";
                addNote(resolver, ContentUris.parseId(model), deckId, card);
                return Result.ADDED;
            } catch (Failure e) {
                Log.w(TAG, e.getMessage());
                if (e.cold) throw e;   // a provider still starting up answers with nothing: once more, as for any exception
                return Result.FAILED;
            } catch (RuntimeException e) {
                Log.w(TAG, stage + ": " + e.getClass().getSimpleName());
                throw e;
            }
        }
    }

    private static Uri findModel(ContentResolver resolver) {
        try (Cursor models = query(resolver, MODELS, "_id", "name", "field_names")) {
            while (models.moveToNext()) {
                if (!MODEL_NAME.equals(models.getString(1))) continue;
                if (!FIELD_NAMES.equals(models.getString(2))) throw new Failure("Note type has unexpected fields");
                return ContentUris.withAppendedId(MODELS, models.getLong(0));
            }
        }
        return null;
    }

    private long findOrCreateDeck(ContentResolver resolver) {
        try (Cursor decks = query(resolver, DECKS, "deck_id", "deck_name", "deck_dyn")) {
            while (decks.moveToNext()) {
                if (!deckName.equalsIgnoreCase(decks.getString(1))) continue;
                if (Boolean.parseBoolean(decks.getString(2))) throw new Failure("Target deck is filtered");
                return decks.getLong(0);
            }
        }
        ContentValues values = new ContentValues();
        values.put("deck_name", deckName);
        Uri deck = resolver.insert(DECKS, values);
        if (deck == null) throw new Failure("Deck insertion failed", true);
        return ContentUris.parseId(deck);
    }

    private static Uri createModel(ContentResolver resolver, long deckId) {
        ContentValues values = new ContentValues();
        values.put("name", MODEL_NAME);
        values.put("field_names", FIELD_NAMES);
        values.put("num_cards", TEMPLATES.length);
        values.put("css", CSS);
        values.put("deck_id", deckId);
        Uri model = resolver.insert(MODELS, values);
        if (model == null) throw new Failure("Note type insertion failed", true);

        Uri templates = Uri.withAppendedPath(model, "templates");
        for (int i = 0; i < TEMPLATES.length; i++) {
            ContentValues template = new ContentValues();
            template.put("card_template_name", TEMPLATES[i][0]);
            template.put("question_format", TEMPLATES[i][1]);
            template.put("answer_format", TEMPLATES[i][2]);
            if (resolver.update(ContentUris.withAppendedId(templates, i), template, null, null) != template.size()) {
                throw new Failure("Note type template update was incomplete");
            }
        }
        return model;
    }

    private static void checkTemplates(ContentResolver resolver, Uri model) {
        // The provider cannot delete a model after a failed template update: such a one still has the provider's
        // own template names. The contents are not compared, the owner may change the look of the cards.
        Uri templates = Uri.withAppendedPath(model, "templates");
        try (Cursor rows = query(resolver, templates, "ord", "card_template_name")) {
            if (rows.getCount() != TEMPLATES.length) throw new Failure("Note type has an unexpected template count");
            for (int i = 0; rows.moveToNext(); i++) {
                if (rows.getInt(0) != i || !TEMPLATES[i][0].equals(rows.getString(1))) {
                    throw new Failure("Note type templates are incomplete or incompatible");
                }
            }
        }
    }

    private static boolean isDuplicate(ContentResolver resolver, long modelId, String word) {
        // notes_v2 uses SQL, so the word never goes through Anki's browser search parser.
        try (Cursor notes = resolver.query(NOTES_V2, new String[]{"flds"}, "mid = ?",
                new String[]{Long.toString(modelId)}, null)) {
            if (notes == null) throw new Failure("Note query returned no cursor", true);
            while (notes.moveToNext()) {
                if (AnkiFormat.sameWord(notes.getString(0), word)) return true;
            }
            return false;
        }
    }

    private static void addNote(ContentResolver resolver, long modelId, long deckId, Card card) {
        ContentValues values = new ContentValues();
        values.put("mid", modelId);
        values.put("flds", AnkiFormat.fields(card));
        values.put("tags", "english audiobooks");
        // Only the bulk insert takes a deck; a single one puts the cards into the deck of the note type.
        Uri uri = NOTES.buildUpon().appendQueryParameter("deckId", Long.toString(deckId)).build();
        if (resolver.bulkInsert(uri, new ContentValues[]{values}) != 1) throw new Failure("Note insertion failed", true);
    }

    private static Cursor query(ContentResolver resolver, Uri uri, String... columns) {
        Cursor rows = resolver.query(uri, columns, null, null, null);
        if (rows == null) throw new Failure("Provider returned no cursor for " + uri.getPath(), true);
        return rows;
    }

    private static final class Failure extends RuntimeException {
        /** The provider gave nothing, which a cold AnkiDroid does: worth another try. The rest would fail again. */
        final boolean cold;

        Failure(String message) { this(message, false); }

        Failure(String message, boolean cold) {
            super(message);
            this.cold = cold;
        }
    }
}
