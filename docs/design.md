# Design notes

## Where the text comes from

| | Live recognition | Transcript made in advance on a PC | Own player |
|---|---|---|---|
| Idea | capture the player's sound, recognize it on the phone | Whisper with timestamps, the phone follows the position of the player | the app plays the files and shows the text |
| YouTube | yes | no | no |
| Preparation | none | 1–3 hours of CPU time for a 10-hour book | the same |
| Familiar player | stays | stays | has to be replaced |
| Battery | recognition runs all the time | almost nothing | almost nothing |
| Main risk | recognition quality, broken sessions | the player must report its exact position | most work |

Live recognition covers both books and YouTube and needs no preparation, so it was tried first. A probe app measured the quality
before the app itself was written (the table in the [README](../README.md#recognition-quality)), and it was good enough. A transcript
made in advance remains the fallback if rare words are recognized too badly.

## Capture

- `AudioPlaybackCapture` needs a `MediaProjection`, a foreground service and the user's consent on every start.
- Recent Android versions stop a projection when the screen locks. The Android 16 source has an exception for a projection without
  a `VirtualDisplay`
  ([MediaProjectionStopController](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/services/core/java/com/android/server/media/projection/MediaProjectionStopController.java)),
  so the app creates none and captures only sound. Vendor firmware may differ. `tools/lock_check.py` reads the log of a run and tells
  whether the text went on under the lock.
- A paused player gives exact digital zeros. A narrator's pause has noise in it: zeros lasted 0.3 s at most in the recordings.
  `AudioPump` takes 1.5 s of zeros for a pause of the player.

## Recognizer

Observed with the on-device recognizer of Android System Intelligence on a Galaxy S23:

- One session lasted through 15 minutes of reading, and another through a 14-minute pause. Sessions did not end by themselves, but a
  start sometimes fails, so `Engine` starts a new one after errors that can pass.
- It works through repeated sound more than 10 times faster than it plays. After a restart the new session therefore gets the last
  seconds again, so that words are not lost at the seam. Sound older than the buffer is lost.
- A phrase is finished late: 7.6 s after the word in the median, 15.5 s at p90. Intermediate text comes at once, so the app shows
  it and lets you tap words in it.
- A finished phrase comes as a partial result with two hypotheses, without a separate event. `PhraseTracker` handles this and is
  tested on recorded event traces (`app/test/traces`, Russian test dictation from Local Dictation, where this class comes from).

## Repeated words

The player rewinds a little after a pause, and a restarted session hears the last seconds again. Both put the same words on the screen
twice. The second recognition may differ from the first, so `OverlapFilter` aligns the end of the known text with the beginning of the
new one instead of comparing them. It works only after a pause or a restart: a repeat without one belongs to the narrator and stays.
If a phrase is too short to judge, it is held until the next one. Some repeats still get through, mostly after restarts.

## Dictionary

WikDict English–Russian is converted to a sorted TSV (`tools/build_dict.py`). `Lemmatizer` finds the dictionary form by rules
and a table of irregular forms. On a 15-minute excerpt of a novel, 98.5 % of 860 words were found.

## Measuring a run

A run started with `--ez wav true` also saves the sound. The app can recognize a file instead of capturing a player (16 kHz mono 16-bit WAV with a plain
44-byte header in the files directory of the app):

```bash
adb shell am start -n com.bvs.audiobookcompanion/.MainActivity --es file clip.wav --ez wav true
```

Copy the run directory from the phone and compare it with Whisper (needs `faster-whisper` and its `large-v3-turbo` model already
downloaded):

```bash
python3 tools/compare.py runs/RUN       # writes report.md: WER, gaps, repeats, delays
python3 tools/lock_check.py runs/RUN/events.jsonl
```
