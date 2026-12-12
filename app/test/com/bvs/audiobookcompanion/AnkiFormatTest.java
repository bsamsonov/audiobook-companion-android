package com.bvs.audiobookcompanion;

final class AnkiFormatTest {
    public static void main(String[] args) {
        String sep = "\u001f";
        String word = "O'clock \"*_:\\ <&>";
        String fields = AnkiFormat.fields(new Card(word, "", "перевод & смысл", "one" + sep + "two", ""));
        check(fields.equals(String.join(sep, "O&#x27;clock &quot;*_:\\ &lt;&amp;&gt;", "",
                "перевод &amp; смысл", "one&#31;two", "")), "field order, escaping and empty fields");
        check(AnkiFormat.sameWord(fields, "o'CLOCK \"*_:\\ <&>"), "case-insensitive literal match");
        check(!AnkiFormat.sameWord(fields, "o'CLOCK \"ABC:\\ <&>"), "literal wildcard characters");
        check(!AnkiFormat.sameWord(fields, "перевод & смысл"), "only Word participates");
        check(AnkiFormat.sameWord("O&#39;clock" + sep, "o'clock"), "alternate apostrophe encoding");
        check(AnkiFormat.sameWord("O'clock" + sep, "o'clock"), "raw apostrophe");
        check(AnkiFormat.sameWord("&amp;lt;" + sep, "&LT;"), "entities are decoded once");
        check(!AnkiFormat.sameWord("&amp;lt;" + sep, "<"), "escaped entity text stays literal");
        check(AnkiFormat.sameWord("one&#31;two" + sep, "ONE" + sep + "TWO"), "embedded separator");
        System.out.println("AnkiFormatTest: OK");
    }

    private static void check(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
