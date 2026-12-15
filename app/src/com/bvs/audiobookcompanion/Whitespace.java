package com.bvs.audiobookcompanion;

final class Whitespace {
    private Whitespace() {}

    static boolean isBlank(String value) {
        return firstNonWhitespace(value) == value.length();
    }

    static String strip(String value) {
        int start = firstNonWhitespace(value);
        int end = value.length();
        while (end > start) {
            int cp = value.codePointBefore(end);
            if (!Character.isWhitespace(cp)) break;
            end -= Character.charCount(cp);
        }
        return value.substring(start, end);
    }

    private static int firstNonWhitespace(String value) {
        int start = 0;
        while (start < value.length()) {
            int cp = value.codePointAt(start);
            if (!Character.isWhitespace(cp)) break;
            start += Character.charCount(cp);
        }
        return start;
    }
}
