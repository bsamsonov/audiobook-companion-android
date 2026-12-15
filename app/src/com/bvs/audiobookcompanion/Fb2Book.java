package com.bvs.audiobookcompanion;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class Fb2Book extends Markup.Sink {
    private final boolean meta;
    private final List<Block> blocks = new ArrayList<>();
    private final List<TocEntry> toc = new ArrayList<>();
    private final List<String> authors = new ArrayList<>();
    private final ArrayDeque<Integer> containers = new ArrayDeque<>();
    private final Markup.Text paragraph = new Markup.Text();
    private final Markup.Text fieldText = new Markup.Text();
    private String title = "", lang = "", field = "";
    private String first = "", middle = "", last = "";
    private boolean inTitleInfo, inAuthor, inBody, inTitle, inSectionTitle, inCell, cyrillic;
    private int depth, kind, level, bold, italic, ignored;

    private Fb2Book(boolean meta) {
        this.meta = meta;
        containers.push(Block.PARAGRAPH);
    }

    static Book read(Reader in, boolean meta) throws IOException {
        Fb2Book book = new Fb2Book(meta);
        Markup.parse(in, false, book);
        book.flush();
        return new Book(book.title, String.join(", ", book.authors),
                Books.language(book.lang, book.cyrillic), book.blocks, book.toc);
    }

    @Override
    boolean start(String name, String parent, Map<String, String> attrs) {
        if (name.equals("binary")) return true;
        if (ignored > 0) {
            ignored++;
            return false;
        }
        if (name.equals("body")) {
            String bodyName = Whitespace.strip(attrs.getOrDefault("name", ""));
            if (bodyName.equalsIgnoreCase("notes") || bodyName.equalsIgnoreCase("comments")) ignored = 1;
            else inBody = true;
            return false;
        }
        if (!inBody) {
            startField(name, parent);
            return false;
        }
        switch (name) {
            case "strong" -> bold++;
            case "emphasis" -> italic++;
            case "section" -> {
                flush();
                depth++;
            }
            case "title" -> {
                startBlock(Block.HEADING, Math.max(1, depth));
                inTitle = true;
                inSectionTitle = "section".equals(parent);
            }
            case "p" -> {
                if (inTitle || inCell) paragraph.append(" ", 0);
                else startBlock(containers.peek(), 0);
            }
            case "subtitle" -> startBlock(Block.SUBTITLE, 0);
            case "v" -> startBlock(Block.POEM, 0);
            case "text-author" -> startBlock(containers.peek(), 0);
            case "td", "th" -> {
                startBlock(Block.PARAGRAPH, 0);
                inCell = true;
            }
            case "table" -> startContainer(Block.PARAGRAPH);
            case "poem", "stanza" -> startContainer(Block.POEM);
            case "epigraph" -> startContainer(Block.EPIGRAPH);
            case "cite" -> startContainer(Block.CITE);
            case "empty-line" -> {
                if (inTitle || inCell) paragraph.append(" ", 0);
                else {
                    flush();
                    if (!meta && (blocks.isEmpty() || blocks.get(blocks.size() - 1).kind != Block.EMPTY))
                        blocks.add(new Block(Block.EMPTY, 0, "", new int[0]));
                }
            }
            default -> {}
        }
        return false;
    }

    private void startField(String name, String parent) {
        if (name.equals("title-info") && "description".equals(parent)) inTitleInfo = true;
        if (!inTitleInfo) return;
        if ("title-info".equals(parent)) {
            if (name.equals("author")) {
                inAuthor = true;
                first = middle = last = "";
            } else if (name.equals("book-title") || name.equals("lang")) {
                field = name;
            }
        } else if (inAuthor && "author".equals(parent)
                && (name.equals("first-name") || name.equals("middle-name") || name.equals("last-name"))) {
            field = name;
        }
    }

    @Override
    void end(String name) {
        if (ignored > 0) {
            ignored--;
            return;
        }
        if (!inBody) {
            endField(name);
            return;
        }
        switch (name) {
            case "strong" -> bold--;
            case "emphasis" -> italic--;
            case "section" -> {
                flush();
                depth--;
            }
            case "title" -> {
                flush();
                inTitle = false;
                inSectionTitle = false;
                resetKind();
            }
            case "p" -> {
                if (inTitle || inCell) paragraph.append(" ", 0);
                else endBlock();
            }
            case "subtitle", "v", "text-author" -> endBlock();
            case "td", "th" -> {
                endBlock();
                inCell = false;
            }
            case "table", "poem", "stanza", "epigraph", "cite" -> {
                flush();
                containers.pop();
                resetKind();
            }
            case "body" -> {
                flush();
                inBody = false;
            }
            default -> {}
        }
    }

    private void endField(String name) {
        if (name.equals(field)) {
            String value = fieldText.value();
            switch (name) {
                case "book-title" -> title = value;
                case "lang" -> lang = Books.declaredLanguage(value);
                case "first-name" -> first = value;
                case "middle-name" -> middle = value;
                case "last-name" -> last = value;
                default -> {}
            }
            field = "";
            fieldText.clear();
        }
        if (name.equals("author") && inAuthor) {
            List<String> authorParts = new ArrayList<>(3);
            if (!first.isEmpty()) authorParts.add(first);
            if (!middle.isEmpty()) authorParts.add(middle);
            if (!last.isEmpty()) authorParts.add(last);
            if (!authorParts.isEmpty()) authors.add(String.join(" ", authorParts));
            inAuthor = false;
        }
        if (name.equals("title-info")) inTitleInfo = false;
    }

    @Override
    void text(String value) {
        if (ignored > 0) return;
        if (inBody) {
            if (lang.isEmpty() && !cyrillic) cyrillic = Books.hasCyrillic(value);
            if (!meta) paragraph.append(value, (bold > 0 ? Block.BOLD : 0) | (italic > 0 ? Block.ITALIC : 0));
        } else if (!field.isEmpty()) {
            fieldText.append(value, 0);
        }
    }

    @Override
    boolean done() {
        return meta && !inTitleInfo && (!lang.isEmpty() || cyrillic);
    }

    private void startContainer(int kind) {
        flush();
        containers.push(kind);
        resetKind();
    }

    private void startBlock(int kind, int level) {
        flush();
        this.kind = kind;
        this.level = level;
    }

    private void endBlock() {
        flush();
        resetKind();
    }

    private void resetKind() {
        kind = containers.peek();
        level = 0;
    }

    private void flush() {
        if (paragraph.isEmpty()) return;
        Block block = paragraph.block(kind, level);
        if (kind == Block.HEADING && inSectionTitle) toc.add(new TocEntry(block.text, level, blocks.size()));
        blocks.add(block);
    }
}
