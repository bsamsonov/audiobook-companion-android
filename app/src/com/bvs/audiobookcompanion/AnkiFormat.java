package com.bvs.audiobookcompanion;

final class AnkiFormat {
    static final String SEPARATOR = "\u001f";

    private AnkiFormat() {}

    static String fields(Card card) {
        return String.join(SEPARATOR, escape(card.word), escape(card.ipa), escape(card.translation),
                escape(card.example), escape(card.source));
    }

    static boolean sameWord(String fields, String word) {
        int end = fields.indexOf(SEPARATOR);
        String first = end < 0 ? fields : fields.substring(0, end);
        return first.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#x27;", "'").replace("&#39;", "'")
                .replace("&apos;", "'").replace("&#31;", SEPARATOR).replace("&amp;", "&")
                .equalsIgnoreCase(word);
    }

    private static String escape(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#x27;").replace(SEPARATOR, "&#31;");
    }
}
