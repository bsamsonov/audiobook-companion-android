<img src="docs/icon.png" width="96" align="right" alt="The app icon: an open book in headphones">

# Audiobook Companion

An Android app for listening to English audiobooks when some of the words are new to you. It shows the text of what your
player is playing, and a tap on a word pauses the book, shows the Russian translation and lets you save the word to AnkiDroid.
Speech recognition and the dictionary work on the phone, without the internet.

<p align="center">
  <img src="docs/screenshots/1-text.png" width="250" alt="The text of the book with a large Play button below">
  <img src="docs/screenshots/2-word.png" width="250" alt="A tapped word with its Russian translation in the lower half">
  <img src="docs/screenshots/3-night.png" width="250" alt="The same screen at night, a word with two meanings">
</p>

## Why

The phone's own live captions disappear as soon as the book is paused, which is exactly when I want to look up a word.
They also have no way to translate a word or keep it. I wanted to go on using my usual player, for books and YouTube
alike, so this app works next to the player and does not replace it.

## What it does

- Captures the sound of other apps and recognizes it with the recognizer built into Android. The text stays on pause.
- A tap on a word pauses the player and opens its translation in the lower half of the screen. The text stays in sight, so
  you can tap one word after another. **Continue** closes the translation and starts the book again.
- Finds the dictionary form (*flew* → *fly*) and expressions (*gave up* → *give up*).
- Hold a word and slide to select a phrase within one sentence of the text; the phrase opens like a word.
- **To Anki** makes a card with the word, the meanings you picked and the sentence from the book. Saved words also go to a
  TSV file in Downloads, so nothing is lost without AnkiDroid.
- **Settings** (the gear in the row of buttons): the language of the book, from the recognition models installed on the
  phone, and **Transfer saved words to Anki**: words from the file that are not in Anki yet go to the deck. A book in
  another language gives only the text, without translation.
- Large buttons, and a tap that misses takes the nearest word: it is meant to be used on a run.
- Day and night colors, English and Russian interface.

## How it works

```
player → AudioPlaybackCapture → AudioPump → on-device SpeechRecognizer → PhraseTracker → OverlapFilter → text on screen
                                                                                                            ↓ tap
                                                       AnkiDroid / TSV ← word card ← WikDict dictionary ← Lemmatizer
```

| Class | Role |
|---|---|
| `CaptureService` | foreground service that holds the capture and the recognition |
| `AudioPump` | reads the sound, feeds it to the recognizer through a pipe, notices when the player is paused |
| `Engine` | keeps recognition sessions running; a new session first gets the last seconds of sound again |
| `PhraseTracker` | turns recognition events into phrases |
| `OverlapFilter` | removes words heard twice, after a restart or when the player rewinds after a pause |
| `Lemmatizer`, `Words`, `WordDict` | dictionary forms, expressions, dictionary lookup |
| `MainActivity`, `WordCard` | the screen and the translation |
| `AnkiDroid`, `WordsTsv` | saving words |
| `Player` | pauses and resumes whatever player is active |

The logic that does not need Android is plain Java and is tested without a device.
Why it is built this way, what was measured and what the recognizer turned out to do: [docs/design.md](docs/design.md).
The dictionary, its format and the rules for finding the base form of a word: [docs/dictionary.md](docs/dictionary.md).

## Read Along

A second launcher icon, "Read Along", plays the audiobook itself and shows its text: the sentence that is heard is highlighted and kept
in the upper part of the screen; a tap on a word pauses the book and opens the translation card, closing the card goes on.
Scroll the text yourself and the highlight stops pulling it: "Back to current" returns, "Play from here" plays from the first sentence on the screen.

1. Put the audio files (they play in the order of their names), one EPUB or FB2 of the same book and, if you have it, the sync map in one folder.
2. Make the map on a PC (whisper.cpp recognizes the audio, the text of the book is matched with it; needs `app/build.sh test` first):

       export WHISPER_CLI=~/tools/whisper.cpp/build/bin/whisper-cli WHISPER_MODEL=ggml-small.bin
       tools/align_book.py book.epub ch01.mp3 ch02.mp3 -o book.sync.tsv

3. Keep `book.sync.tsv` in the book folder, or, if that folder is not yours to write in, push it to the app's own folder
   `adb push book.sync.tsv /sdcard/Android/data/com.bvs.audiobookcompanion/files/sync/<folder name>.sync.tsv`.
4. In the app choose the folder. Without a map the text and the audio simply go on separately, and the previous/next buttons jump 15 seconds back and forward. Speed and another book are in the gear. So is the table of contents: each chapter shows when it starts, and a tap goes there, playing or paused as before; a chapter the audio does not have only scrolls the text.

## Recognition quality

Compared word by word with Whisper large-v3-turbo on the same sound (`tools/compare.py`). Whisper makes mistakes too, so this
is the difference between two recognizers, not an exact error rate. These are single runs of mine; the recordings are
copyrighted books, so they are not in the repository. [How to measure your own](docs/design.md#measuring-a-run).

| Source | Words | Difference (WER) | Gaps of 4+ words |
|---|---|---|---|
| Audiobook from a file, 1.1× speed, 15 min | 2277 | 2.9 % | 0 |
| Audiobook captured from a player, many invented words, 5.5 min | 832 | 9.9 % | 0 |
| YouTube reading, captured, 83 s | 182 | 8.8 % | 1, at the moment of Stop |

Mistakes fall mostly on names and rare words, and those are often the ones you want to look up.

## Status and limits

Version 0.12, an early version tried by its author on one phone: Samsung Galaxy S23, Android 16.

- Capture goes on with the **screen locked**: checked on this phone, over three minutes of reading with the screen off, no gaps in the text. Battery use is not measured.
- After a pause the player rewinds a little. The repeated words are removed from the text, but now and then a sentence or two appears twice.
- Needs Android 14+ and an on-device recognition model for the language of the book (English (US) by default). Other phones are not tested.
- An app may forbid capturing its sound; then there is nothing to recognize.
- Pause and play are sent as a media key, and Android decides which player gets it. With several players open it may be the wrong one.
- Android asks for permission to capture on every start.
- Translation is English → Russian only. Whole sentences open in Google Translate, if it is installed.

## Will it run on my phone?

- **Android 14 (API 34) or newer.** The APK will not install on Android 13 and older. Target SDK is 35 (Android 15). A build check
  (`app/build.sh api34`, run in CI) keeps the code within the Android 14 APIs.
- **Tested on one real phone:** Samsung Galaxy S23 with Android 16. Other phones and Android versions have not been tried.
- **Speech recognition needs an offline model.** The app uses the recognizer built into Android, which on most phones is
  Speech Services by Google, and the model for the language of the book has to be downloaded to the phone beforehand
  (English (US) by default). Without it there is no text. If your phone uses another recognition service, it may not work.
- **Any CPU:** the app is pure Java with no native libraries, so arm64, armv7 and x86 devices are all fine.
- **Phones first:** the layout is tuned for phone screens in portrait. Tablets and foldables have not been tried.
- **No `INTERNET` permission and no "all files" access.** Recognition and translation work offline; the optional
  "Translator" button hands the sentence (or a selected phrase) to Google Translate, or opens its website if the app is not installed.
  The Anki button needs [AnkiDroid](https://github.com/ankidroid/Anki-Android).
- **What it asks for:** the microphone permission (Android requires it for the recognizer), the consent to capture sound of other apps
  (asked on every start), notifications (for the foreground service), and access to AnkiDroid's database when you first save a
  word. It can also be given notification access, only to read the title, album and artist of what is playing, which name the book in the run log and on saved cards; it reads nothing else.
  Read Along reads the one folder you choose.
- **Installing an APK by hand:** Android asks to allow installs from the app that opens the file, and Play Protect may warn about an
  unknown developer. On recent Samsung phones (One UI 6.1.1 and newer) Auto Blocker is on by default and blocks such installs
  until it is turned off in Settings → Security and privacy.
- **The APK is a debug build,** signed with a key generated on the machine that built it. An APK built elsewhere has a different
  key, and one cannot update the other in place: uninstall first, which also clears the app's settings and saved positions.

## Build

No Gradle: `app/build.sh` calls the SDK tools directly. Needs JDK 17+, Python 3, `curl`, `zip` and the Android SDK with
`platforms;android-35`, `build-tools;35.0.0` and, to install over adb, `platform-tools` (in `ANDROID_HOME` or `~/Android/Sdk`).

```bash
app/build.sh test       # tests, no device needed
app/build.sh api34      # checks the sources against the Android 14 APIs (needs platforms;android-34)
app/build.sh            # app/build/app.apk; the first build downloads the dictionary (20 MB)
app/build.sh install    # build and install over adb
```

The APK is a debug build signed with a key generated on your machine.

## Use

1. Start a book in your player, open Audiobook Companion and tap **Start**. Allow recording and sound capture.
2. Tap a word, or hold it and slide to select a phrase. Tap meanings to choose what goes on the card, then **To Anki** or **Continue**.
3. For a book in another language, choose it under the gear before **Start**.

Cards go to the deck `English::Audiobooks`. To choose another one (the app asks to confirm):

```bash
adb shell am start -n com.bvs.audiobookcompanion/.MainActivity --es deck "My::Deck"
```

Every run writes a log with the recognized text to `Android/data/com.bvs.audiobookcompanion/files/` on the phone. The app has
no `INTERNET` permission.

## License

The code is under the [MIT license](LICENSE).

The dictionary is not in this repository. The build downloads it from [WikDict](https://www.wikdict.com/): data from Wiktionary
via DBnary, under [CC BY-SA 4.0](https://creativecommons.org/licenses/by-sa/4.0/). An APK you build contains that data, converted to
a text file, and the notice about it ([NOTICE.txt](app/notices/NOTICE.txt)). Keep the notice when you share the APK. [How the dictionary is built and used](docs/dictionary.md).

Speech recognition code started in [Local Dictation](https://github.com/bsamsonov/mobile-local-dictation), my offline voice keyboard.
