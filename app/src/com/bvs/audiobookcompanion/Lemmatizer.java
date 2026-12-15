package com.bvs.audiobookcompanion;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class Lemmatizer {
    private Lemmatizer() {}

    enum Kind {
        EXACT, APOSTROPHE, IRREGULAR, PLURAL, PAST, PROGRESSIVE, COMPARATIVE, SUPERLATIVE, ADVERB,
        PARTICIPLE_ADVERB, NEGATED,
        MAN_PLURAL, VERB_SPELLING, NOUN_SPELLING, OUR_SPELLING, ADVERB_SPELLING, FORWARDS, TOE_ADJECTIVE
    }

    record Candidate(String key, Kind kind) {}

    // Base form followed by its irregular forms. Some forms occur under several bases.
    // Verbs up to the first empty line, then nouns, then the rest.
    private static final String TABLE = """
            abide abode
            alight alit
            arise arose arisen
            awake awoke awoken
            be am is are was were been being
            bear bore born borne
            beat beaten
            become became
            befall befell befallen
            beget begot begotten
            begin began begun
            behold beheld
            bend bent
            bereave bereft
            beseech besought
            bespeak bespoke bespoken
            bid bade bidden
            bind bound
            bite bit bitten
            bleed bled
            bless blest
            blow blew blown
            break broke broken
            breed bred
            bring brought
            build built
            burn burnt
            buy bought
            catch caught
            chide chid chidden
            choose chose chosen
            cleave cleft clove cloven
            cling clung
            clothe clad
            come came
            creep crept
            crossbreed crossbred
            deal dealt
            dig dug
            dive dove
            do does did done doing
            draw drew drawn
            dream dreamt
            drink drank drunk
            drive drove driven
            dwell dwelt
            eat ate eaten
            fall fell fallen
            feed fed
            feel felt
            fight fought
            find found
            flee fled
            fling flung
            fly flew flown
            forbid forbade forbad forbidden
            foreknow foreknew foreknown
            forego forewent foregone
            foresee foresaw foreseen
            foretell foretold
            forget forgot forgotten
            forgive forgave forgiven
            forgo forwent forgone
            forsake forsook forsaken
            freeze froze frozen
            get got gotten
            gild gilt
            gird girt
            give gave given
            go goes went gone going
            grind ground
            grow grew grown
            handwrite handwrote handwritten
            hang hung
            have has had
            hear heard
            heave hove
            hew hewn
            hide hid hidden
            hold held
            inlay inlaid
            interbreed interbred
            interweave interwove interwoven
            keep kept
            kneel knelt
            know knew known
            lade laden
            lay laid
            lead led
            lean leant
            leap leapt
            learn learnt
            leave left
            lend lent
            lie lay lain lying
            light lit
            lose lost
            make made
            mean meant
            meet met
            misdeal misdealt
            mishear misheard
            mislay mislaid
            mislead misled
            misspell misspelt
            mistake mistook mistaken
            misunderstand misunderstood
            mow mown
            outdo outdid outdone
            outdraw outdrew outdrawn
            outfight outfought
            outgrow outgrew outgrown
            outrun outran
            outsell outsold
            outshine outshone
            outthink outthought
            overbear overbore overborne
            overcome overcame
            overdo overdid overdone
            overdraw overdrew overdrawn
            overeat overate overeaten
            overfeed overfed
            overfly overflew overflown
            overgrow overgrew overgrown
            overhang overhung
            overhear overheard
            overlay overlaid
            overlie overlay overlain
            overpay overpaid
            override overrode overridden
            overrun overran
            oversee oversaw overseen
            overshoot overshot
            oversleep overslept
            overspend overspent
            overtake overtook overtaken
            overthrow overthrew overthrown
            overwrite overwrote overwritten
            partake partook partaken
            pay paid
            plead pled
            prepay prepaid
            prove proven
            rebuild rebuilt
            redo redid redone
            refreeze refroze refrozen
            relearn relearnt
            remake remade
            rend rent
            repay repaid
            rerun reran
            resell resold
            resend resent
            retake retook retaken
            retell retold
            rethink rethought
            rewind rewound
            rewrite rewrote rewritten
            ride rode ridden
            ring rang rung
            rise rose risen
            rive riven
            run ran
            saw sawn
            say said
            see saw seen
            seek sought
            sell sold
            send sent
            set set
            sew sewn
            shake shook shaken
            shave shaven
            shear shorn
            shine shone
            shit shat
            shoe shod
            shoot shot
            show shown
            shrink shrank shrunk shrunken
            shrive shrove shriven
            sing sang sung
            sink sank sunk sunken
            sit sat
            slay slew slain
            sleep slept
            slide slid
            sling slung
            slink slunk
            smell smelt
            smite smote smitten
            sneak snuck
            sow sown
            speak spoke spoken
            speed sped
            spell spelt
            spend spent
            spill spilt
            spin spun span
            spit spat
            spoil spoilt
            spring sprang sprung
            stand stood
            stave stove
            steal stole stolen
            stick stuck
            sting stung
            stink stank stunk
            strew strewn
            stride strode stridden
            strike struck stricken
            string strung
            strive strove striven
            sunburn sunburnt
            swear swore sworn
            sweep swept
            swell swollen
            swim swam swum
            swing swung
            take took taken
            teach taught
            tear tore torn
            tell told
            think thought
            thrive throve thriven
            throw threw thrown
            tread trod trodden
            typewrite typewrote typewritten
            unbind unbound
            underdo underdid underdone
            underlie underlay underlain
            underpay underpaid
            undersell undersold
            understand understood
            undertake undertook undertaken
            underwrite underwrote underwritten
            undo undid undone
            unfreeze unfroze unfrozen
            unlearn unlearnt
            unmake unmade
            unstick unstuck
            unstring unstrung
            unwind unwound
            uphold upheld
            wake woke woken
            waylay waylaid
            wear wore worn
            weave wove woven
            weep wept
            win won
            wind wound
            withdraw withdrew withdrawn
            withhold withheld
            withstand withstood
            wring wrung
            write wrote written
            can could
            may might
            shall should
            will would
            age aging
            axe axing
            die died dying
            eye eying
            ice icing
            owe owing
            tie tied tying
            use using
            vie vied vying

            axis axes
            analysis analyses
            antenna antennae
            appendix appendices
            bacterium bacteria
            basis bases
            cactus cacti
            calf calves
            child children
            codex codices
            corpus corpora
            crisis crises
            criterion criteria
            curriculum curricula
            datum data
            diagnosis diagnoses
            die dice
            dwarf dwarves
            elf elves
            erratum errata
            ellipsis ellipses
            focus foci
            foot feet
            formula formulae
            fungus fungi
            genus genera
            goose geese
            half halves
            hoof hooves
            hypothesis hypotheses
            index indices
            knife knives
            larva larvae
            leaf leaves
            life lives
            loaf loaves
            louse lice
            man men
            matrix matrices
            medium media
            memorandum memoranda
            millennium millennia
            mouse mice
            nucleus nuclei
            oasis oases
            octopus octopi octopodes
            ox oxen
            parenthesis parentheses
            person people
            phenomenon phenomena
            radius radii
            scarf scarves
            self selves
            shelf shelves
            stimulus stimuli
            stratum strata
            syllabus syllabi
            synopsis synopses
            synthesis syntheses
            testis testes
            thesis theses
            thief thieves
            tooth teeth
            vertebra vertebrae
            vertex vertices
            vita vitae
            wife wives
            wolf wolves
            woman women

            good better best
            well better best
            bad worse worst
            badly worse worst
            ill worse worst
            far farther further farthest furthest
            little less least
            many more most
            much more most
            old elder eldest
            few fewest
            due duly
            gentle gently
            simple simply
            true truly
            whole wholly
            """;

    private static final Map<String, List<String>> IRREGULAR = irregularForms(TABLE);
    private static final Map<String, List<String>> IRREGULAR_VERBS = irregularForms(TABLE.substring(0, TABLE.indexOf("\n\n")));

    /** The normalized word first, followed by possible dictionary forms. */
    static List<String> candidates(String word) {
        return List.of(inflections(normalize(word)).toArray(new String[0]));
    }

    /** Whether the normalized word is a past or an -ing form of {@code base}: flew or flying for fly, not flies. */
    static boolean isVerbForm(String normalized, String base) {
        String word = stripApostropheSuffix(normalized);
        if (word.equals(base)) return false;
        return word.endsWith("ed") || word.endsWith("ing")
                || IRREGULAR_VERBS.getOrDefault(word, List.of()).contains(base);
    }

    static String normalize(String word) {
        if (word == null) return "";
        String text = word.toLowerCase(Locale.ROOT).replace('‘', '\'').replace('’', '\'')
                .replace('ʼ', '\'').replace('＇', '\'');
        int start = 0;
        int end = text.length();
        boolean quoted = false;
        while (start < end) {
            int c = text.codePointAt(start);
            if (Character.isLetterOrDigit(c)) break;
            if (c == '\'') quoted = true;
            start += Character.charCount(c);
        }
        while (end > start) {
            int c = text.codePointBefore(end);
            int type = Character.getType(c);
            if (Character.isLetterOrDigit(c) || type == Character.NON_SPACING_MARK
                    || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK) break;
            if (c == '\'' && !quoted && end > start + 1 && text.charAt(end - 2) == 's') break;
            end -= Character.charCount(c);
        }
        return text.substring(start, end);
    }

    static Set<String> inflections(String word) {
        return forms(word).keySet();
    }

    static List<Candidate> inflectionCandidates(String word) {
        List<Candidate> candidates = new ArrayList<>();
        forms(word).forEach((key, kind) -> candidates.add(new Candidate(key, kind)));
        return candidates;
    }

    private static Map<String, Kind> forms(String word) {
        Map<String, Kind> forms = new LinkedHashMap<>();
        if (word.isEmpty()) return forms;
        forms.put(word, Kind.EXACT);
        String base = switch (word) {
            case "can't" -> "can";
            case "won't" -> "will";
            case "shan't" -> "shall";
            default -> stripApostropheSuffix(word);
        };
        // A clitic keeps the word (elizabeth's, daisy'll); a negation is a verb: won't is will, not the name Will.
        forms.putIfAbsent(base, word.endsWith("n't") ? Kind.IRREGULAR : Kind.APOSTROPHE);
        for (String key : IRREGULAR.getOrDefault(base, List.of())) forms.putIfAbsent(key, Kind.IRREGULAR);
        addSuffixForms(base, forms);
        // These common readings collide with otherwise compatible stems in WikDict.
        switch (base) {
            case "only" -> forms.remove("on");
            case "after" -> forms.remove("aft");
            case "morning" -> forms.remove("morn");
            case "evening" -> forms.remove("even");
        }
        addVariantForms(base, forms);
        return forms;
    }

    private static String stripApostropheSuffix(String word) {
        if (word.endsWith("n't")) return word.length() > 3 ? strip(word, 3) : word;
        if (word.endsWith("s'")) return strip(word, 1);
        int apostrophe = word.lastIndexOf('\'');
        if (apostrophe > 0) {
            switch (word.substring(apostrophe + 1)) {
                case "s", "d", "m", "re", "ve", "ll": return word.substring(0, apostrophe);
            }
        }
        return word;
    }

    private static void addSuffixForms(String word, Map<String, Kind> forms) {
        int length = word.length();
        if (length > 3 && word.endsWith("s")) {
            if (word.endsWith("ies")) forms.putIfAbsent(strip(word, 3) + "y", Kind.PLURAL);
            else if (word.endsWith("es")) {
                String stem = strip(word, 2);
                if ("osxz".indexOf(stem.charAt(stem.length() - 1)) >= 0
                        || stem.endsWith("ch") || stem.endsWith("sh")) forms.putIfAbsent(stem, Kind.PLURAL);
                if (stem.endsWith("zz")) forms.putIfAbsent(strip(stem, 1), Kind.PLURAL);
            }
            forms.putIfAbsent(strip(word, 1), Kind.PLURAL);
        } else if (length > 3 && (word.endsWith("ed") || word.endsWith("er") || word.endsWith("est")
                || word.endsWith("ing"))) {
            Kind kind = switch (word.substring(length - 2)) {
                case "ed" -> Kind.PAST;
                case "er" -> Kind.COMPARATIVE;
                case "st" -> Kind.SUPERLATIVE;
                default -> Kind.PROGRESSIVE;
            };
            String stem = strip(word, kind == Kind.SUPERLATIVE || kind == Kind.PROGRESSIVE ? 3 : 2);
            if (stem.endsWith("i") && stem.length() > 1) forms.putIfAbsent(strip(stem, 1) + "y", kind);
            addStems(stem, kind, forms);
        } else if (length > 3 && word.endsWith("ly")) {
            if (word.endsWith("ily")) forms.putIfAbsent(strip(word, 3) + "y", Kind.ADVERB);
            Kind kind = length > 6 && word.endsWith("ingly") ? Kind.PARTICIPLE_ADVERB : Kind.ADVERB;   // not singly
            forms.putIfAbsent(strip(word, 2), kind);
            if (length > 5 && word.endsWith("ally")) forms.putIfAbsent(strip(word, 4), Kind.ADVERB);
        }
    }

    private static void addStems(String stem, Kind kind, Map<String, Kind> forms) {
        int length = stem.length();
        if (length < 2) return;
        char last = stem.charAt(length - 1);
        char previous = stem.charAt(length - 2);
        boolean doubled = last == previous && isConsonant(last);
        boolean silentE = isConsonant(last) && "wxy".indexOf(last) < 0 && isVowel(previous)
                && (length == 2 || isConsonant(stem.charAt(length - 3)));
        if (doubled && "lsz".indexOf(last) < 0) forms.putIfAbsent(strip(stem, 1), kind);
        if (silentE) forms.putIfAbsent(stem + "e", kind);
        if (length > 2 || isVowel(last) || isVowel(previous)) forms.putIfAbsent(stem, kind);
        if (doubled) forms.putIfAbsent(strip(stem, 1), kind);
        // Forms such as owed and dyed keep e; words in -eed such as seed do not come from see.
        boolean shortPast = kind == Kind.PAST && length == 2 && last != 'e'
                && isAsciiLetter(last) && isAsciiLetter(previous);
        if (!silentE && !doubled && (length > 2 || shortPast)) {
            forms.putIfAbsent(stem + "e", kind);
        }
    }

    private static void addVariantForms(String word, Map<String, Kind> forms) {
        int length = word.length();
        if (length > 4 && word.endsWith("men")) forms.putIfAbsent(strip(word, 3) + "man", Kind.MAN_PLURAL);
        if (word.endsWith("ably") || word.endsWith("ibly")) forms.putIfAbsent(strip(word, 1) + "e", Kind.ADVERB);
        // British -our: a noun or a verb (honour, colour, favour), the plural or the verb with -s.
        if (length > 4 && word.endsWith("our")) forms.putIfAbsent(strip(word, 3) + "or", Kind.OUR_SPELLING);
        if (length > 5 && word.endsWith("ours")) forms.putIfAbsent(strip(word, 4) + "or", Kind.OUR_SPELLING);
        switch (word) {
            case "afterward" -> forms.putIfAbsent("afterwards", Kind.ADVERB_SPELLING);
            case "forwards" -> forms.put("forward", Kind.FORWARDS);   // also the plural and the verb of forward
            case "anyways", "backwards", "downwards", "eastwards", "homewards", "inwards",
                    "northwards", "onwards", "outwards", "southwards", "towards", "upwards", "westwards" ->
                    forms.put(strip(word, 1), Kind.ADVERB_SPELLING);
            case "enquiry", "enquiries" -> forms.putIfAbsent("inquiry", Kind.NOUN_SPELLING);
            // The adjective describes having toes. WikDict has the noun toe, and no verb sense.
            case "toed" -> {
                forms.remove("to");
                forms.put("toe", Kind.TOE_ADJECTIVE);
            }
        }
        addIzeForms(word, forms);
    }

    private static void addIzeForms(String word, Map<String, Kind> forms) {
        String singular = word.endsWith("s") ? strip(word, 1) : word;
        if (singular.endsWith("isation")) {
            forms.putIfAbsent(strip(singular, "isation".length()) + "ization", Kind.NOUN_SPELLING);
            return;
        }
        String base = word;
        if (word.endsWith("ises") || word.endsWith("ised")) base = strip(word, 1);
        else if (word.endsWith("ising")) base = strip(word, 3) + "e";
        if (base.length() < 5 || !base.endsWith("ise")) return;
        String stem = strip(base, 3);
        forms.putIfAbsent(stem + "ize", Kind.VERB_SPELLING);
        if (word.endsWith("ised")) forms.putIfAbsent(stem + "ized", Kind.PAST);
        if (word.endsWith("ising")) forms.putIfAbsent(stem + "izing", Kind.PROGRESSIVE);
    }

    private static boolean isVowel(char c) { return "aeiou".indexOf(c) >= 0; }

    private static boolean isAsciiLetter(char c) { return c >= 'a' && c <= 'z'; }

    private static boolean isConsonant(char c) { return isAsciiLetter(c) && !isVowel(c); }

    private static String strip(String value, int count) { return value.substring(0, value.length() - count); }

    private static Map<String, List<String>> irregularForms(String table) {
        Map<String, List<String>> forms = new HashMap<>();
        for (String row : table.split("\n")) {
            String[] words = row.split(" ");
            for (int i = 1; i < words.length; i++) {
                forms.computeIfAbsent(words[i], unused -> new ArrayList<>()).add(words[0]);
            }
        }
        return forms;
    }
}
