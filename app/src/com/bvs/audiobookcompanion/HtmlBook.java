package com.bvs.audiobookcompanion;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class HtmlBook extends Markup.Sink {
    private static final Set<String> BLOCKS = Set.of("address", "article", "aside", "blockquote",
            "div", "dl", "dt", "dd", "figure", "figcaption", "footer", "header", "li", "main",
            "nav", "ol", "p", "pre", "section", "table", "td", "th", "tr", "ul");
    private static final Pattern TITLE_CLASS = Pattern.compile("(?:^|\\s)title([0-9]*)(?=\\s|$)");

    final Map<String, Integer> anchors = new HashMap<>();
    final int firstBlock;
    int afterLastBlock;
    boolean cyrillic;
    private String lang = "";
    private final List<Block> blocks;
    private final boolean standalone;
    private final Markup.Text title = new Markup.Text();
    private final Markup.Text paragraph = new Markup.Text();
    private record Kind(int type, int level) {}
    private static final Kind PARAGRAPH = new Kind(Block.PARAGRAPH, 0);
    private static final Kind CITE = new Kind(Block.CITE, 0);
    private final ArrayDeque<Kind> kinds = new ArrayDeque<>();
    private int bold, italic;
    private boolean inHead, inTitle, bodyStarted;

    private HtmlBook(List<Block> blocks, boolean standalone) {
        this.blocks = blocks;
        this.standalone = standalone;
        firstBlock = blocks == null ? 0 : blocks.size();
        kinds.push(PARAGRAPH);
    }

    static Book read(Reader in, boolean meta) throws IOException {
        List<Block> blocks = meta ? null : new ArrayList<>();
        HtmlBook html = parse(in, blocks, true);
        String title = html.title.value(), lang = Books.language(html.lang, html.cyrillic);
        if (meta) return new Book(title, "", lang, List.of(), List.of());
        List<TocEntry> toc = Books.inferChapters(blocks, title);
        return new Book(title, "", lang, blocks, toc.isEmpty() ? Books.headings(blocks) : toc);
    }

    static HtmlBook chapter(InputStream in, List<Block> blocks) throws IOException {
        return parse(Books.reader(in, true), blocks, false);
    }

    private static HtmlBook parse(Reader in, List<Block> blocks, boolean standalone) throws IOException {
        HtmlBook html = new HtmlBook(blocks, standalone);
        Markup.parse(in, true, html);
        html.flush();
        html.afterLastBlock = blocks == null ? 0 : blocks.size();
        return html;
    }

    @Override
    boolean start(String name, String parent, Map<String, String> attrs) {
        if (name.equals("script") || name.equals("style")) return true;
        if (name.equals("svg")) {
            if (!inHead && !inTitle) anchor(name, attrs);
            return false;
        }
        if (name.equals("head")) {
            inHead = true;
        } else if (name.equals("title") && !bodyStarted) {
            inTitle = true;
        } else if (standalone && name.equals("html")) {
            lang = Books.declaredLanguage(attrs.getOrDefault("lang", ""));
        } else if (standalone && inHead && name.equals("meta") && lang.isEmpty()
                && attrs.getOrDefault("http-equiv", "").equalsIgnoreCase("content-language")) {
            lang = Books.declaredLanguage(attrs.getOrDefault("content", ""));
        }
        if (inHead || inTitle) return false;

        if (name.equals("body")) {
            bodyStarted = true;
            flush();
        } else if (isBlock(name)) {
            bodyStarted = true;
            Kind kind = kinds.peek();
            if (kind.type == Block.HEADING) {
                paragraph.append(" ", 0);
            } else {
                flush();
                int level = headingLevel(name, attrs);
                if (level > 0) kind = new Kind(Block.HEADING, level);
                else if (name.equals("blockquote")) kind = CITE;
            }
            kinds.push(kind);
        } else if (name.equals("br") || name.equals("hr")) {
            if (kinds.peek().type == Block.HEADING) paragraph.append(" ", 0);
            else flush();
        }
        anchor(name, attrs);
        if (name.equals("b") || name.equals("strong")) bold++;
        if (name.equals("i") || name.equals("em")) italic++;
        return false;
    }

    @Override
    void end(String name) {
        if (name.equals("head")) {
            inHead = false;
            return;
        }
        if (name.equals("title")) {
            inTitle = false;
            return;
        }
        if (inHead || inTitle) return;
        switch (name) {
            case "b", "strong" -> bold--;
            case "i", "em" -> italic--;
            case "body" -> flush();
            default -> {
                if (isBlock(name)) {
                    Kind kind = kinds.pop();
                    if (kind.type == Block.HEADING && kind == kinds.peek()) paragraph.append(" ", 0);
                    else flush(kind);
                }
            }
        }
    }

    @Override
    void text(String value) {
        if (inTitle) {
            if (standalone) title.append(value, 0);
        } else if (!inHead) {
            if (lang.isEmpty() && !cyrillic) cyrillic = Books.hasCyrillic(value);
            if (blocks != null) {
                paragraph.append(value, (bold > 0 ? Block.BOLD : 0) | (italic > 0 ? Block.ITALIC : 0));
            }
        }
    }

    @Override
    boolean done() {
        return blocks == null && (standalone ? bodyStarted && (!lang.isEmpty() || cyrillic) : cyrillic);
    }

    private static boolean heading(String name) {
        return name.length() == 2 && name.charAt(0) == 'h' && name.charAt(1) >= '1' && name.charAt(1) <= '6';
    }

    private static int headingLevel(String name, Map<String, String> attrs) {
        if (heading(name)) return name.charAt(1) - '0';
        if (!name.equals("div")) return 0;
        Matcher title = TITLE_CLASS.matcher(attrs.getOrDefault("class", ""));
        if (!title.find()) return 0;
        String level = title.group(1);
        try {
            return level.isEmpty() ? 1 : Integer.parseInt(level);
        } catch (NumberFormatException invalidLevel) {
            return 0;
        }
    }

    private static boolean isBlock(String name) {
        return BLOCKS.contains(name) || heading(name);
    }

    private void anchor(String name, Map<String, String> attrs) {
        if (standalone || blocks == null) return;
        String id = attrs.getOrDefault("id", "");
        if (id.isEmpty() && name.equals("a")) id = attrs.getOrDefault("name", "");
        if (!id.isEmpty()) {
            int offset = paragraph.isEmpty() || kinds.peek().type == Block.HEADING ? 0 : 1;
            anchors.putIfAbsent(id, blocks.size() + offset);
        }
    }

    private void flush() {
        flush(kinds.peek());
    }

    private void flush(Kind kind) {
        if (paragraph.isEmpty()) return;
        blocks.add(paragraph.block(kind.type, kind.level));
    }
}
