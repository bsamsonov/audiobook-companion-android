package com.bvs.audiobookcompanion;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class BooksTest {
    private static final String FB2 = """
            <?xml version='1.0' encoding=windows-1251?>
            <fb:FictionBook xmlns:fb="test" xmlns:l="links">
              <description>
                <title-info>
                  <book-title>Тихий &amp; громкий</book-title>
                  <author><last-name>Иванов</last-name><first-name>Иван</first-name>
                      <middle-name>И.</middle-name></author>
                  <author><last-name>Петрова</last-name><first-name>Анна</first-name></author>
                  <annotation><p>Аннотация вне книги</p></annotation><lang>RU-ru</lang>
                  <translator><first-name>Не автор</first-name></translator>
                </title-info>
                <document-info><author><first-name>Редактор</first-name></author></document-info>
              </description>
              <body><title><p>Книга</p></title><section><title><p>Часть</p><p>первая</p></title>
                <p> До&nbsp;<strong>жи<emphasis>р</emphasis>но</strong>  <a l:href='#n' type=note>[1]</a>  &shy;после.</p>
                <empty-line/><empty-line/><p>&nbsp; &shy;</p><empty-line />
                <epigraph><p>Начало</p><text-author>Автор</text-author></epigraph>
                <cite><p>Цитата</p><text-author>Другой</text-author></cite>
                <poem><stanza><v>Строка</v><v><emphasis>Вторая</emphasis></v></stanza>
                    <text-author>Поэт</text-author></poem>
                <section><title><p>Глава</p></title><subtitle>Подзаголовок</subtitle>
                  <table><tr><td><p>Раз</p><p>и ещё</p></td><td><strong>Два</strong></td></tr></table>
                  <image l:href="#img"/>
                </section>
              </section></body>
              <body name=notes><section id=n><p><![CDATA[</body>]]>NO NOTES</p></section></body>
              <body name='comments'><p>NO COMMENTS</p></body>
              <body name='appendix'><p>Конец</p></body>
              <binary id='img'>BASE64<not-markup></binary>
            </fb:FictionBook>
            """;

    public static void main(String[] args) {
        try {
            fb2();
            txt();
            html();
            positions();
            System.out.println("BooksTest: ok");
        } catch (Exception | AssertionError error) {
            error.printStackTrace();
            System.exit(1);
        }
    }

    private static void fb2() throws IOException {
        byte[] encoded = FB2.getBytes(Charset.forName("windows-1251"));
        Book book = open(encoded, "actually.txt");
        eq("Тихий & громкий", book.title);
        eq("Иван И. Иванов, Анна Петрова", book.author);
        eq("ru", book.lang);
        eq(List.of("Книга", "Часть первая", "До жирно [1] после.", "", "Начало", "Автор",
                "Цитата", "Другой", "Строка", "Вторая", "Поэт", "Глава", "Подзаголовок",
                "Раз и ещё", "Два", "Конец"), texts(book));
        eq(List.of(Block.HEADING, Block.HEADING, Block.PARAGRAPH, Block.EMPTY, Block.EPIGRAPH,
                Block.EPIGRAPH, Block.CITE, Block.CITE, Block.POEM, Block.POEM, Block.POEM,
                Block.HEADING, Block.SUBTITLE, Block.PARAGRAPH, Block.PARAGRAPH, Block.PARAGRAPH),
                book.blocks.stream().map(block -> block.kind).toList());
        eq(1, book.blocks.get(0).level);
        eq(0, book.blocks.get(2).level);
        eq(2, book.blocks.get(11).level);
        styles(book.blocks.get(2), 3, 5, Block.BOLD, 5, 6, Block.BOLD | Block.ITALIC, 6, 8, Block.BOLD);
        styles(book.blocks.get(9), 0, 6, Block.ITALIC);
        styles(book.blocks.get(14), 0, 3, Block.BOLD);
        eq(List.of("1:1:Часть первая", "2:11:Глава"), toc(book));

        byte[] archive = zip("readme.txt", "ignore", "deep/BOOK.FB2",
                FB2.replace("windows-1251", "UTF-8"), "another.fb2", "<FictionBook/>");
        Book zipped = open(archive, "archive.fb2.zip");
        eq(texts(book), texts(zipped));
        eq(toc(book), toc(zipped));
        meta(zipped, Books.meta(new ByteArrayInputStream(archive), "book.zip"));

        byte[] utf16 = ("\uFEFF<FictionBook><body><p>Текст</p></body></FictionBook>")
                .getBytes(StandardCharsets.UTF_16LE);
        Book guessed = open(utf16, "book.fb2");
        eq(List.of("Текст"), texts(guessed));
        eq("ru", guessed.lang);
        meta(guessed, Books.meta(new ByteArrayInputStream(utf16), "book.fb2"));

        byte[] longFb2 = ("<FictionBook><description><title-info><lang>en</lang></title-info>"
                + "</description><body><p>" + "a".repeat(100_000) + "</p></body></FictionBook>")
                .getBytes(StandardCharsets.UTF_8);
        ByteArrayInputStream guard = new ByteArrayInputStream(longFb2) {
            @Override
            public synchronized int read(byte[] bytes, int off, int len) {
                if (pos >= 32_768) throw new AssertionError("FB2 metadata consumed the body");
                return super.read(bytes, off, len);
            }
        };
        eq("en", Books.meta(guard, "book.fb2").lang);
    }

    private static void txt() throws IOException {
        for (String name : List.of("x.FB2", "x.Fb2.ZiP", "x.ZIP", "x.EPUB", "x.TXT", "x.HTM", "x.HTML"))
            eq(true, Books.supported(name));
        eq(false, Books.supported("a.bin"));
        eq(false, Books.supported(null));
        Book txt = open("plain&nbsp;text\r\nnext\r\n".getBytes(StandardCharsets.UTF_8), "folder/read.txt");
        eq(List.of("plain text", "next"), texts(txt));
        eq("read", txt.title);
        eq("en", txt.lang);
        eq(List.of(), txt.toc);
        byte[] encoded = "\nПервая строка\n  вторая\u00a0строка\n\n\nДру\u00adгой абзац\n"
                .getBytes(Charset.forName("windows-1251"));
        Book russian = open(encoded, "Книга.TXT");
        eq("ru", russian.lang);
        eq("Книга", russian.title);
        eq(List.of("Первая строка вторая строка", "Другой абзац"), texts(russian));
        meta(russian, Books.meta(new ByteArrayInputStream(encoded), "Книга.TXT"));
        Book bom = open("\uFEFFЯ\nБ".getBytes(StandardCharsets.UTF_8), "x.txt");
        eq(List.of("Я", "Б"), texts(bom));
    }

    private static void html() throws IOException {
        String input = """
                <?ignore something?>
                <!DOCTYPE html [ <!ENTITY dummy "dummy > value"> ]>
                <HTML XML:lang='EN-gb'><head><title> A&nbsp; title &copy; </title>
                <style>.a { content: '<p>bad'; }</style></head>
                <body><!-- <p>comment</p> --><h2 ID=first>Introduction</h2>
                <div>lead<p><b>A<b>B</b><i>&#x1F600;</i> C</b><br>Next<p>New
                <blockquote>Quote<br><p><em>Inside</em></p></blockquote>
                <ul><li>One<li>Two</ul>
                <p>Entities &mdash;&ndash;&hellip; &laquo;&raquo; &ldquo;&rdquo;&lsquo;&rsquo;
                 &lt;&gt;&apos;&quot; &#169; &unknown; <![CDATA[<hi> &amp; x]]]> < 5</p>
                <script>if (x < y) document.write('<p>script</p>');</script>
                <svg><svg><text>hide</text></svg><text>hide too</text></svg><img src=test.png>
                <p>Unclosed <em>tail
                """;
        byte[] bytes = ("\uFEFF" + input).getBytes(StandardCharsets.UTF_8);
        Book html = open(bytes, "not-html.fb2");
        eq("A title ©", html.title);
        eq("en", html.lang);
        eq(List.of("Introduction", "lead", "AB😀 C", "Next", "New", "Quote", "Inside", "One", "Two",
                "Entities —–… «» “”‘’ <>'\" © &unknown; <hi> &amp; x] < 5", "Unclosed tail"), texts(html));
        eq(List.of("2:0:Introduction"), toc(html));
        eq(Block.CITE, html.blocks.get(5).kind);
        eq(Block.CITE, html.blocks.get(6).kind);
        styles(html.blocks.get(2), 0, 2, Block.BOLD, 2, 4, Block.BOLD | Block.ITALIC, 4, 6, Block.BOLD);
        styles(html.blocks.get(10), 9, 13, Block.ITALIC);
        meta(html, Books.meta(new ByteArrayInputStream(bytes), "test.html"));

        byte[] encoded = "<html><head><meta charset=windows-1251><title>Тест</title></head><p>Да</p>"
                .getBytes(Charset.forName("windows-1251"));
        Book other = open(encoded, "test.htm");
        eq("Тест", other.title);
        eq("ru", other.lang);
        eq(List.of("Да"), texts(other));
        meta(other, Books.meta(new ByteArrayInputStream(encoded), "test.htm"));
    }

    private static void positions() {
        Position a = new Position(1, 2), same = new Position(1, 2);
        eq(true, a.equals(same));
        eq(a.hashCode(), same.hashCode());
        eq(0, a.compareTo(same));
        eq(true, a.compareTo(new Position(1, 3)) < 0);
        eq(true, a.compareTo(new Position(0, 100)) > 0);
        eq("1:2", a.toString());
    }

    static void styles(Block block, int... expected) {
        eq(Arrays.toString(expected), Arrays.toString(block.styles));
    }

    static Book open(byte[] bytes, String name) throws IOException {
        return Books.open(new ByteArrayInputStream(bytes), name);
    }

    static byte[] zip(String... entries) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (int i = 0; i < entries.length; i += 2) {
                zip.putNextEntry(new ZipEntry(entries[i]));
                zip.write(entries[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    static void eq(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) throw new AssertionError("expected <" + expected + ">, got <" + actual + ">");
    }

    static List<String> texts(Book book) {
        return book.blocks.stream().map(block -> block.text).toList();
    }

    static List<String> toc(Book book) {
        return book.toc.stream().map(entry -> entry.level + ":" + entry.block + ":" + entry.title).toList();
    }

    static void meta(Book expected, Book meta) {
        eq(expected.title, meta.title);
        eq(expected.author, meta.author);
        eq(expected.lang, meta.lang);
        eq(List.of(), meta.blocks);
        eq(List.of(), meta.toc);
    }
}
