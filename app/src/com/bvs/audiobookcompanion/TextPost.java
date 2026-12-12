package com.bvs.audiobookcompanion;

import java.util.Locale;

/** Comparisons of recognized texts by letters and digits, for {@link PhraseTracker}. Pure Java. */
final class TextPost {
    private TextPost() {}

    /**
     * True if {@code next} (a partial result) starts a new phrase instead of revising {@code prev}.
     * The engine sometimes closes a phrase internally and starts the next one without sending a
     * final result; a revision keeps the beginning of the phrase, a new phrase does not. Compares
     * letters and digits only (case, spaces and punctuation ignored): a new phrase shares less
     * than half of the shorter text as a common prefix.
     */
    static boolean isNewPhrase(String prev, String next) {
        String a = letters(prev), b = letters(next);
        if (a.isEmpty() || b.isEmpty()) return false;
        int n = Math.min(a.length(), b.length()), common = 0;
        while (common < n && a.charAt(common) == b.charAt(common)) common++;
        return common * 2 < n;
    }

    /**
     * The text to commit for a phrase: the engine's final result, unless it is much shorter than the
     * last partial result shown for the same phrase. The engine sometimes returns a final result for
     * only a piece of what it showed (observed: 43 characters of partial text, final of 8), and
     * committing it would erase the rest. Less than 60% of the letters means a piece.
     */
    static String pickFinal(String partial, String fin) {
        String p = partial == null ? "" : partial, f = fin == null ? "" : fin;
        return letters(f).length() * 10 < letters(p).length() * 6 ? p : f;
    }

    /** True if the letters and digits of {@code text} (non-empty) occur in {@code committed}. */
    static boolean coveredBy(String committed, String text) {
        String t = letters(text);
        return !t.isEmpty() && letters(committed).contains(t);
    }

    /**
     * The part of {@code text} after its beginning {@code prefix}, compared by letters and digits
     * (case, spaces and punctuation ignored); "" if nothing follows, also if {@code text} is itself a
     * beginning of the prefix (all of it is already there). If {@code text} does not start
     * with the prefix (the engine revised those words): with {@code byWords}, the words after as many
     * words as the prefix has; otherwise null.
     */
    static String afterPrefix(String prefix, String text) { return afterPrefix(prefix, text, true); }

    static String afterPrefix(String prefix, String text, boolean byWords) {
        String p = letters(prefix), t = text == null ? "" : text;
        int i = 0, matched = 0;
        boolean mismatch = false;
        while (matched < p.length() && i < t.length()) {
            int cp = t.codePointAt(i);
            if (Character.isLetterOrDigit(cp)) {
                int lc = Character.toLowerCase(cp) == 'ё' ? 'е' : Character.toLowerCase(cp);
                if (p.codePointAt(matched) != lc) { mismatch = true; break; }
                matched += Character.charCount(lc);
            }
            i += Character.charCount(cp);
        }
        if (!mismatch && matched < p.length() && matched > 0) return "";   // text is a beginning of the prefix
        if (matched == p.length()) {
            String r = t.substring(i);
            // A sentence mark the fixed text already ends with is not typed again.
            String pt = prefix.trim();
            boolean endsWithMark = !pt.isEmpty() && ".!?…".indexOf(pt.charAt(pt.length() - 1)) >= 0;
            int j = 0;
            while (endsWithMark && j < r.length() && ".!?…".indexOf(r.charAt(j)) >= 0) j++;
            return blankText(r.substring(j)) ? "" : r.substring(j);
        }
        if (!byWords) return null;
        int n = words(prefix).length;
        String[] w = words(t);
        if (w.length <= n) return "";
        return " " + String.join(" ", java.util.Arrays.copyOfRange(w, n, w.length));
    }

    private static String[] words(String s) {
        String t = s == null ? "" : s.trim();
        return t.isEmpty() ? new String[0] : t.split("\\s+");
    }

    private static boolean blankText(String s) { return s.trim().isEmpty() && s.indexOf('\n') < 0; }

    /** Lowercase letters and digits of the text, nothing else. */
    static String letters(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        s.toLowerCase(Locale.ROOT).replace('ё', 'е').codePoints()
                .filter(Character::isLetterOrDigit).forEach(b::appendCodePoint);
        return b.toString();
    }
}
