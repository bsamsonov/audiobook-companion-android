package com.bvs.audiobookcompanion;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

final class Books {
    enum Format { FB2, FB2_ZIP, EPUB, HTML, TXT }

    private static final int PREFIX_SIZE = 4096;
    private static final String TAG_PREFIX = "<(?:[\\w.-]+:)?";
    private static final Pattern FB2 = Pattern.compile(TAG_PREFIX + "FictionBook(?=[\\s/>])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML = Pattern.compile(TAG_PREFIX + "html(?=[\\s/>])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern XML_ENCODING = Pattern.compile(
            "<\\?xml\\s+[^?>]*?\\bencoding\\s*=\\s*['\"]?([\\w.:-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_ENCODING = Pattern.compile(
            "<meta\\b[^>]*?\\bcharset\\s*=\\s*['\"]?([\\w.:-]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern COMMENT = Pattern.compile("<!--.*?(?:-->|\\z)", Pattern.DOTALL);
    private static final Pattern LANGUAGE = Pattern.compile("^[a-zA-Z]{2,8}(?=$|[-_])");
    private static final Pattern CHAPTER_LABEL = Pattern.compile(
            "L|(?:XL|X{0,3})(?:IX|IV|V?I{0,3})|[0-9]{1,3}"
                    + "|(?:Chapter|Part|Глава|Часть) (?:[0-9]+|\\p{L}[\\p{L}\\p{M}]*)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private Books() {}

    static boolean supported(String fileName) {
        if (fileName == null) return false;
        String name = fileName.toLowerCase(Locale.ROOT);
        return name.endsWith(".fb2") || name.endsWith(".zip") || name.endsWith(".epub")
                || name.endsWith(".txt") || name.endsWith(".htm") || name.endsWith(".html");
    }

    // The caller retains ownership of streams passed to open and meta.
    static Book open(InputStream in, String fileName) throws IOException {
        return read(in, fileName, null, false);
    }

    static Book open(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return read(in, file.getName(), file, false);
        }
    }

    static Book meta(InputStream in, String fileName) throws IOException {
        return read(in, fileName, null, true);
    }

    private static Book read(InputStream in, String fileName, File file, boolean meta) throws IOException {
        BufferedInputStream buffered = buffered(in);
        byte[] prefix = prefix(buffered);
        if (isZip(prefix)) {
            if (file != null) return readZip(file, meta);
            // ZipFile provides random access without inflating unrelated resources.
            File temp = File.createTempFile("reader-book-", ".zip");
            try {
                Files.copy(buffered, temp.toPath(), StandardCopyOption.REPLACE_EXISTING);
                return readZip(temp, meta);
            } finally {
                Files.deleteIfExists(temp.toPath());
            }
        }
        return switch (plainFormat(prefix)) {
            case FB2 -> Fb2Book.read(reader(buffered, prefix, false), meta);
            case HTML -> HtmlBook.read(reader(buffered, prefix, true), meta);
            default -> TxtBook.read(buffered, fileName, meta);
        };
    }

    private static Book readZip(File file, boolean meta) throws IOException {
        try (ZipFile zip = openZip(file)) {
            if (zipFormat(zip) == Format.EPUB) return EpubBook.read(zip, meta);
            for (Enumeration<? extends ZipEntry> entries = zip.entries(); entries.hasMoreElements();) {
                ZipEntry entry = entries.nextElement();
                if (!entry.isDirectory() && entry.getName().toLowerCase(Locale.ROOT).endsWith(".fb2")) {
                    try (InputStream in = zip.getInputStream(entry)) {
                        return Fb2Book.read(reader(in, false), meta);
                    }
                }
            }
            throw new IOException("ZIP does not contain an FB2 book");
        }
    }

    static Format format(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            byte[] prefix = readPrefix(in, PREFIX_SIZE);
            if (!isZip(prefix)) return plainFormat(prefix);
        }
        try (ZipFile zip = openZip(file)) {
            return zipFormat(zip);
        }
    }

    private static ZipFile openZip(File file) throws IOException {
        try {
            return new ZipFile(file);
        } catch (ZipException | IllegalArgumentException first) {
            try {
                return new ZipFile(file, Charset.forName("CP866"));
            } catch (IOException | IllegalArgumentException retry) {
                retry.addSuppressed(first);
                throw retry;
            }
        }
    }

    private static Format zipFormat(ZipFile zip) throws IOException {
        if (zip.getEntry("META-INF/container.xml") != null) return Format.EPUB;
        ZipEntry mime = zip.getEntry("mimetype");
        if (mime != null) {
            try (InputStream in = zip.getInputStream(mime)) {
                String type = Whitespace.strip(new String(readPrefix(in, 64), StandardCharsets.US_ASCII));
                if (type.equals("application/epub+zip")) return Format.EPUB;
            }
        }
        return Format.FB2_ZIP;
    }

    private static boolean isZip(byte[] prefix) {
        return prefix.length >= 4 && prefix[0] == 'P' && prefix[1] == 'K'
                && ((prefix[2] == 3 && prefix[3] == 4) || (prefix[2] == 5 && prefix[3] == 6));
    }

    private static Format plainFormat(byte[] prefix) {
        Encoding encoding = unicodePrefix(prefix);
        String start = new String(prefix, encoding.bom, prefix.length - encoding.bom, encoding.charset);
        if (FB2.matcher(start).find()) return Format.FB2;
        if (HTML.matcher(start).find()) return Format.HTML;
        return Format.TXT;
    }

    static Reader reader(InputStream in, boolean html) throws IOException {
        BufferedInputStream buffered = buffered(in);
        return reader(buffered, prefix(buffered), html);
    }

    private static Reader reader(InputStream in, byte[] prefix, boolean html) throws IOException {
        Encoding encoding = unicodePrefix(prefix);
        Charset charset = encoding.charset;
        if (encoding.bom > 0) {
            new DataInputStream(in).readFully(new byte[encoding.bom]);
        } else if (charset.equals(StandardCharsets.UTF_8)) {
            String start = COMMENT.matcher(new String(prefix, StandardCharsets.ISO_8859_1)).replaceAll(" ");
            Matcher declaration = XML_ENCODING.matcher(start);
            if (declaration.find()) {
                charset = charset(declaration.group(1));
            } else if (html) {
                Matcher meta = HTML_ENCODING.matcher(start);
                if (meta.find()) charset = charset(meta.group(1));
            }
        }
        return new InputStreamReader(in, charset);
    }

    private static Charset charset(String name) throws IOException {
        try {
            return Charset.forName(name);
        } catch (IllegalArgumentException error) {
            throw new IOException("Unsupported book encoding " + name, error);
        }
    }

    private static BufferedInputStream buffered(InputStream in) {
        return in instanceof BufferedInputStream buffered ? buffered : new BufferedInputStream(in, 16384);
    }

    private static byte[] prefix(BufferedInputStream in) throws IOException {
        in.mark(PREFIX_SIZE);
        byte[] prefix = readPrefix(in, PREFIX_SIZE);
        in.reset();
        return prefix;
    }

    private static byte[] readPrefix(InputStream in, int limit) throws IOException {
        byte[] bytes = new byte[limit];
        int length = 0;
        while (length < limit) {
            int count = in.read(bytes, length, limit - length);
            if (count == -1) return Arrays.copyOf(bytes, length);
            length += count;
        }
        return bytes;
    }

    private record Encoding(Charset charset, int bom) {}

    private static Encoding unicodePrefix(byte[] prefix) {
        if (starts(prefix, 0x00, 0x00, 0xfe, 0xff)) return new Encoding(Charset.forName("UTF-32BE"), 4);
        if (starts(prefix, 0xff, 0xfe, 0x00, 0x00)) return new Encoding(Charset.forName("UTF-32LE"), 4);
        if (starts(prefix, 0xef, 0xbb, 0xbf)) return new Encoding(StandardCharsets.UTF_8, 3);
        if (starts(prefix, 0xfe, 0xff)) return new Encoding(StandardCharsets.UTF_16BE, 2);
        if (starts(prefix, 0xff, 0xfe)) return new Encoding(StandardCharsets.UTF_16LE, 2);
        if (starts(prefix, 0x00, 0x3c, 0x00)) return new Encoding(StandardCharsets.UTF_16BE, 0);
        if (starts(prefix, 0x3c, 0x00) && prefix.length > 2 && prefix[2] != 0)
            return new Encoding(StandardCharsets.UTF_16LE, 0);
        return new Encoding(StandardCharsets.UTF_8, 0);
    }

    private static boolean starts(byte[] prefix, int... bytes) {
        if (prefix.length < bytes.length) return false;
        for (int i = 0; i < bytes.length; i++) {
            if ((prefix[i] & 255) != bytes[i]) return false;
        }
        return true;
    }

    static String declaredLanguage(String value) {
        Matcher matcher = LANGUAGE.matcher(Whitespace.strip(value));
        return matcher.find() ? matcher.group().toLowerCase(Locale.ROOT) : "";
    }

    static String language(String declared, boolean cyrillic) {
        String lang = declaredLanguage(declared);
        return lang.isEmpty() ? (cyrillic ? "ru" : "en") : lang;
    }

    static boolean hasCyrillic(String text) {
        for (int at = 0; at < text.length();) {
            int cp = text.codePointAt(at);
            if (Character.isLetter(cp) && Character.UnicodeScript.of(cp) == Character.UnicodeScript.CYRILLIC)
                return true;
            at += Character.charCount(cp);
        }
        return false;
    }

    static List<TocEntry> headings(List<Block> blocks) {
        List<TocEntry> toc = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            if (block.kind == Block.HEADING) toc.add(new TocEntry(block.text, block.level, i));
        }
        return toc;
    }

    static List<TocEntry> inferChapters(List<Block> blocks, String title) {
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            if (block.kind == Block.HEADING && (i != 0 || !block.text.equalsIgnoreCase(title))) {
                return List.of();
            }
        }
        List<TocEntry> toc = new ArrayList<>();
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            if (block.kind == Block.PARAGRAPH && !block.text.isEmpty() && block.text.length() <= 40
                    && CHAPTER_LABEL.matcher(block.text).matches()) {
                blocks.set(i, new Block(Block.HEADING, 1, block.text, block.styles));
                toc.add(new TocEntry(block.text, 1, i));
            }
        }
        return toc;
    }
}
