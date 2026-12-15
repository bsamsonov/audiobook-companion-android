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
            checkInflections(tsv);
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

    private static void checkInflections(Path tsv) throws IOException {
        Files.writeString(tsv, """
                accountable	accountable	adjective		ответственный
                aft	aft	adverb		на корме
                after	after	preposition		после
                afterwards	afterwards	adverb		потом
                animal	animal	noun		животное
                animal	Animal	proper_noun		Энимал
                animal	animal	adjective		животный
                appetizing	appetizing	adjective		аппетитный
                awe	awe	verb		восхищать
                bet	bet	verb		держать пари
                better	better	adjective		лучше
                box	box	verb		боксировать
                boxer	boxer	noun		боксёр
                civilization	civilization	noun		цивилизация
                clove	clove	noun		гвоздика
                clover	clover	noun		клевер
                daisy	daisy	noun		маргаритка
                daisy	Daisy	proper_noun		Дейзи
                demeanor	demeanor	noun		манеры
                devour	devour	verb		пожирать
                dye	dye	verb		красить
                elizabeth	Elizabeth	proper_noun		Елизавета
                eve	Eve	proper_noun		Ева
                eve	eve	noun		канун
                even	even	verb		выравнивать
                evening	evening	noun		вечер
                ever	ever	adverb		когда-либо
                eye	eye	verb		разглядывать
                fast	fast	adverb		быстро
                fast	fast	verb		поститься
                fin	fin	noun		плавник
                final	final	adjective		конечный
                finally	finally	adverb		наконец
                fisherman	fisherman	verb		ловить рыбу
                forward	forward	adjective		передний
                forward	forward	adverb		вперёд
                forward	forward	noun		нападающий
                forward	forward	verb		пересылать
                four	four	numeral		четыре
                gentleman	gentleman	noun		джентльмен
                go	go	verb		идти
                going	going	noun		уход
                good	good	adjective		хороший
                honor	honor	noun		честь
                honor	honor	verb		чтить
                inquiry	inquiry	noun		запрос
                lat	lat	noun		лат
                late	late	adjective		поздний
                later	later	adverb		позже
                lead	lead	noun	chemical element	свинец
                lead	lead	noun	to cover, fill, or affect with lead	свинцевать
                lead	lead	noun		вести, водить
                miserable	miserable	adjective		жалкий
                morn	morn			утро
                morning	morning	noun		утро
                oman	Oman	proper_noun		Оман
                omen	omen	noun		знамение
                on	on	adjective		включённый
                only	only	adverb		только
                organise	organise	verb		устраивать
                organize	organize	verb		организовывать
                organize	organize	noun		устройство
                outward	outward	adjective	outer	внешний
                outward	outward	adverb	toward the outside	наружу
                owe	owe	verb		быть должным
                owed	owed	adjective		причитающийся
                parlor	parlor	noun		гостиная
                parlor	parlor	adjective		салонный
                parlour	parlour	noun		гостиная
                pour	pour	verb		лить
                rise	rise	verb		подниматься
                rize	Rize	proper_noun		Ризе
                sally	Sally			Салли
                sally	sally	verb		совершать вылазку
                say	say	verb		сказать
                seat	seat	noun		сиденье
                sensible	sensible	adjective		разумный
                slope	slope	noun		склон
                slope	Slope			слур
                sum	sum	verb		складывать
                summer	summer	noun		лето
                surprising	surprising	adjective		удивительный
                tailor	tailor	verb		шить
                to	to			к
                toe	toe	noun		палец ноги
                tolerable	tolerable	adjective		сносный
                ufo	UFO			НЛО
                us	us	pronoun		нас
                us	US	proper_noun		США
                use	use	noun		польза
                use	use	verb		использовать
                used	used	adjective		использованный
                vest	vest			жилет
                well	well	adverb		хорошо
                will	Will	proper_noun		Уилл
                will	will	verb		будет
                work	work	noun	labour	работа
                work	work	noun	intransitive: to do a specific task	работать
                workman	workman	noun		рабочий
                """);
        WordDict dict = new WordDict(tsv.toFile());
        expect(dict, "after", "after");
        expect(dict, "only", "only");
        expect(dict, "ever", "ever");
        expect(dict, "summer", "summer");
        expect(dict, "used", "used", "use");
        expect(dict, "boxer", "boxer");
        expect(dict, "clover", "clover");
        expect(dict, "better", "better", "good", "well");
        expect(dict, "later", "later", "late");
        expect(dict, "finally", "finally", "final");
        expect(dict, "morning", "morning");
        expect(dict, "evening", "evening");
        expect(dict, "oman", "Oman");
        expect(dict, "omen", "omen");
        expect(dict, "rise", "rise");
        // A name is no stem of a common word in any pass, the last fallback included; the word itself stays.
        expect(dict, "rize", "Rize");
        expect(dict, "rizes");
        expect(dict, "rized");
        expect(dict, "going", "go", "going");
        expect(dict, "animals", "animal");
        partsOfSpeech(dict, "animals", "noun");
        partsOfSpeech(dict, "faster", "adverb");
        partsOfSpeech(dict, "vests", "");
        expect(dict, "said", "say");
        expect(dict, "owed", "owed", "owe");
        expect(dict, "eyed", "eye");
        expect(dict, "awed", "awe");
        expect(dict, "dyed", "dye");
        expect(dict, "toed", "toe");
        expect(dict, "gentlemen", "gentleman");
        expect(dict, "workmen's", "workman");
        // No sense of a compatible part of speech and nothing else found: the stem as before, better than no card.
        expect(dict, "fishermen", "fisherman");
        expect(dict, "tolerably", "tolerable");
        expect(dict, "miserably", "miserable");
        expect(dict, "sensibly", "sensible");
        expect(dict, "unaccountably", "unaccountably");
        first(dict, "unaccountably", "не: ответственный");
        expect(dict, "surprisingly", "surprising");
        expect(dict, "organise", "organise", "organize");
        partsOfSpeech(dict, "organise", "verb", "verb");
        expect(dict, "organised", "organise", "organize");
        expect(dict, "organising", "organise", "organize");
        expect(dict, "organises", "organise", "organize");
        expect(dict, "appetising", "appetizing");
        expect(dict, "civilisation", "civilization");
        expect(dict, "parlour", "parlour", "parlor");
        expect(dict, "demeanour", "demeanor");
        // -our is not only a noun: honour is a verb as well, honours the verb with -s.
        expect(dict, "honour", "honor");
        partsOfSpeech(dict, "honour", "noun", "verb");
        partsOfSpeech(dict, "honours", "noun", "verb");
        // The rule does not touch words that are not in the dictionary in that spelling, or are too short (pour, four).
        expect(dict, "pour", "pour");
        expect(dict, "devour", "devour");
        expect(dict, "four", "four");
        expect(dict, "tailour", "tailor");
        expect(dict, "seated", "seat");
        expect(dict, "elizabeth's", "Elizabeth");
        expect(dict, "won't", "will");          // a contraction is not a possessive: no name Will
        expect(dict, "sallied", "sally");       // an untagged capitalized Sally is a name, not the stem
        expect(dict, "sloped", "slope");         // not even in the fallback
        expect(dict, "daisy'll", "daisy", "Daisy");
        partsOfSpeech(dict, "outwards", "adverb");
        partsOfSpeech(dict, "forwards", "adverb", "noun", "verb");
        expect(dict, "ufos", "UFO");             // the last resort: an untagged capitalized stem
        first(dict, "led", "вести, водить");
        expect(dict, "afterward", "afterwards");
        expect(dict, "enquiry", "inquiry");
        expect(dict, "enquiries", "inquiry");
        partsOfSpeech(dict, "worked", "verb");
        first(dict, "worked", "работать");
    }

    private static void partsOfSpeech(WordDict dict, String word, String... expected) throws IOException {
        check(word + " parts of speech", dict.lookup(word).stream().flatMap(e -> e.senses.stream()).map(s -> s.pos).toList(),
                List.of(expected));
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
