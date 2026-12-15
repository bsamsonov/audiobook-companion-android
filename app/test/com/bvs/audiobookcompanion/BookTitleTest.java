package com.bvs.audiobookcompanion;

final class BookTitleTest {
    public static void main(String[] args) {
        // As Smart AudioBook Player gives it: the folder twice
        String folder = "J. Doe - The Saga (A. Reader, B. Reader) - 2014-2019 (64kbps)";
        check("02 Second Book · J. Doe - The Saga - 2014-2019", BookTitle.of("02 Second Book", folder, folder));
        check("Chapter 5 · Second Book · J. Doe", BookTitle.of("Chapter 5", "Second Book", "J. Doe"));
        check("Second Book - 05", BookTitle.of("Second Book - 05", "second book", null));
        check("Chapter 3 - With a Little Help · It · S. King", BookTitle.of("Chapter 3 - With a Little Help", "It", "S. King"));
        check("It's a Wonderful Life · It", BookTitle.of("It's a Wonderful Life", "It", null));
        check("C# Basics · C++", BookTitle.of("C# Basics", "C++", "c++"));
        check("Second Book", BookTitle.of(null, "Second Book", ""));
        check("Book (Part 2)", BookTitle.of(" Book\t(Part 2)\n", null, "<unknown>"));
        check("(64kbps)", BookTitle.of("", "(64kbps)", null));
        check("", BookTitle.of(null, null, null));
        String cut = BookTitle.of("x".repeat(BookTitle.MAX - 2) + "😀 tail", null, null);
        check("x".repeat(BookTitle.MAX - 2) + "…", cut);
        check("y".repeat(BookTitle.MAX), BookTitle.of("y".repeat(BookTitle.MAX), null, null));
        System.out.println("BookTitleTest: ok");
    }

    private static void check(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError("expected <" + expected + ">, got <" + actual + ">");
    }
}
