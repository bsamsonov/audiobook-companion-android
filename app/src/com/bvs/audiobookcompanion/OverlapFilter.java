package com.bvs.audiobookcompanion;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Removes words that are heard a second time: the player rewinds a little after a pause, and a new
 * recognition session gets the last seconds of sound again. Works only after {@link #arm}; a repeat
 * without a pause is the narrator's own and stays. The two recognitions of the same words may differ,
 * so the end of the known text and the beginning of the new one are aligned, not compared.
 */
final class OverlapFilter {
    /** How far back a repeat may start, words (about 40 s of reading). */
    private static final int REGION = 100;
    /** Finished phrases are dropped as heard before only if at least this many words match. */
    private static final int MIN_INSIDE = 4;

    /** The end of the known text, normalized words. */
    private final List<String> known = new ArrayList<>();
    private boolean armed;
    /** Where in {@link #known} the repeated part may start. */
    private int from;
    /** Words of the phrase in progress that were said before the pause. */
    private int pivot;
    /** Finished phrases too short to tell a repeat from new text: judged together with the next one. */
    private String held = "";
    /** Words removed so far (for the log). */
    int removed;

    /**
     * The sound resumed after a pause or is replayed; {@code pending} is the phrase in progress at that moment.
     * Returns the held words, "" if there are none: from here the sound may go on after them, from inside them or
     * from before them. They do not become known text: if they were a repeat, they are not the end of it, and new
     * words could be taken for them. At worst a few words are repeated, none is lost.
     */
    String arm(String pending) {
        // Paused again while the phrase in progress is itself a repeat: still the same task.
        Match m = armed && !words(pending).isEmpty() ? match(join(held, pending), !held.isEmpty()) : null;
        // Without the held words it would be matched anew, so what is shown of it already must not be touched.
        boolean repeating = m != null && (held.isEmpty() || m.inside);
        String out = held;
        if (!held.isEmpty()) {
            remember(words(held).subList(0, pivot), 0);   // said before the last pause: new for sure
            held = "";
            pivot = 0;
        }
        armed = true;
        if (!repeating) {   // otherwise the phrase goes on being matched as before, and what is shown of it stays
            from = Math.max(0, known.size() - REGION);
            pivot = words(pending).size();
        }
        return out;
    }

    boolean isArmed() { return armed; }

    /** The phrase in progress without the repeated words ("" while it still may be all a repeat). */
    String progress(String text) {
        if (!armed) return text;
        boolean strict = !held.isEmpty() && !words(text).isEmpty();
        text = join(held, text);
        Match m = match(text, strict);
        return m == null ? text : m.inside ? cut(text, pivot, words(text).size()) : cut(text, pivot, m.end);
    }

    /** No more phrases will come: the words still held, "" if there are none. */
    String flush() {
        String out = held;
        held = "";
        pivot = 0;
        remember(words(out), 0);
        return out;
    }

    /**
     * A finished phrase without the repeated words; from now on it is known text. A short phrase that looks like
     * a repeat gives "" and comes back at the head of the next one if that one shows it was new.
     */
    String finished(String text) {
        if (words(text).isEmpty()) return text;
        boolean strict = !held.isEmpty();
        text = join(held, text);
        held = "";
        List<Word> w = words(text);
        if (!armed) {
            remember(w, 0);
            return text;
        }
        if (w.size() <= pivot) {          // all of it was said before the pause
            remember(w, 0);
            pivot = 0;
            return text;
        }
        Match m = match(text, strict);
        if (m != null && m.inside) {
            if (m.score >= MIN_INSIDE) {  // the repeat is longer than this phrase: go on from here
                String out = cut(text, pivot, w.size());
                removed += w.size() - pivot;
                from = m.end;   // before remember(), which shifts it when the oldest words go
                remember(w.subList(0, pivot), 0);
                pivot = 0;
                return out;
            }
            held = text;
            return "";
        }
        String out = text;
        if (m != null) {
            out = cut(text, pivot, m.end);
            removed += m.end - pivot;
            remember(w.subList(0, pivot), 0);
            remember(w, m.end);
        } else {
            remember(w, 0);
        }
        armed = false;
        pivot = 0;
        return out;
    }

    private void remember(List<Word> w, int start) {
        for (int i = start; i < w.size(); i++) known.add(w.get(i).norm);
        int extra = known.size() - 4 * REGION;
        if (extra > 0) {
            known.subList(0, extra).clear();
            from = Math.max(0, from - extra);
        }
    }

    private static final class Match {
        /** The whole new text lies inside the known text; otherwise it goes on after the end of it. */
        final boolean inside;
        /** inside: where in the known text it ends; otherwise: the number of words of the text to cut up to. */
        final int end;
        final int score;
        Match(boolean inside, int end, int score) { this.inside = inside; this.end = end; this.score = score; }
    }

    /**
     * Alignment with a free start in the known text: +1 for an equal word, -1 for a replaced, missing
     * or extra one. {@code strict}: fewer differences are allowed.
     */
    private Match match(String text, boolean strict) {
        List<Word> all = words(text);
        if (all.size() <= pivot) return null;
        List<String> a = new ArrayList<>(known.subList(Math.min(from, known.size()), known.size()));
        for (int i = 0; i < pivot; i++) a.add(all.get(i).norm);
        List<Word> b = all.subList(pivot, all.size());
        int n = a.size(), m = Math.min(b.size(), n + 5);
        int[] prev = new int[m + 1], cur = new int[m + 1];
        for (int j = 1; j <= m; j++) prev[j] = -j;
        int inside = -1, insideEnd = 0;
        for (int i = 1; i <= n; i++) {
            cur[0] = 0;
            for (int j = 1; j <= m; j++) {
                int same = a.get(i - 1).equals(b.get(j - 1).norm) ? 1 : -1;
                cur[j] = Math.max(prev[j - 1] + same, Math.max(prev[j], cur[j - 1]) - 1);
            }
            // The latest of equally good places: a repeat is short rather than long.
            if (m == b.size() && i < n && cur[m] >= inside) {
                inside = cur[m];
                insideEnd = i;
            }
            int[] x = prev; prev = cur; cur = x;
        }
        if (n == 0) return null;
        int tail = 0, best = 0;
        for (int j = 1; j <= m; j++) if (prev[j] > best) { best = prev[j]; tail = j; }
        // The last known word may have been cut short ("he us" - "he uses"): then keep the whole one.
        for (int j = 1; j < m; j++) {
            if (cur[j] > best && b.get(j).norm.startsWith(a.get(n - 1))) { best = cur[j]; tail = j; }
        }
        // One equal word proves nothing: a rewind repeats several, and a lost word is worse than a repeated one.
        boolean continues = best >= 2;
        // Most words of the cut part must match, otherwise "he ... he" far apart would do.
        boolean close = strict ? best * 5 >= tail * 4 : best * 2 >= tail;
        if (continues && close && best >= inside) return new Match(false, pivot + tail, best);
        if (inside * 5 >= b.size() * (strict ? 4 : 3)) {
            return new Match(true, Math.min(known.size(), from + insideEnd), inside);
        }
        return continues && close ? new Match(false, pivot + tail, best) : null;
    }

    private static String join(String a, String b) {
        return a.isEmpty() ? b : b.isEmpty() ? a : a + " " + b.trim();
    }

    /** The text without its words {@code start..end-1}. */
    private static String cut(String text, int start, int end) {
        List<Word> w = words(text);
        String head = start == 0 ? "" : text.substring(0, w.get(start - 1).end);
        String rest = end >= w.size() ? "" : text.substring(w.get(end).start);
        return head.isEmpty() ? rest : rest.isEmpty() ? head : head + " " + rest;
    }

    private static final class Word {
        final String norm;
        final int start, end;
        Word(String norm, int start, int end) { this.norm = norm; this.start = start; this.end = end; }
    }

    /** Words between spaces, lowercase letters and digits only; punctuation alone is not a word. */
    private static List<Word> words(String text) {
        List<Word> out = new ArrayList<>();
        int i = 0;
        while (i < text.length()) {
            while (i < text.length() && Character.isWhitespace(text.charAt(i))) i++;
            int start = i;
            StringBuilder s = new StringBuilder();
            for (; i < text.length() && !Character.isWhitespace(text.charAt(i)); i++) {
                if (Character.isLetterOrDigit(text.charAt(i))) s.append(text.charAt(i));
            }
            if (s.length() > 0) out.add(new Word(s.toString().toLowerCase(Locale.ROOT), start, i));
        }
        return out;
    }
}
