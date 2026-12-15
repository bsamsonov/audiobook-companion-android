package com.bvs.audiobookcompanion;

import java.text.BreakIterator;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;

/** Sentence ranges in reading order, with UTF-16 offsets into each block. */
final class Sentences {
    private int[] blocks = new int[64];
    private int[] starts = new int[64];
    private int[] ends = new int[64];
    private int size;

    private Sentences() {}

    static Sentences of(Book book) {
        Sentences sentences = new Sentences();
        Locale locale = book.lang == null ? Locale.ROOT
                : Locale.forLanguageTag(Whitespace.strip(book.lang).replace('_', '-'));
        BreakIterator iterator = BreakIterator.getSentenceInstance(
                locale.getLanguage().isEmpty() ? Locale.US : locale);
        Matcher abbreviation = Words.ABBREVIATION.matcher("");

        for (int i = 0; i < book.blocks.size(); i++) {
            Block block = book.blocks.get(i);
            if (block.kind == Block.EMPTY || block.text.isEmpty()) continue;
            String text = block.text;
            if (block.kind == Block.HEADING || block.kind == Block.SUBTITLE) {
                sentences.add(i, text, 0, text.length());
                continue;
            }

            iterator.setText(text);
            abbreviation.reset(text);
            int start = iterator.first();
            for (int end = iterator.next(); end != BreakIterator.DONE; end = iterator.next()) {
                if (end < text.length() && abbreviation.region(start, end).matches()) continue;
                sentences.add(i, text, start, end);
                start = end;
            }
        }
        return sentences;
    }

    int size() { return size; }

    Position start(int i) {
        Objects.checkIndex(i, size);
        return new Position(blocks[i], starts[i]);
    }

    Position end(int i) {
        Objects.checkIndex(i, size);
        return new Position(blocks[i], ends[i]);
    }

    /** The last sentence that starts at or before the requested position. */
    int indexOf(Position p) {
        int low = 0, high = size;
        while (low < high) {
            int mid = (low + high) >>> 1;
            int block = blocks[mid];
            if (block < p.block || (block == p.block && starts[mid] <= p.offset)) low = mid + 1;
            else high = mid;
        }
        return low - 1;
    }

    private void add(int block, String text, int start, int end) {
        while (start < end && Markup.isSpace(text.charAt(start))) start++;
        while (end > start && Markup.isSpace(text.charAt(end - 1))) end--;
        if (!hasContent(text, start, end)) return;
        if (size == blocks.length) {
            int capacity = size * 2;
            blocks = Arrays.copyOf(blocks, capacity);
            starts = Arrays.copyOf(starts, capacity);
            ends = Arrays.copyOf(ends, capacity);
        }
        blocks[size] = block;
        starts[size] = start;
        ends[size] = end;
        size++;
    }

    private static boolean hasContent(String text, int start, int end) {
        for (int i = start; i < end;) {
            int cp = text.codePointAt(i);
            if (!Markup.isSpace(text.charAt(i)) && !isPunctuation(cp)) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    private static boolean isPunctuation(int cp) {
        return switch (Character.getType(cp)) {
            case Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION,
                    Character.START_PUNCTUATION, Character.END_PUNCTUATION,
                    Character.INITIAL_QUOTE_PUNCTUATION, Character.FINAL_QUOTE_PUNCTUATION,
                    Character.OTHER_PUNCTUATION -> true;
            default -> false;
        };
    }
}
