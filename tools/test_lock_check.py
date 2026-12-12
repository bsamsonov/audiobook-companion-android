import unittest

from lock_check import judge


def run(*tail, seconds=90, words=3, step=1):
    """One locked period from 10 s on; the events of the tail are ``step`` ms of sound apart."""
    events = [{"t": 10_000, "e": "screen", "state": "SCREEN_OFF", "locked": True}]
    for s in range(11, 11 + seconds):
        events.append({"t": s * 1000, "e": "level", "rms": 900, "locked": True})
        events.append({"t": s * 1000, "e": "phrase", "text": "word " * words})
    return events + [dict(e, t=(10 + seconds) * 1000 + 340 + i * step) for i, e in enumerate(tail)]


class LockCheckTests(unittest.TestCase):
    def verdict(self, *args, **kw):
        return judge(run(*args, **kw))[1]

    def test_confirmed(self):
        self.assertEqual(0, self.verdict({"e": "stop", "reason": "stop button"}))

    def test_stopped_by_the_system_after_the_last_level(self):
        for reason in "projection stopped by the system", "service destroyed", "read error -6":
            with self.subTest(reason=reason):
                self.assertEqual(1, self.verdict({"e": "stop", "reason": reason}))

    def test_unlocked_before_the_stop(self):
        unlock = {"e": "screen", "state": "USER_PRESENT", "locked": False}
        stop = {"e": "stop", "reason": "projection stopped by the system"}
        self.assertEqual(0, self.verdict(unlock, {"e": "level", "rms": 900, "locked": False}, {"e": "outputs"}, stop))
        self.assertEqual(0, self.verdict(unlock, stop, step=0))
        self.assertEqual(1, self.verdict(stop, unlock, step=0))

    def test_sound_without_text(self):
        self.assertEqual(1, self.verdict({"e": "stop", "reason": "stop button"}, words=0))

    def test_first_unlocked_level_does_not_count(self):
        self.assertEqual(2, self.verdict({"e": "level", "rms": 900, "locked": False},
                                         {"e": "stop", "reason": "stop button"}, seconds=59))

    def test_killed(self):
        self.assertEqual(2, self.verdict())

    def test_too_short(self):
        self.assertEqual(2, self.verdict({"e": "stop", "reason": "stop button"}, seconds=20))


if __name__ == "__main__":
    unittest.main()
