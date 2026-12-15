package com.bvs.audiobookcompanion;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class TxtBook {
    private TxtBook() {}

    static Book read(InputStream in, String fileName, boolean meta) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) bytes.write(buffer, 0, count);
        String text = decode(bytes.toByteArray()).replace("&nbsp;", "\u00a0");
        String name = fileName == null ? "" : fileName;
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1);
        int extension = name.lastIndexOf('.');
        String title = extension > 0 ? name.substring(0, extension) : name;
        String lang = Books.language("", Books.hasCyrillic(text));
        if (meta) return new Book(title, "", lang, List.of(), List.of());

        List<Block> blocks = new ArrayList<>();
        Markup.Text paragraph = new Markup.Text();
        String[] lines = text.split("\\R", -1);
        boolean join = hasParagraphBreak(lines);
        for (String line : lines) {
            if (blank(line)) {
                if (!paragraph.isEmpty()) blocks.add(paragraph.block(Block.PARAGRAPH, 0));
                continue;
            }
            paragraph.append(" ", 0);
            paragraph.append(line, 0);
            if (!join && !paragraph.isEmpty()) blocks.add(paragraph.block(Block.PARAGRAPH, 0));
        }
        if (!paragraph.isEmpty()) blocks.add(paragraph.block(Block.PARAGRAPH, 0));
        return new Book(title, "", lang, blocks, Books.inferChapters(blocks, title));
    }

    private static boolean hasParagraphBreak(String[] lines) {
        boolean sawText = false, sawBlank = false;
        for (String line : lines) {
            if (blank(line)) {
                sawBlank = sawText;
            } else {
                if (sawBlank) return true;
                sawText = true;
            }
        }
        return false;
    }

    private static boolean blank(String line) {
        for (int i = 0; i < line.length(); i++) {
            if (!Markup.isSpace(line.charAt(i)) && line.charAt(i) != '\u00ad') return false;
        }
        return true;
    }

    private static String decode(byte[] bytes) {
        int bom = bytes.length >= 3 && bytes[0] == (byte) 0xef && bytes[1] == (byte) 0xbb
                && bytes[2] == (byte) 0xbf ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, bom, bytes.length - bom))
                    .toString();
        } catch (CharacterCodingException invalidUtf8) {
            return new String(bytes, bom, bytes.length - bom, Charset.forName("windows-1251"));
        }
    }
}
