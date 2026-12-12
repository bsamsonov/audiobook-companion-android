package com.bvs.audiobookcompanion;

import java.util.List;

public final class WordsTest {
    private static int failures;

    public static void main(String[] args) {
        String s = "He gave up. “Mr. Harlow didn’t look well-fed,” she said - again.  ";
        check("He", word(s, 0));
        check("He", word(s, 2));                         // right after the word
        check("gave", word(s, 3));
        check("up", word(s, s.indexOf("up") + 2));
        check("didn’t", word(s, s.indexOf("didn") + 4));
        check("well-fed", word(s, s.indexOf("fed")));
        check("null", word(s, s.indexOf(" - ") + 2));    // a dash is not a word
        check("null", word(s, s.length()));
        check("null", word("", 0));

        check("He gave up.", sentence(s, 3));
        check("“Mr. Harlow didn’t look well-fed,” she said - again.", sentence(s, s.indexOf("look")));
        check("no marks at all", sentence("no marks at all", 4));
        check("One two", sentence(" One two", 1));

        List<String> e = Words.at(s, 3).expressions();
        check("true", String.valueOf(e.contains("give up") && e.contains("gave up") && e.contains("he gave up")));
        check("false", String.valueOf(e.toString().contains("mr")));
        check("false", String.valueOf(Words.at("It was unheard of.", 8).expressions().contains("hear of")));
        check("[]", Words.at("Yes, sir, no", 5).expressions().toString());
        List<String> middle = Words.at("a b cat d e", 4).expressions();
        check("a b cat", middle.get(0));
        check("true", String.valueOf(middle.contains("b cat d") && middle.contains("cat d e") && middle.contains("b cat")
                && middle.contains("cat d") && !middle.contains("a b") && !middle.contains("d e")));

        Words the = Words.at("so the cat saw the dog", 15);
        check("19", String.valueOf(the.in("So, the cat saw... the dog.").start));
        check("0", String.valueOf(the.in("The dog").start));
        check("null", String.valueOf(the.in("then other words")));
        check("null", String.valueOf(the.in("")));

        check("dog", Words.next("so - the dog", 8).word());
        check("well-fed", Words.next("a well-fed cat", 7).word());
        check("null", String.valueOf(Words.next("a - ", 1)));

        if (failures > 0) { System.out.println("WordsTest: " + failures + " FAILED"); System.exit(1); }
        System.out.println("WordsTest: OK");
    }

    private static String word(String s, int at) {
        Words w = Words.at(s, at);
        return w == null ? "null" : w.word();
    }

    private static String sentence(String s, int at) {
        int[] r = Words.at(s, at).sentence();
        return s.substring(r[0], r[1]);
    }

    private static void check(String expected, String actual) {
        if (expected.equals(actual)) return;
        failures++;
        System.out.println("expected: " + expected + "\n  actual: " + actual);
    }
}
