package com.bvs.audiobookcompanion;

/** One card; fields as in the owner's other deck. Plain text, no HTML. */
final class Card {
    final String word, ipa, translation, example, source;

    Card(String word, String ipa, String translation, String example, String source) {
        this.word = word;
        this.ipa = ipa;
        this.translation = translation;
        this.example = example;
        this.source = source;
    }
}
