package com.bvs.audiobookcompanion;

final class Whitespace {
    private Whitespace() {}

    static boolean isBlank(String value) {
        return firstNonWhitespace(value) == value.length();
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
