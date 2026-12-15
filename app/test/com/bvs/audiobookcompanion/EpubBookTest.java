package com.bvs.audiobookcompanion;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;

import static com.bvs.audiobookcompanion.BooksTest.eq;
import static com.bvs.audiobookcompanion.BooksTest.meta;
import static com.bvs.audiobookcompanion.BooksTest.open;
import static com.bvs.audiobookcompanion.BooksTest.styles;
import static com.bvs.audiobookcompanion.BooksTest.texts;
import static com.bvs.audiobookcompanion.BooksTest.toc;
import static com.bvs.audiobookcompanion.BooksTest.zip;

final class EpubBookTest {
    public static void main(String[] args) {
        try {
            nav();
            ncx();
            fallback();
            System.out.println("EpubBookTest: ok");
        } catch (Exception | AssertionError error) {
            error.printStackTrace();
            System.exit(1);
        }
    }

    private static void nav() throws IOException {
        byte[] bytes = zip("OPS/Text/other.xhtml", "<html><body><p>Last</p></body></html>",
                "OPS/Text/A B+.xhtml", """
                        <?xml version="1.0" encoding='UTF-8'?>
                        <html><head><title>Excluded</title></head><body>
                        <p>Before <a id="between"></a>more</p>
                        <div id="empty"></div><h3 id="first">Chap&nbsp;ter</h3>
                        <div><p><strong>AB<em>C</em></strong><br>New</p></div>
                        </body></html>
                        """,
                "META-INF/container.xml", "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
                "OPS/book.opf", """
                        <package><metadata><dc:title>The Book</dc:title><dc:creator>First Author</dc:creator>
                        <dc:creator>Second Author</dc:creator><dc:language>EN-US</dc:language></metadata>
                        <manifest><item id="other" href="Text/other.xhtml"/>
                          <item id="main" href="Text/A%20B+.xhtml"/>
                          <item id="nav" href="Nav/contents.xhtml" properties="scripted nav"/>
                          <item id="ncx" href="old.ncx"/>
                        </manifest><spine toc="ncx"><itemref idref="main"/><itemref idref="other"/></spine></package>
                        """,
                "OPS/Nav/contents.xhtml", """
                        <html><body>
                        <nav epub:type="landmarks"><a href="../Text/other.xhtml">Hidden</a></nav>
                        <nav epub:type="toc"><ol><li><a href="../Text/A%20B%2B.xhtml">Start</a>
                          <ol><li><a href="../Text/A%20B+.xhtml#empty"><i>Chapter</i> &amp; title</a>
                            <li><a href="../Text/A%20B+.xhtml#bet%77een">Between</a>
                            <li><a href="../Text/A%20B+.xhtml#first">Heading</a></ol>
                        <li><a href="../Text/other.xhtml">Last</a>
                        <li><a href="../Text/other.xhtml#missing">Broken link</a>
                        </ol></nav></body></html>
                        """,
                "OPS/old.ncx", """
                        <ncx><navMap><navPoint><navLabel><text>Ignored old TOC</text></navLabel>
                        <content src='Text/other.xhtml'/></navPoint></navMap></ncx>
                        """);
        Book book = open(bytes, "anything.fb2.epub");
        eq("The Book", book.title);
        eq("First Author, Second Author", book.author);
        eq("en", book.lang);
        eq(List.of("Before more", "Chap ter", "ABC", "New", "Last"), texts(book));
        eq(List.of("1:0:Start", "2:1:Chapter & title", "2:1:Between", "2:1:Heading", "1:4:Last"), toc(book));
        styles(book.blocks.get(2), 0, 2, Block.BOLD, 2, 3, Block.BOLD | Block.ITALIC);
        meta(book, Books.meta(new ByteArrayInputStream(bytes), "book.fb2.epub"));
    }

    private static void ncx() throws IOException {
        byte[] bytes = zip("mimetype", "application/epub+zip",
                "book.opf", """
                        <package><metadata><dc:title>Книга</dc:title></metadata>
                        <manifest><item id='a' href='chap.xhtml'/><item id='n' href='TOC/map.ncx'/></manifest>
                        <spine toc='n'><itemref idref='a'/></spine></package>
                        """,
                "chap.xhtml", """
                        <html><body><h2>Вступление</h2><p>Начало</p>
                        <a id='привет'></a><p>Следующий</p></body></html>
                        """,
                "TOC/map.ncx", """
                        <ncx><navMap><navPoint><navLabel><text>Main</text></navLabel>
                        <content src='../chap.xhtml'/><navPoint><navLabel><text>Sub &ndash; chapter</text></navLabel>
                        <content src='../chap.xhtml#%D0%BF%D1%80%D0%B8%D0%B2%D0%B5%D1%82'/>
                        </navPoint></navPoint></navMap></ncx>
                        """);
        Book book = open(bytes, "misnamed.fb2");
        eq("Книга", book.title);
        eq("", book.author);
        eq("ru", book.lang);
        eq(List.of("Вступление", "Начало", "Следующий"), texts(book));
        eq(List.of("1:0:Main", "2:2:Sub – chapter"), toc(book));
        meta(book, Books.meta(new ByteArrayInputStream(bytes), "book.epub"));
    }

    private static void fallback() throws IOException {
        byte[] bytes = zip("META-INF/container.xml", "<container><rootfile full-path=book.opf /></container>",
                "book.opf", """
                        <package><metadata><dc:language>FR-fr</dc:language></metadata>
                        <manifest><item id=x href=part.xhtml /></manifest><spine><itemref idref=x /></spine>
                        </package>
                        """,
                "part.xhtml", "<html><h1>Premier</h1><blockquote>Bloc<br>suite</blockquote><h4>Autre</h4></html>");
        Book book = open(bytes, "book.epub");
        eq("fr", book.lang);
        eq(List.of("Premier", "Bloc", "suite", "Autre"), texts(book));
        eq(List.of("1:0:Premier", "4:3:Autre"), toc(book));
        eq(Block.CITE, book.blocks.get(2).kind);
    }
}
