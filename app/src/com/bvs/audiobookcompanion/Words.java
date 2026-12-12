package com.bvs.audiobookcompanion;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** What was tapped in a line of the feed: the word, its sentence, the expressions it may be a part of. */
final class Words {
    /** A dot after these does not end a sentence. */
    private static final Pattern ABBREVIATION = Pattern.compile("(?:.*\\W)?(?:Mr|Mrs|Ms|Dr|St|Jr|Sr|Prof)\\.\\s*", Pattern.DOTALL);

    final String text;
    final int start, end;

    private Words(String text, int start, int end) { this.text = text; this.start = start; this.end = end; }

    /** The word at {@code offset} or right before it (a tap on the last half of a letter); null if none. */
    static Words at(String text, int offset) {
        if (!inWord(text, offset)) offset--;
        if (!inWord(text, offset)) return null;
        int a = offset, b = offset;
        while (inWord(text, a - 1)) a--;
        while (inWord(text, b)) b++;
        return new Words(text, a, b);
    }

    /** The first word that ends after {@code from}: a word broken by the line may begin before it. */
    static Words next(String text, int from) {
        for (int i = from; i < text.length(); i++) if (inWord(text, i)) return at(text, i);
        return null;
    }

    /** The same word in a newer version of the text, the nearest to the old place; null if it is gone. */
    Words in(String newer) {
        Words best = null;
        for (Words w = next(newer, 0); w != null; w = next(newer, w.end)) {
            if (w.word().equalsIgnoreCase(word())
                    && (best == null || Math.abs(w.start - start) < Math.abs(best.start - start))) best = w;
        }
        return best;
    }

    String word() { return text.substring(start, end); }

    /** Start and end of the sentence, without spaces around. */
    int[] sentence() {
        BreakIterator it = BreakIterator.getSentenceInstance(Locale.US);
        it.setText(text);
        int a = 0;
        int b = text.length();
        for (int i = it.next(); i != BreakIterator.DONE; i = it.next()) {
            if (i < text.length() && ABBREVIATION.matcher(text.substring(a, i)).matches()) continue;
            if (i > start) { b = i; break; }
            a = i;
        }
        while (a < start && Character.isWhitespace(text.charAt(a))) a++;
        while (b > end && Character.isWhitespace(text.charAt(b - 1))) b--;
        return new int[]{a, b};
    }

    /**
     * Two and three words in a row with the tapped one among them, the longer first; the first word also in its
     * base forms: "gave up" gives "give up". Words with a punctuation mark between them don't make an expression.
     */
    List<String> expressions() {
        List<String> line = new ArrayList<>();
        int tapped = 0;
        for (int i = start; ; tapped++) {                // up to two words before
            int b = i - 1;
            while (b >= 0 && text.charAt(b) == ' ') b--;
            if (tapped == 2 || b == i - 1 || !inWord(text, b)) break;
            int a = b;
            while (inWord(text, a - 1)) a--;
            line.add(0, text.substring(a, b + 1));
            i = a;
        }
        line.add(word());
        for (int i = end, n = 0; n < 2; n++) {           // up to two words after
            int a = i;
            while (a < text.length() && text.charAt(a) == ' ') a++;
            if (a == i || !inWord(text, a)) break;
            int b = a;
            while (inWord(text, b)) b++;
            line.add(text.substring(a, b));
            i = b;
        }
        List<String> out = new ArrayList<>();
        for (int size = 3; size >= 2; size--) {
            for (int from = Math.max(0, tapped - size + 1); from <= tapped && from + size <= line.size(); from++) {
                String rest = " " + String.join(" ", line.subList(from + 1, from + size)).toLowerCase(Locale.ROOT);
                for (String first : Lemmatizer.candidates(line.get(from))) {
                    if (!out.contains(first + rest)) out.add(first + rest);
                }
            }
        }
        return out;
    }

    /** Letters and digits; an apostrophe or a hyphen only between them. */
    private static boolean inWord(String s, int i) {
        if (i < 0 || i >= s.length()) return false;
        char c = s.charAt(i);
        if (Character.isLetterOrDigit(c)) return true;
        return (c == '\'' || c == '’' || c == '-') && i > 0 && i + 1 < s.length()
                && Character.isLetterOrDigit(s.charAt(i - 1)) && Character.isLetterOrDigit(s.charAt(i + 1));
    }
}
