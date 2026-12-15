package com.bvs.audiobookcompanion;

import java.util.List;

final class Book {
    final String title, author, lang;
    final List<Block> blocks;
    final List<TocEntry> toc;

    Book(String title, String author, String lang, List<Block> blocks, List<TocEntry> toc) {
        this.title = title;
        this.author = author;
        this.lang = lang;
        this.blocks = List.of(blocks.toArray(new Block[0]));
        this.toc = List.of(toc.toArray(new TocEntry[0]));
    }
}
