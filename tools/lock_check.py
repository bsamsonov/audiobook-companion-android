#!/usr/bin/env python3
"""Did the capture survive the locked screen? Usage: tools/lock_check.py runs/<run>/events.jsonl

For every period with the screen locked: how long the sound went on and how many words were recognized.
Exit code 0: confirmed (at least 60 s of sound with text in one locked period), 1: broken, 2: nothing to judge by.
"""
import json
import sys


def periods(events):
    """Events of every locked period, by the "locked" flag of level and screen events.

    By the order in the log: audio time stands still when the sound is gone, so several events may share it.
    """
    out, start = [], None
    for i, e in enumerate(events):
        if "locked" not in e:
            continue
        if e["locked"] and start is None:
            start = i
        elif not e["locked"] and start is not None:
            out.append(events[start:i])   # the first unlocked event may be a level: not a second under the lock
            start = None
    if start is not None:
        out.append(events[start:])   # to the very end: the "stop" of a killed capture comes after the last level
    return out


def judge(events):
    lines, verdict = [], 2
    for inside in periods(events):
        a, b = inside[0]["t"], inside[-1]["t"]
        levels = [e["rms"] for e in inside if e["e"] == "level"]
        loud = sum(r > 100 for r in levels)
        words = sum(len(e["text"].split()) for e in inside if e["e"] == "phrase")
        stops = [e["reason"] for e in inside if e["e"] == "stop"]
        lines.append(f"{a / 1000:.0f}-{b / 1000:.0f} s: {loud} s of sound out of {len(levels)}, {words} words"
                     + (f", stopped: {stops[0]}" if stops else ""))
        if any("system" in s or "read error" in s or "destroyed" in s for s in stops) or (loud >= 60 and words < loud):
            return lines, 1
        if loud >= 60:
            verdict = 0
    if not any(e["e"] == "stop" for e in events):
        # A killed process writes nothing more, so this must not pass for a confirmation.
        return lines + ["the log ends without a stop: killed or still running"], 2
    return lines, verdict


if __name__ == "__main__":
    with open(sys.argv[1], encoding="utf-8") as f:
        result, code = judge([json.loads(line) for line in f if line.strip()])
    print("\n".join(result) or "the screen was never locked")
    print({0: "CONFIRMED", 1: "BROKEN", 2: "NOT ENOUGH DATA"}[code])
    sys.exit(code)
