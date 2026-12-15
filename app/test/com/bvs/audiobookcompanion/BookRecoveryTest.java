package com.bvs.audiobookcompanion;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static com.bvs.audiobookcompanion.BooksTest.eq;
import static com.bvs.audiobookcompanion.BooksTest.open;
import static com.bvs.audiobookcompanion.BooksTest.styles;
import static com.bvs.audiobookcompanion.BooksTest.texts;
import static com.bvs.audiobookcompanion.BooksTest.toc;
import static com.bvs.audiobookcompanion.BooksTest.zip;
import static java.nio.charset.StandardCharsets.UTF_8;

final class BookRecoveryTest {
    public static void main(String[] args) throws Exception {
        List<String> failures = new ArrayList<>();
        run(failures, "attribute quote", BookRecoveryTest::attributeQuote);
        run(failures, "commented HTML encoding", BookRecoveryTest::htmlEncoding);
        run(failures, "commented FB2 encoding", BookRecoveryTest::fb2Encoding);
        run(failures, "inline SVG", BookRecoveryTest::svg);
        run(failures, "CP866 FB2 ZIP", BookRecoveryTest::fb2Zip);
        run(failures, "CP866 EPUB", BookRecoveryTest::epubZip);
        run(failures, "nested heading blocks", BookRecoveryTest::nestedHeading);
        run(failures, "unclosed title", BookRecoveryTest::unclosedTitle);
        run(failures, "plain HTML chapter labels", BookRecoveryTest::htmlChapters);
        run(failures, "plain TXT chapter labels", BookRecoveryTest::txtChapters);
        run(failures, "plain EPUB chapter labels", BookRecoveryTest::epubChapters);
        run(failures, "FB2 heading classes", BookRecoveryTest::headingClasses);
        run(failures, "EPUB TOC heading", BookRecoveryTest::tocHeading);
        if (!failures.isEmpty()) throw new AssertionError(String.join("\n", failures));
        System.out.println("BookRecoveryTest: ok");
    }

    private interface Scenario { void run() throws IOException; }

    private static void run(List<String> failures, String name, Scenario scenario) {
        try {
            scenario.run();
        } catch (IOException | AssertionError error) {
            failures.add(name + ": " + error);
        }
    }

    private static void attributeQuote() throws IOException {
        eq(List.of("Before", "One", "Two"),
                texts(html("<p>Before</p><p id='broken>One</p><p>Two</p>")));
        eq(List.of("One", "Two"), texts(html("<p id=\"broken>One\n<p>Two</p>")));
        eq(List.of("One", "Two"), texts(html("<p title='3 > 2 < 4'>One</p><p>Two</p>")));
        String longText = "x".repeat(20_000);
        eq(List.of(longText, "Two"), texts(html("<p id='broken>" + longText + "</p><p>Two</p>")));
    }

    private static void htmlEncoding() throws IOException {
        eq(List.of("Café"), texts(html(
                "<!-- <meta charset=windows-1251>\n --><meta charset=UTF-8><p>Café</p>")));
        eq(List.of("Café"), texts(html("<p>Café</p><!-- <meta charset=windows-1251>")));
    }

    private static void fb2Encoding() throws IOException {
        byte[] bytes = ("<!-- <?xml encoding='windows-1251'?> --><?xml encoding='UTF-8'?>"
                + "<FictionBook><body><p>Книга</p></body></FictionBook>").getBytes(UTF_8);
        eq(List.of("Книга"), texts(open(bytes, "book.fb2")));
    }

    private static void svg() throws IOException {
        eq(List.of("Before after"), texts(html(
                "<p>Before <svg><foreignObject><div>Hidden</div></foreignObject></svg> after</p>")));
        eq(List.of("Before after"), texts(html("""
                <p><a>Before <svg><svg><a>Hidden</a></svg><!-- </svg> -->
                <![CDATA[</svg>]]><text>Hidden too</text></svg> after</a></p>
                """)));
    }

    private static void fb2Zip() throws IOException {
        byte[] bytes = legacyZip("Книга.fb2", "<FictionBook><body><p>Текст</p></body></FictionBook>");
        eq(List.of("Текст"), texts(open(bytes, "book.fb2.zip")));
        Path file = Files.createTempFile("book-", ".fb2.zip");
        try {
            Files.write(file, bytes);
            eq(Books.Format.FB2_ZIP, Books.format(file.toFile()));
            eq(List.of("Текст"), texts(Books.open(file.toFile())));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static void epubZip() throws IOException {
        byte[] bytes = legacyZip("mimetype", "application/epub+zip",
                "Книга/package.opf", packageXml("", ""), "Книга/chap.xhtml", "<p>Текст</p>");
        eq(List.of("Текст"), texts(open(bytes, "book.epub")));
    }

    private static void nestedHeading() throws IOException {
        Book book = html("<h1><p>Chapter 1</p><p><b>continued</b></p></h1>"
                + "<h2><div class='title'>Part I</div></h2><p>Body</p>");
        eq(List.of("Chapter 1 continued", "Part I", "Body"), texts(book));
        eq(List.of("1:0:Chapter 1 continued", "2:1:Part I"), toc(book));
        styles(book.blocks.get(0), 10, 19, Block.BOLD);
    }

    private static void unclosedTitle() throws IOException {
        Book book = html("<title>My Book<body><p>Chapter 1</p>");
        eq("My Book", book.title);
        eq(List.of("Chapter 1"), texts(book));
        Book noBody = html("<title>My Book<div>Opening</div>");
        eq("My Book", noBody.title);
        eq(List.of("Opening"), texts(noBody));
    }

    private static void htmlChapters() throws IOException {
        Book book = html("<title>My Book</title><h2>My Book</h2><p>I</p><p>999</p>"
                + "<p>Chapter One</p><p>Part XIV</p><p>Глава 3</p><p>Часть первая</p>"
                + "<p>L</p><p>LI</p><p>IL</p><p>1000</p><p>Chapter One begins here</p>"
                + "<p>Chapter " + "a".repeat(40) + "</p>");
        eq(List.of("1:1:I", "1:2:999", "1:3:Chapter One", "1:4:Part XIV", "1:5:Глава 3",
                "1:6:Часть первая", "1:7:L"), toc(book));
        eq(Block.HEADING, book.blocks.get(0).kind);
        eq(List.of("2:0:Introduction"), toc(html("<h2>Introduction</h2><p>Chapter One</p>")));
    }

    private static void txtChapters() throws IOException {
        Book book = open("Chapter One\n\nSome prose.\nWrapped line.\n\nII\n\nMore prose."
                .getBytes(UTF_8), "book.txt");
        eq(List.of("Chapter One", "Some prose. Wrapped line.", "II", "More prose."), texts(book));
        eq(List.of("1:0:Chapter One", "1:2:II"), toc(book));
    }

    private static void epubChapters() throws IOException {
        byte[] bytes = zip("mimetype", "application/epub+zip", "book.opf", packageXml(
                        "<metadata><title>My Book</title></metadata>",
                        "<item id='nav' href='nav.xhtml' properties='nav'/>"),
                "chap.xhtml", "<h2>My Book</h2><p>I</p><p>Prose.</p><p>II</p>",
                "nav.xhtml", "<nav epub:type='toc'><ol><li><a href='chap.xhtml'>Start</a></li></ol></nav>");
        eq(List.of("1:1:I", "1:3:II"), toc(open(bytes, "book.epub")));
        byte[] fullToc = zip("mimetype", "application/epub+zip", "book.opf", packageXml("",
                        "<item id='nav' href='nav.xhtml' properties='nav'/>"),
                "chap.xhtml", "<p id='one'>I</p><p id='two'>II</p>",
                "nav.xhtml", "<nav epub:type='toc'><ol><li><a href='chap.xhtml#one'>Start</a></li>"
                        + "<li><a href='chap.xhtml#two'>Next</a></li></ol></nav>");
        eq(List.of("1:0:Start", "1:1:Next"), toc(open(fullToc, "book.epub")));
    }

    private static void headingClasses() throws IOException {
        Book book = epub("<div class='title'><p>Intro</p></div><div class='other title2'>"
                + "<p id='part'>Chapter</p><p><em>continuation</em></p></div>"
                + "<div class='subtitle title2-extra'>Prose</div>");
        eq(List.of("Intro", "Chapter continuation", "Prose"), texts(book));
        eq(List.of("1:0:Intro", "2:1:Chapter continuation"), toc(book));
        styles(book.blocks.get(1), 8, 20, Block.ITALIC);
        byte[] withAnchor = zip("mimetype", "application/epub+zip", "book.opf", packageXml("",
                        "<item id='nav' href='nav.xhtml' properties='nav'/>"),
                "chap.xhtml", "<div class='title2'><p>First</p><p id='target'>Second</p></div><p>Prose</p>",
                "nav.xhtml", "<nav epub:type='toc'><ol><li><a href='chap.xhtml#target'>Chapter</a></li></ol></nav>");
        eq(List.of("1:0:Chapter"), toc(open(withAnchor, "book.epub")));
    }

    private static void tocHeading() throws IOException {
        byte[] bytes = zip("mimetype", "application/epub+zip", "book.opf", packageXml("",
                        "<item id='nav' href='nav.xhtml' properties='nav'/>"),
                "chap.xhtml", "<p id='a'>MaIN&nbsp;Title[2]</p><p id='b'>Prose</p>",
                "nav.xhtml", "<nav epub:type='toc'><ol><li><ol><li><a href='chap.xhtml#a'>main title</a>"
                        + "</li><li><a href='chap.xhtml#b'>Different</a></li></ol></li></ol></nav>");
        Book book = open(bytes, "book.epub");
        eq(List.of("2:0:main title", "2:1:Different"), toc(book));
        eq(List.of("MaIN Title[2]", "Prose"), texts(book));
        eq(Block.HEADING, book.blocks.get(0).kind);
        eq(2, book.blocks.get(0).level);
        eq(Block.PARAGRAPH, book.blocks.get(1).kind);
    }

    private static String packageXml(String metadata, String manifest) {
        return "<package>" + metadata + "<manifest><item id='c' href='chap.xhtml'/>" + manifest
                + "</manifest><spine><itemref idref='c'/></spine></package>";
    }

    private static Book epub(String chapter) throws IOException {
        return open(zip("mimetype", "application/epub+zip", "book.opf", packageXml("", ""),
                "chap.xhtml", chapter), "book.epub");
    }

    private static Book html(String body) throws IOException {
        return open(("<html>" + body + "</html>").getBytes(UTF_8), "book.html");
    }

    private static byte[] legacyZip(String... entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, Charset.forName("CP866"))) {
            for (int i = 0; i < entries.length; i += 2) {
                zip.putNextEntry(new ZipEntry(entries[i]));
                zip.write(entries[i + 1].getBytes(UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }
}
