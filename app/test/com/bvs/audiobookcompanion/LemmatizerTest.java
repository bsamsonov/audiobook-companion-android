package com.bvs.audiobookcompanion;

import java.util.HashSet;
import java.util.List;

final class LemmatizerTest {
    private static int failures;

    private static void check(boolean ok, String word, List<String> forms, String expected) {
        if (ok) return;
        failures++;
        System.out.println("FAIL " + word + " -> " + forms + ", expected " + expected);
    }

    public static void main(String[] args) {
        String[][] cases = {
                {"flew", "fly"}, {"flown", "fly"}, {"knew", "know"}, {"known", "know"},
                {"was", "be"}, {"were", "be"}, {"been", "be"}, {"became", "become"},
                {"begun", "begin"}, {"bent", "bend"}, {"bought", "buy"}, {"brought", "bring"},
                {"broken", "break"}, {"caught", "catch"}, {"chosen", "choose"}, {"driven", "drive"},
                {"drew", "draw"}, {"dug", "dig"}, {"eaten", "eat"}, {"fallen", "fall"},
                {"fought", "fight"}, {"forbidden", "forbid"}, {"foreseen", "foresee"},
                {"forgave", "forgive"}, {"forsaken", "forsake"}, {"frozen", "freeze"},
                {"gotten", "get"}, {"given", "give"}, {"grew", "grow"}, {"heard", "hear"},
                {"held", "hold"}, {"kept", "keep"}, {"lent", "lend"}, {"lost", "lose"},
                {"made", "make"}, {"met", "meet"}, {"mown", "mow"}, {"ran", "run"},
                {"ridden", "ride"}, {"risen", "rise"}, {"said", "say"}, {"seen", "see"},
                {"sent", "send"}, {"shaken", "shake"}, {"shone", "shine"}, {"shown", "show"},
                {"slept", "sleep"}, {"slid", "slide"}, {"spoken", "speak"}, {"stolen", "steal"},
                {"stood", "stand"}, {"swum", "swim"}, {"taught", "teach"}, {"torn", "tear"},
                {"thrown", "throw"}, {"thought", "think"}, {"woke", "wake"}, {"worn", "wear"},
                {"woven", "weave"}, {"wrote", "write"}, {"undid", "undo"}, {"undertook", "undertake"},
                {"withdrawn", "withdraw"}, {"withdrew", "withdraw"}, {"overheard", "overhear"},
                {"outran", "outrun"}, {"rewritten", "rewrite"}, {"misled", "mislead"},
                {"feet", "foot"}, {"mice", "mouse"}, {"geese", "goose"}, {"teeth", "tooth"},
                {"women", "woman"}, {"children", "child"}, {"people", "person"}, {"oxen", "ox"},
                {"wolves", "wolf"}, {"knives", "knife"}, {"thieves", "thief", "thieve"},
                {"lives", "life", "live"}, {"leaves", "leaf", "leave"}, {"axes", "axis", "axe"},
                {"better", "good", "well"}, {"worse", "bad", "badly"}, {"best", "good", "well"},
                {"further", "far"}, {"furthest", "far"}, {"least", "little"},
                {"cats", "cat"}, {"classes", "class"}, {"watches", "watch"}, {"dishes", "dish"},
                {"boxes", "box"}, {"babies", "baby"}, {"ties", "tie"}, {"heroes", "hero"}, {"quizzes", "quiz"},
                {"walked", "walk"}, {"scowled", "scowl"}, {"cried", "cry"}, {"died", "die"},
                {"hoped", "hope"}, {"stopped", "stop"}, {"loved", "love"}, {"danced", "dance"},
                {"dying", "die"}, {"lying", "lie"}, {"tying", "tie"}, {"using", "use"},
                {"hoping", "hope", "hop"}, {"hopping", "hop"}, {"running", "run"}, {"singeing", "singe"},
                {"happier", "happy"}, {"happiest", "happy"}, {"bigger", "big"}, {"biggest", "big"},
                {"nicest", "nice"}, {"faster", "fast"}, {"fastest", "fast"}, {"quickly", "quick"},
                {"happily", "happy"}, {"basically", "basic"}, {"naturally", "natural"},
                {"owed", "owe"}, {"eyed", "eye"}, {"awed", "awe"}, {"dyed", "dye"}, {"toed", "toe"},
                {"gentlemen", "gentleman"}, {"workmen", "workman"}, {"workmen's", "workmen", "workman"},
                {"tolerably", "tolerable"}, {"miserably", "miserable"}, {"sensibly", "sensible"},
                {"unaccountably", "unaccountable"}, {"surprisingly", "surprising"},
                {"organise", "organize"}, {"organises", "organise", "organize"},
                {"organised", "organise", "organize", "organized"}, {"organising", "organise", "organize", "organizing"},
                {"civilisation", "civilization"}, {"parlour", "parlor"}, {"demeanour", "demeanor"},
                {"afterward", "afterwards"}, {"enquiry", "inquiry"}, {"enquiries", "enquiry", "inquiry"},
                {"didn't", "did", "do"}, {"can't", "can"}, {"won't", "will"}, {"shan't", "shall"},
                {"he'd", "he"}, {"they're", "they"}, {"i've", "i"}, {"i'll", "i"},
                {"dog's", "dog"}, {"dogs'", "dogs", "dog"}, {"children's", "children", "child"},
                {"saw", "see"}, {"found", "find"}, {"lay", "lie"}, {"left", "leave"},
                {"king"}, {"thing"}, {"red"}, {"bus"}
        };
        for (String[] test : cases) {
            String word = test[0];
            List<String> forms = Lemmatizer.candidates(word);
            check(!forms.isEmpty() && forms.get(0).equals(word), word, forms, word + " first");
            check(forms.size() == new HashSet<>(forms).size(), word, forms, "unique candidates");
            int previous = 0;
            for (int i = 1; i < test.length; i++) {
                int position = forms.indexOf(test[i]);
                check(position > previous, word, forms, test[i] + " after " + test[i - 1]);
                previous = Math.max(previous, position);
            }
        }
        exact("  «GIVE UP?!» ", "give up");
        exact("(DIDN’T!)", "didn't", "did", "do");
        exact("‘BUS’", "bus");
        exact("[DOGS’!]", "dogs'", "dogs", "dog");
        exact("…?!");
        exact("unheard", "unheard");   // not "heard": the negation would be lost
        exact("after", "after", "afte");
        // -our needs more than four letters: pour and four are not por and for.
        exact("pour", "pour");
        exact("four", "four");
        exact("only", "only");
        exact("omen", "omen");
        exact("rise", "rise");
        exact("toed", "toed", "toe");
        kind("dog's", "dog", Lemmatizer.Kind.APOSTROPHE);
        kind("children's", "child", Lemmatizer.Kind.IRREGULAR);
        kind("hopping", "hop", Lemmatizer.Kind.PROGRESSIVE);
        kind("walked", "walk", Lemmatizer.Kind.PAST);
        kind("nicer", "nice", Lemmatizer.Kind.COMPARATIVE);
        kind("nicest", "nice", Lemmatizer.Kind.SUPERLATIVE);
        kind("classes", "class", Lemmatizer.Kind.PLURAL);
        kind("gently", "gentle", Lemmatizer.Kind.IRREGULAR);
        kind("tolerably", "tolerable", Lemmatizer.Kind.ADVERB);
        kind("surprisingly", "surprising", Lemmatizer.Kind.PARTICIPLE_ADVERB);
        kind("organise", "organize", Lemmatizer.Kind.VERB_SPELLING);
        if (failures == 0) System.out.println("LemmatizerTest: OK");
        else System.exit(1);
    }

    private static void exact(String word, String... expected) {
        List<String> forms = Lemmatizer.candidates(word);
        check(forms.equals(List.of(expected)), word, forms, List.of(expected).toString());
    }

    private static void kind(String word, String key, Lemmatizer.Kind kind) {
        check(Lemmatizer.inflectionCandidates(word).contains(new Lemmatizer.Candidate(key, kind)),
                word, Lemmatizer.candidates(word), key + " from " + kind);
    }
}
