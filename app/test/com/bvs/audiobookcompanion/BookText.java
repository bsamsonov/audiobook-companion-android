package com.bvs.audiobookcompanion;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;

final class BookText {
    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            System.err.println("Usage: BookText <book.epub|fb2|fb2.zip>");
            System.exit(1);
        }

        Book book = Books.open(new File(args[0]));
        PrintWriter out = new PrintWriter(System.out, false, StandardCharsets.UTF_8);
        out.println("#" + book.title + "\t" + book.author + "\t" + book.lang);
        for (int i = 0; i < book.blocks.size(); i++) {
            Block block = book.blocks.get(i);
            out.println(i + "\t" + block.kind + "\t" + escape(block.text));
        }
        out.println("#sentences");
        Sentences sentences = Sentences.of(book);
        for (int i = 0; i < sentences.size(); i++) {
            Position start = sentences.start(i);
            out.println(i + "\t" + start.block + "\t" + start.offset + "\t" + sentences.end(i).offset);
        }
        if (out.checkError()) throw new IOException("Could not write book TSV");
    }

    private static String escape(String text) {
        return text.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n");
    }
}
