package com.bvs.audiobookcompanion;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

final class WordDictTest {
    private static int failures;

    public static void main(String[] args) throws IOException {
        Path dir = Files.createTempDirectory("word-dict-test");
        Path tsv = dir.resolve("dict.tsv");
        try {
            String longGloss = "x".repeat(4000);
            Files.writeString(tsv, "a\ta\tarticle\t" + longGloss + "\tодин\n" + """
                    café	café	noun	coffeehouse	кафе
                    disturb	disturb	verb		беспокоить
                    disturbed	disturbed	adjective		встревоженный
                    dog	dog	noun		собака
                    find	find	verb		находить
                    fly	fly	noun	insect	муха
                    fly	fly	verb	travel through air	летать, лететь
                    fly	fly	noun	zipper	ширинка
                    foot	foot	noun	part of a leg	ступня
                    foot	foot	verb		оплачивать
                    found	found	verb		основывать
                    give up	give up	verb	abandon	бросить
                    happy	happy	adjective		счастливый
                    hop	hop	verb		прыгать
                    hope	hope	verb		надеяться
                    mean	mean	adjective		подлый
                    mean	mean	verb		означать
                    rock'n'roll	rock’n’roll	noun		рок-н-ролл
                    saw	saw	noun	tool	пила
                    scowl	scowl	noun		нахмуренность
                    scowl	scowl	verb		хмуриться
                    see	see	verb	perceive	видеть
                    turkey	Turkey	proper_noun	country	Турция
                    turkey	turkey	noun	bird	индейка
                    turkey	Turkey	proper_noun	state	государство
                    turkey	turkey	noun	meat	индюшатина
                    unhappy	unhappy	adjective		несчастный
                    ｚ	ｚ			зет
                    𐐨	𐐨			буква
                    """);
            {
                WordDict dict = new WordDict(tsv.toFile());
                expect(dict, "a", "a");
                check("first row gloss", dict.lookup("a").get(0).senses.get(0).gloss, longGloss);
                expect(dict, "(GIVE UP!)", "give up");
                expect(dict, "𐐀", "𐐨");
                expect(dict, "ｚ", "ｚ");
                expect(dict, "«CAFÉ,»", "café");
                check("UTF-8 translation", dict.lookup("café").get(0).senses.get(0).translations, "кафе");
                expect(dict, "aardvark");
                expect(dict, "0");
                expect(dict, "𐐩");
                expect(dict, "…?!");
                expect(dict, "(Rock’n’roll.)", "rock’n’roll");
                expect(dict, "Dogs’", "dog");
                expect(dict, "FLEW!", "fly");
                expect(dict, "saw", "see", "saw");
                expect(dict, "found", "find", "found");
                expect(dict, "hoping", "hope", "hop");
                expect(dict, "hopping", "hop");
                expect(dict, "undisturbed", "undisturbed");
                check("un- keeps the negation", dict.lookup("undisturbed").get(0).senses.stream().map(s -> s.translations).toList(),
                        List.of("не: встревоженный", "не: беспокоить"));
                expect(dict, "unflown", "unflown");
                first(dict, "unflown", "не: летать, лететь");
                expect(dict, "ungive up");
                expect(dict, "unhappy", "unhappy");

                List<WordDict.Sense> fly = dict.lookup("fly").get(0).senses;
                check("fly parts of speech", fly.stream().map(s -> s.pos).toList(), List.of("noun", "verb", "noun"));
                check("fly glosses", fly.stream().map(s -> s.gloss).toList(),
                        List.of("insect", "travel through air", "zipper"));
                check("fly translations", fly.stream().map(s -> s.translations).toList(),
                        List.of("муха", "летать, лететь", "ширинка"));

                for (String form : List.of("flew", "flying", "FLOWN")) first(dict, form, "летать, лететь");
                first(dict, "flies", "муха");
                first(dict, "scowled", "хмуриться");
                first(dict, "scowl", "нахмуренность");
                first(dict, "meant", "означать");
                first(dict, "feet", "ступня");
                check("the rest keeps its order", dict.lookup("flew").get(0).senses.stream().map(s -> s.gloss).toList(),
                        List.of("travel through air", "insect", "zipper"));

                expect(dict, "TURKEY", "Turkey", "turkey");
                List<WordDict.Entry> turkey = dict.lookup("turkey");
                check("Turkey senses", turkey.get(0).senses.stream().map(s -> s.gloss).toList(),
                        List.of("country", "state"));
                check("turkey senses", turkey.get(1).senses.stream().map(s -> s.gloss).toList(),
                        List.of("bird", "meat"));
            }
            Files.writeString(tsv, "one\tone\t\t\tодин");
            {
                WordDict dict = new WordDict(tsv.toFile());
                expect(dict, "one", "one");
                expect(dict, "two");
            }
            Files.writeString(tsv, "");
            {
                WordDict dict = new WordDict(tsv.toFile());
                expect(dict, "one");
            }
        } finally {
            Files.deleteIfExists(tsv);
            Files.delete(dir);
        }
        if (failures == 0) System.out.println("WordDictTest: OK");
        else System.exit(1);
    }

    private static void expect(WordDict dict, String word, String... headwords) throws IOException {
        check(word, dict.lookup(word).stream().map(entry -> entry.headword).toList(), List.of(headwords));
    }

    private static void first(WordDict dict, String word, String translations) throws IOException {
        check(word + " first sense", dict.lookup(word).get(0).senses.get(0).translations, translations);
    }

    private static void check(String label, Object actual, Object expected) {
        if (Objects.equals(actual, expected)) return;
        failures++;
        System.out.println("FAIL " + label + " -> " + actual + ", expected " + expected);
    }
}
