package com.bvs.audiobookcompanion;

final class Block {
    static final int PARAGRAPH = 0, HEADING = 1, SUBTITLE = 2, POEM = 3,
            EPIGRAPH = 4, CITE = 5, EMPTY = 6;
    static final int BOLD = 1, ITALIC = 2;

    final int kind, level;
    final String text;
    final int[] styles;

    Block(int kind, int level, String text, int[] styles) {
        this.kind = kind;
        this.level = level;
        this.text = text;
        this.styles = styles;
    }
}
