package com.bvs.audiobookcompanion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;

public final class FeedStoreTest {
    public static void main(String[] args) throws Exception {
        if (args.length != 0) {
            FeedStore store = new FeedStore(Path.of(args[0]).toFile());
            store.append(1, 2, "run", "book", "Before process exit");
            Runtime.getRuntime().halt(0);
        }

        Path dir = Files.createTempDirectory("feed-store-test");
        try {
            roundTrip(dir.resolve("nested/feed.tsv"));
            mixedLanguages(dir.resolve("languages.tsv"));
            reopenAfterKill(dir.resolve("kill.tsv"));
            tornTail(dir.resolve("torn.tsv"));
            damagedMiddle(dir.resolve("damaged.tsv"));
            unknownVersion(dir.resolve("unknown.tsv"));
            paging(dir.resolve("paging.tsv"));
            failedAppend(dir.resolve("failed.tsv"));
            concurrentAppend(dir.resolve("concurrent.tsv"));
            dropOld(dir.resolve("drop.tsv"));
            loadLargeFeed(dir.resolve("large.tsv"));
        } finally {
            try (var files = Files.walk(dir)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
            }
        }
        System.out.println("FeedStoreTest: OK");
    }

    private static void roundTrip(Path file) throws IOException {
        String run = "запуск\t\n\r\\";
        String source = "Название\r\n\t\\n";
        String text = "Привет 👋\\\t\n\r";
        try (FeedStore store = new FeedStore(file.toFile())) {
            check(store.append(Long.MAX_VALUE, 1234, run, source, text).id == 1, "first ID");
            store.append(-10, 0, "", "", "");
        }
        check(Files.readAllLines(file).size() == 3, "header and two physical lines");
        try (FeedStore store = new FeedStore(file.toFile())) {
            check(store.size() == 2, "round trip size");
            FeedStore.Phrase first = store.get(1);
            check(first != null && first.wall == Long.MAX_VALUE && first.audioMs == 1234, "timestamps");
            check(first.run.equals(run) && first.source.equals(source) && first.text.equals(text), "escaped fields");
            FeedStore.Phrase second = store.get(2);
            check(second != null && second.wall == -10 && second.audioMs == 0 && second.run.isEmpty()
                    && second.source.isEmpty() && second.text.isEmpty(), "empty fields");
            check(store.append(0, 0, "", "", "Next").id == 3, "ID after reopening");
        }
    }

    private static void mixedLanguages(Path file) throws IOException {
        Files.writeString(file, "ABC-FEED-V1\n1\t10\t20\trun\tBook\tOld phrase\n");
        try (FeedStore store = new FeedStore(file.toFile())) {
            store.append(30, 40, "run", "Book", "Neue Phrase", "de-DE");
        }
        check(Files.readAllLines(file).get(2).equals("2\t30\t40\trun\tBook\tNeue Phrase\tde-DE"),
                "language is the last column");
        try (FeedStore store = new FeedStore(file.toFile())) {
            checkIds(store.last(2), 1, 2);
            check(store.get(1).language.isEmpty(), "old phrase has no language");
            check(store.get(2).language.equals("de-DE"), "new phrase keeps its language");
            store.dropBefore(2);
        }
        try (FeedStore store = new FeedStore(file.toFile())) {
            check(store.get(2).language.equals("de-DE"), "retained phrase keeps its language after trimming");
        }
    }

    private static void reopenAfterKill(Path file) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process child = new ProcessBuilder(java, "-cp", System.getProperty("java.class.path"),
                FeedStoreTest.class.getName(), file.toString()).inheritIO().start();
        check(child.waitFor() == 0, "writer process exited without closing the store");
        try (FeedStore store = new FeedStore(file.toFile())) {
            check(store.size() == 1 && store.get(1).text.equals("Before process exit"), "phrase after process exit");
            check(store.append(3, 4, "next run", "", "After process exit").id == 2, "ID after process exit");
        }
    }

    private static void tornTail(Path file) throws IOException {
        int headerEnd;
        int lastLineStart;
        try (FeedStore store = new FeedStore(file.toFile())) {
            headerEnd = (int) Files.size(file);
            store.append(1, 2, "run", "book", "Kept");
            lastLineStart = (int) Files.size(file);
            store.append(3, 4, "run", "book", "Оборванная\tфраза\\👋");
        }
        byte[] complete = Files.readAllBytes(file);
        for (int cut = 0; cut < headerEnd; cut++) {
            Files.write(file, Arrays.copyOf(complete, cut));
            try (FeedStore store = new FeedStore(file.toFile())) {
                check(store.size() == 0 && Files.size(file) == headerEnd, "torn header at byte " + cut);
            }
            check(Arrays.equals(Files.readAllBytes(file), Arrays.copyOf(complete, headerEnd)), "restored header");
        }
        for (int cut = lastLineStart; cut < complete.length; cut++) {
            Files.write(file, Arrays.copyOf(complete, cut));
            try (FeedStore store = new FeedStore(file.toFile())) {
                check(store.size() == 1 && store.get(1).text.equals("Kept"), "torn line at byte " + cut);
                check(Files.size(file) == lastLineStart, "file truncated at byte " + cut);
                check(store.append(5, 6, "run", "", "Replacement").id == 2, "ID after torn line");
            }
            try (FeedStore store = new FeedStore(file.toFile())) {
                check(store.size() == 2 && store.get(2).text.equals("Replacement"), "append after torn line survived");
            }
        }
    }

    private static void damagedMiddle(Path file) throws IOException {
        try (FeedStore store = new FeedStore(file.toFile())) {
            for (int id = 1; id <= 5; id++) store.append(0, 0, "run", "", "Phrase " + id);
        }
        List<String> lines = Files.readAllLines(file);
        String damaged = String.join("\n", lines.get(0), lines.get(1), "2\tbad\t0\trun\t\tBad number",
                "3\t0\t0\trun\t\tBad\\q", "4\t0\t0\trun\t\t@", lines.get(5), "");
        byte[] bytes = damaged.getBytes(StandardCharsets.UTF_8);
        bytes[damaged.indexOf('@')] = (byte) 0xc3;
        Files.write(file, bytes);
        try (FeedStore store = new FeedStore(file.toFile())) {
            checkIds(store.last(10), 1, 5);
            check(store.get(2) == null && store.get(3) == null && store.get(4) == null, "damaged records absent");
            check(store.get(5).text.equals("Phrase 5"), "phrase after damaged lines");
            checkIds(store.before(4, 10), 1);
            check(Arrays.equals(Files.readAllBytes(file), bytes), "original middle retained on disk");
            check(store.append(0, 0, "run", "", "New").id == 6, "ID after damaged middle");
        }
    }

    private static void unknownVersion(Path file) throws IOException {
        for (String version : List.of("ABC-FEED-V2\n1\t0\t0\trun\t\tText\npartial", "ABC-FEED-V2")) {
            Files.writeString(file, version);
            try (FeedStore store = new FeedStore(file.toFile())) {
                throw new AssertionError("Unknown version was accepted");
            } catch (IOException expected) {
                check(Files.readString(file).equals(version), "unknown version preserved");
            }
        }
    }

    private static void paging(Path file) throws IOException {
        try (FeedStore store = new FeedStore(file.toFile())) {
            checkIds(store.last(2));
            checkIds(store.before(1, 2));
            check(store.get(1) == null, "empty store lookup");
            for (int i = 0; i < 4; i++) store.append(0, 0, "", "", "");
            checkIds(store.last(0));
            checkIds(store.last(-1));
            checkIds(store.last(2), 3, 4);
            checkIds(store.last(Integer.MAX_VALUE), 1, 2, 3, 4);
            checkIds(store.before(Long.MIN_VALUE, 2));
            checkIds(store.before(1, 2));
            checkIds(store.before(4, 0));
            checkIds(store.before(4, -1));
            checkIds(store.before(4, 2), 2, 3);
            checkIds(store.before(2, Integer.MAX_VALUE), 1);
            checkIds(store.before(Long.MAX_VALUE, 2), 3, 4);
            check(store.get(0) == null && store.get(5) == null, "out-of-range lookup");
            List<FeedStore.Phrase> last = store.last(2);
            List<FeedStore.Phrase> before = store.before(5, 2);
            store.append(0, 0, "", "", "");
            checkIds(last, 3, 4);
            checkIds(before, 3, 4);
        }
    }

    private static void failedAppend(Path file) throws IOException {
        try (FeedStore store = new FeedStore(file.toFile())) {
            store.append(0, 0, "", "", "Good");
            byte[] original = Files.readAllBytes(file);
            try {
                store.append(0, 0, "", "", "Invalid Unicode: \uD800");
                throw new AssertionError("Malformed text was accepted");
            } catch (IOException expected) {
                check(store.size() == 1 && store.get(2) == null, "failed append left memory intact");
                check(Arrays.equals(Files.readAllBytes(file), original), "failed append left file intact");
            }
            check(store.append(0, 0, "", "", "Next").id == 2, "ID after failed append");
        }
    }

    private static void concurrentAppend(Path file) throws Exception {
        try (FeedStore store = new FeedStore(file.toFile())) {
            CountDownLatch start = new CountDownLatch(1);
            var first = writer(store, start, "A");
            var second = writer(store, start, "B");
            new Thread(first).start();
            new Thread(second).start();
            start.countDown();
            first.get();
            second.get();
            check(store.size() == 400, "concurrent appends in memory");
        }
        try (FeedStore store = new FeedStore(file.toFile())) {
            check(store.size() == 400, "concurrent appends on disk");
            int a = 0, b = 0;
            for (int id = 1; id <= 400; id++) {
                FeedStore.Phrase phrase = store.get(id);
                check(phrase != null, "concurrent ID " + id);
                if (phrase.run.equals("A")) check(phrase.text.equals("A" + a++), "writer A order");
                else check(phrase.run.equals("B") && phrase.text.equals("B" + b++), "writer B order");
            }
            check(a == 200 && b == 200, "every concurrent record survived");
        }
    }

    private static FutureTask<Void> writer(FeedStore store, CountDownLatch start, String run) {
        return new FutureTask<>(() -> {
            start.await();
            for (int i = 0; i < 200; i++) store.append(0, i, run, "", run + i);
            return null;
        });
    }

    private static void dropOld(Path file) throws IOException {
        try (FeedStore store = new FeedStore(file.toFile())) {
            for (int i = 1; i <= 5; i++) store.append(0, i, "run", "Book", "phrase\t" + i);
            int before = store.changes();
            store.dropBefore(1);
            check(store.changes() == before && store.size() == 5, "nothing to drop");
            store.dropBefore(4);
            checkIds(store.last(9), 4, 5);
            check(store.changes() != before, "a drop is a change");
            store.append(0, 6, "run", "Book", "phrase 6");
        }
        try (FeedStore store = new FeedStore(file.toFile())) {
            checkIds(store.last(9), 4, 5, 6);
            check(store.get(4).text.equals("phrase\t4"), "kept text");
            store.dropBefore(Long.MAX_VALUE);
            check(store.size() == 0, "cleared");
            store.append(0, 7, "run", "", "after");
        }
        try (FeedStore store = new FeedStore(file.toFile())) {
            check(store.size() == 1 && store.last(1).get(0).text.equals("after"), "append after a clear");
        }
    }

    private static void loadLargeFeed(Path file) throws IOException {
        String text = "The next chapter began before she reached the station and found the letter in her bag.";
        String longText = "Длинная фраза 👋\t\n".repeat(5_000);
        try (FeedStore store = new FeedStore(file.toFile())) {
            for (int i = 1; i < 100_000; i++) store.append(0, i, "run", "Book", text);
            store.append(0, 100_000, "run", "Book", longText);
        }
        long start = System.nanoTime();
        try (FeedStore store = new FeedStore(file.toFile())) {
            long millis = (System.nanoTime() - start) / 1_000_000;
            check(store.size() == 100_000, "large feed size");
            check(store.get(50_000).audioMs == 50_000 && store.get(50_000).text.equals(text), "large feed contents");
            check(store.get(100_000).text.equals(longText), "record spanning multiple read blocks");
            checkIds(store.last(2), 99_999, 100_000);
            System.out.println("Loaded 100,000 phrases in " + millis + " ms");
        }
    }

    private static void checkIds(List<FeedStore.Phrase> phrases, long... ids) {
        check(phrases.size() == ids.length, "page size for " + Arrays.toString(ids));
        for (int i = 0; i < ids.length; i++) check(phrases.get(i).id == ids[i], "page ID " + ids[i]);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
