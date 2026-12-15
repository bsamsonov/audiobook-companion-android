package com.bvs.audiobookcompanion;

import java.io.IOException;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class EpubBook {
    private static final String CONTAINER = "META-INF/container.xml";
    private static final Pattern SCHEME = Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*:");
    private static final Pattern LABEL_DECORATION = Pattern.compile("\\[[0-9]+\\]|[\\s\\p{Z}\\u0085]+");

    private EpubBook() {}

    static Book read(ZipFile zip, boolean meta) throws IOException {
        String opf = packagePath(zip);
        Package info = new Package(meta);
        parse(zip, opf, false, info);
        if (meta && !info.lang.isEmpty()) {
            return new Book(info.title, String.join(", ", info.authors), info.lang, List.of(), List.of());
        }

        List<Block> blocks = meta ? null : new ArrayList<>();
        Map<String, HtmlBook> chapters = new HashMap<>();
        boolean cyrillic = false;
        for (String id : info.spine) {
            Item item = info.manifest.get(id);
            if (item == null) continue;
            String path = path(opf, item.href);
            ZipEntry entry = path == null ? null : zip.getEntry(path);
            if (entry == null || entry.isDirectory()) continue;
            try (InputStream in = zip.getInputStream(entry)) {
                HtmlBook chapter = HtmlBook.chapter(in, blocks);
                cyrillic |= chapter.cyrillic;
                if (!meta) chapters.putIfAbsent(path, chapter);
                if (meta && cyrillic) break;
            }
        }
        String lang = Books.language(info.lang, cyrillic);
        if (meta) return new Book(info.title, String.join(", ", info.authors), lang, List.of(), List.of());

        List<TocEntry> toc = new ArrayList<>();
        if (info.nav != null) {
            String navPath = path(opf, info.nav.href);
            if (navPath != null && zip.getEntry(navPath) != null) {
                Nav nav = new Nav();
                parse(zip, navPath, true, nav);
                toc = resolve(navPath, nav.links, chapters);
            }
        }
        Item ncx = info.manifest.get(info.ncx);
        if (toc.isEmpty() && ncx != null) {
            String ncxPath = path(opf, ncx.href);
            if (ncxPath != null && zip.getEntry(ncxPath) != null) {
                Ncx reader = new Ncx();
                parse(zip, ncxPath, false, reader);
                toc = resolve(ncxPath, reader.links, chapters);
            }
        }
        // A full TOC supplies heading levels. A single link can be replaced by inferred chapters.
        if (toc.size() > 1) {
            promoteTocHeadings(blocks, toc);
            demoteNoteNumbers(blocks, toc);
        }
        List<TocEntry> inferred = Books.inferChapters(blocks, info.title);
        if (!inferred.isEmpty() && toc.size() <= 1) toc = inferred;
        else if (toc.size() == 1) promoteTocHeadings(blocks, toc);
        if (toc.isEmpty()) toc = Books.headings(blocks);
        return new Book(info.title, String.join(", ", info.authors), lang, blocks, toc);
    }

    private static final java.util.regex.Pattern NOTE_NUMBER = java.util.regex.Pattern.compile("\\[?\\d{1,4}\\]?\\.?");

    /** Footnote numbers styled as titles (FB2 converted to EPUB) must not start a new page each. */
    private static void demoteNoteNumbers(List<Block> blocks, List<TocEntry> toc) {
        java.util.Set<Integer> targets = new java.util.HashSet<>();
        for (TocEntry entry : toc) targets.add(entry.block);
        for (int i = 0; i < blocks.size(); i++) {
            Block block = blocks.get(i);
            if (block.kind == Block.HEADING && !targets.contains(i) && NOTE_NUMBER.matcher(block.text).matches()) {
                blocks.set(i, new Block(Block.SUBTITLE, 0, block.text, block.styles));
            }
        }
    }

    private static void promoteTocHeadings(List<Block> blocks, List<TocEntry> toc) {
        for (TocEntry entry : toc) {
            Block block = blocks.get(entry.block);
            if (block.kind != Block.PARAGRAPH) continue;
            String text = LABEL_DECORATION.matcher(block.text).replaceAll("");
            String label = LABEL_DECORATION.matcher(entry.title).replaceAll("");
            if (!text.isEmpty() && text.equalsIgnoreCase(label)) {
                blocks.set(entry.block, new Block(Block.HEADING, entry.level, block.text, block.styles));
            }
        }
    }

    private static String packagePath(ZipFile zip) throws IOException {
        if (zip.getEntry(CONTAINER) == null) {
            return zip.stream().filter(entry -> !entry.isDirectory()
                            && entry.getName().toLowerCase(Locale.ROOT).endsWith(".opf"))
                    .findFirst().orElseThrow(() -> new IOException("EPUB package is missing")).getName();
        }
        Container container = new Container();
        parse(zip, CONTAINER, false, container);
        if (container.opf == null) throw new IOException("EPUB rootfile is missing");
        return container.opf;
    }

    private static void parse(ZipFile zip, String path, boolean html, Markup.Sink sink) throws IOException {
        ZipEntry entry = zip.getEntry(path);
        if (entry == null || entry.isDirectory()) throw new IOException("Missing EPUB entry " + path);
        try (InputStream in = zip.getInputStream(entry)) {
            Markup.parse(Books.reader(in, html), html, sink);
        }
    }

    private static final class Container extends Markup.Sink {
        String opf;

        @Override
        boolean start(String name, String parent, Map<String, String> attrs) {
            String fullPath = Whitespace.strip(attrs.getOrDefault("full-path", ""));
            if (name.equals("rootfile") && !fullPath.isEmpty()) opf = path("", fullPath);
            return false;
        }

        @Override
        boolean done() { return opf != null; }
    }

    private record Item(String href) {}

    private static final class Package extends Markup.Sink {
        final Map<String, Item> manifest = new HashMap<>();
        final List<String> spine = new ArrayList<>();
        final List<String> authors = new ArrayList<>();
        final Markup.Text text = new Markup.Text();
        final boolean meta;
        Item nav;
        String title = "", lang = "", ncx = "", field = "";
        boolean metadataFinished;

        Package(boolean meta) { this.meta = meta; }

        @Override
        boolean start(String name, String parent, Map<String, String> attrs) {
            if ("metadata".equals(parent) && (name.equals("title") || name.equals("creator")
                    || name.equals("language"))) {
                field = name;
            } else if (name.equals("item") && "manifest".equals(parent)) {
                String id = attrs.get("id"), href = attrs.get("href");
                if (id != null && href != null) {
                    Item item = new Item(href);
                    manifest.put(id, item);
                    if (nav == null && hasWord(attrs.getOrDefault("properties", ""), "nav")) nav = item;
                }
            } else if (name.equals("spine")) {
                ncx = attrs.getOrDefault("toc", "");
            } else if (name.equals("itemref") && "spine".equals(parent)) {
                String id = attrs.get("idref");
                if (id != null) spine.add(id);
            }
            return false;
        }

        @Override
        void end(String name) {
            if (name.equals(field)) {
                String value = text.value();
                switch (name) {
                    case "title" -> {
                        if (title.isEmpty()) title = value;
                    }
                    case "creator" -> {
                        if (!value.isEmpty()) authors.add(value);
                    }
                    case "language" -> {
                        if (lang.isEmpty()) lang = Books.declaredLanguage(value);
                    }
                    default -> {}
                }
                field = "";
                text.clear();
            }
            if (name.equals("metadata")) metadataFinished = true;
        }

        @Override
        void text(String value) {
            if (!field.isEmpty()) text.append(value, 0);
        }

        @Override
        boolean done() { return meta && metadataFinished && !lang.isEmpty(); }
    }

    private static boolean hasWord(String value, String word) {
        for (String part : Whitespace.strip(value).split("\\s+")) {
            if (part.equals(word)) return true;
        }
        return false;
    }

    private static final class Link {
        final Markup.Text label = new Markup.Text();
        final int level;
        String href;

        Link(int level, String href) {
            this.level = level;
            this.href = href;
        }
    }

    private static final class Nav extends Markup.Sink {
        final List<Link> links = new ArrayList<>();
        int navDepth, level;
        boolean found;
        Link current;

        @Override
        boolean start(String name, String parent, Map<String, String> attrs) {
            if (name.equals("script") || name.equals("style")) return true;
            if (name.equals("nav")) {
                if (navDepth > 0 || hasWord(attrs.getOrDefault("epub:type", attrs.getOrDefault("type", "")), "toc")) {
                    navDepth++;
                    found = true;
                }
            } else if (navDepth > 0) {
                if (name.equals("ol")) level++;
                if (name.equals("a") && attrs.containsKey("href")) {
                    current = new Link(Math.max(1, level), attrs.get("href"));
                    links.add(current);
                }
            }
            return false;
        }

        @Override
        void end(String name) {
            if (navDepth == 0) return;
            switch (name) {
                case "a" -> current = null;
                case "ol" -> level--;
                case "nav" -> navDepth--;
                default -> {}
            }
        }

        @Override
        void text(String value) {
            if (current != null) current.label.append(value, 0);
        }

        @Override
        boolean done() { return found && navDepth == 0; }
    }

    private static final class Ncx extends Markup.Sink {
        final List<Link> links = new ArrayList<>();
        final ArrayDeque<Link> points = new ArrayDeque<>();
        boolean inMap, inLabel;

        @Override
        boolean start(String name, String parent, Map<String, String> attrs) {
            if (name.equals("navmap")) inMap = true;
            if (inMap && name.equals("navpoint")) {
                Link point = new Link(points.size() + 1, null);
                points.push(point);
                links.add(point);
            }
            if (!points.isEmpty() && name.equals("content")) points.peek().href = attrs.get("src");
            if (!points.isEmpty() && name.equals("text") && "navlabel".equals(parent)) inLabel = true;
            return false;
        }

        @Override
        void end(String name) {
            if (name.equals("text")) inLabel = false;
            if (inMap && name.equals("navpoint") && !points.isEmpty()) points.pop();
            if (name.equals("navmap")) inMap = false;
        }

        @Override
        void text(String value) {
            if (inLabel && !points.isEmpty()) points.peek().label.append(value, 0);
        }
    }

    private static List<TocEntry> resolve(String source, List<Link> links, Map<String, HtmlBook> chapters) {
        List<TocEntry> toc = new ArrayList<>();
        for (Link link : links) {
            if (link.href == null || link.label.isEmpty()) continue;
            HtmlBook chapter = chapters.get(path(source, link.href));
            if (chapter == null) continue;
            int hash = link.href.indexOf('#');
            String id = hash < 0 ? "" : decode(link.href.substring(hash + 1));
            Integer index = id.isEmpty() ? Integer.valueOf(chapter.firstBlock) : chapter.anchors.get(id);
            if (index != null && index < chapter.afterLastBlock)
                toc.add(new TocEntry(link.label.value(), link.level, index));
        }
        return toc;
    }

    private static String path(String base, String href) {
        int end = href.length();
        int hash = href.indexOf('#'), query = href.indexOf('?');
        if (hash >= 0) end = hash;
        if (query >= 0) end = Math.min(end, query);
        String reference = href.substring(0, end);
        if (reference.startsWith("//") || SCHEME.matcher(reference).find()) return null;
        if (reference.isEmpty()) return base;
        reference = decode(reference);
        if (!reference.startsWith("/")) reference = base.substring(0, base.lastIndexOf('/') + 1) + reference;
        ArrayDeque<String> parts = new ArrayDeque<>();
        for (String part : reference.split("/")) {
            if (part.equals("..")) {
                if (parts.isEmpty()) return null;
                parts.removeLast();
            } else if (!part.isEmpty() && !part.equals(".")) {
                parts.addLast(part);
            }
        }
        return String.join("/", parts);
    }

    private static String decode(String value) {
        if (value.indexOf('%') < 0) return value;
        try {
            return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8.name());
        } catch (IllegalArgumentException ignored) {
            return value;
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
