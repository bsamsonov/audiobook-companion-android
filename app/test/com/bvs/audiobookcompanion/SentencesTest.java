package com.bvs.audiobookcompanion;

import java.util.List;

import static com.bvs.audiobookcompanion.BooksTest.eq;

final class SentencesTest {
    public static void main(String[] args) {
        blocksAndLookup();
        paragraph("", "Mr. Smith came. He sat.", 0, 15, 16, 23);
        paragraph("en", "\"Yes,\" he said. \"No.\"", 0, 15, 16, 21);
        paragraph("ru", "Привет! Как дела? Хорошо.", 0, 7, 8, 17, 18, 25);
        paragraph("en", "A😀. B.", 0, 4, 5, 7);
        System.out.println("SentencesTest: ok");
    }

    private static void blocksAndLookup() {
        Sentences sentences = Sentences.of(book("en",
                block(Block.PARAGRAPH, "  First.  Second?  "),
                block(Block.EMPTY, "Ignored."),
                block(Block.PARAGRAPH, " \t\u00a0"),
                block(Block.PARAGRAPH, " — … !? "),
                block(Block.PARAGRAPH, " Third "),
                block(Block.HEADING, " Chapter 1. The beginning "),
                block(Block.SUBTITLE, "\t Part 1. The title ")));
        eq(5, sentences.size());
        range(sentences, 0, 0, 2, 8);
        range(sentences, 1, 0, 10, 17);
        range(sentences, 2, 4, 1, 6);
        range(sentences, 3, 5, 1, 25);
        range(sentences, 4, 6, 2, 19);

        eq(-1, sentences.indexOf(new Position(0, 1)));
        eq(0, sentences.indexOf(new Position(0, 2)));
        eq(0, sentences.indexOf(new Position(0, 4)));
        eq(0, sentences.indexOf(new Position(0, 8)));
        eq(0, sentences.indexOf(new Position(0, 9)));
        eq(1, sentences.indexOf(new Position(0, 10)));
        eq(1, sentences.indexOf(new Position(1, 0)));
        eq(1, sentences.indexOf(new Position(3, 0)));
        eq(1, sentences.indexOf(new Position(4, 0)));
        eq(2, sentences.indexOf(new Position(4, 1)));
        eq(4, sentences.indexOf(new Position(7, 0)));

        Sentences empty = Sentences.of(book("en"));
        eq(0, empty.size());
        eq(-1, empty.indexOf(new Position(0, 0)));
    }

    private static void paragraph(String lang, String text, int... offsets) {
        Sentences sentences = Sentences.of(book(lang, block(Block.PARAGRAPH, text)));
        eq(offsets.length / 2, sentences.size());
        for (int i = 0; i < sentences.size(); i++) {
            range(sentences, i, 0, offsets[i * 2], offsets[i * 2 + 1]);
        }
    }

    private static void range(Sentences sentences, int i, int block, int start, int end) {
        eq(new Position(block, start), sentences.start(i));
        eq(new Position(block, end), sentences.end(i));
    }

    private static Block block(int kind, String text) {
        return new Block(kind, 0, text, new int[0]);
    }

    private static Book book(String lang, Block... blocks) {
        return new Book("", "", lang, List.of(blocks), List.of());
    }
}
