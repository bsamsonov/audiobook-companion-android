package com.bvs.audiobookcompanion;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** One line for the card from what a player tells about the file being played. */
final class BookTitle {
    static final int MAX = 120;
    private static final String IN_WORD = "[\\p{L}\\p{M}\\p{N}'\u2019]";

    private BookTitle() {}

    /**
     * Title, album and artist without repeats: players fill them differently, a file name with the name of its folder in
     * both other fields is as usual as a chapter, a book and its author. Any of them may be null.
     */
    static String of(String title, String album, String artist) {
        List<String> parts = new ArrayList<>();
        add(parts, clean(title));
        add(parts, withoutBrackets(clean(album)));   // readers, years and bitrates
        add(parts, withoutBrackets(clean(artist)));
        String all = String.join(" · ", parts);
        if (all.length() <= MAX) return all;
        int end = MAX - 1;
        if (Character.isHighSurrogate(all.charAt(end - 1))) end--;
        return all.substring(0, end).strip() + "…";
    }

    private static void add(List<String> parts, String part) {
        if (part.isEmpty() || part.equalsIgnoreCase("<unknown>")) return;
        // By whole words: the book "It" is neither in "With a little help" nor in "It's a wonderful life".
        Pattern same = Pattern.compile("(?<!" + IN_WORD + ")" + Pattern.quote(part) + "(?!" + IN_WORD + ")",
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        for (String p : parts) if (same.matcher(p).find()) return;
        parts.add(part);
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("\\s+", " ").strip();
    }

    private static String withoutBrackets(String s) {
        String rest = clean(s.replaceAll("\\([^()]*\\)|\\[[^\\[\\]]*\\]", " "));
        return rest.isEmpty() ? s : rest;
    }
}
