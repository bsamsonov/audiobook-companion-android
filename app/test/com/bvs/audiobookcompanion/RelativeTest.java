package com.bvs.audiobookcompanion;

import static com.bvs.audiobookcompanion.BooksTest.eq;

final class RelativeTest {
    public static void main(String[] args) {
        // Back from 0:05 of file 1 by 15 s: the previous file, 10 s before its end
        Relative r = Relative.of(0, true, 10_000).settle(600_000, 2);
        eq(true, r.isDone());
        eq(0, r.file);
        eq(590_000L, r.ms());

        // Two jumps back before the file is known add up
        r = Relative.of(0, true, 10_000).by(-15_000);
        eq(25_000L, r.offset);
        eq(575_000L, r.settle(600_000, 2).ms());

        // Back, then forward: ends where it began, in file 1 at 0:05
        r = Relative.of(0, true, 10_000).by(15_000).settle(600_000, 2);
        eq(false, r.isDone());
        eq(1, r.file);
        eq(5_000L, r.offset);
        r = r.settle(900_000, 2);
        eq(true, r.isDone());
        eq(1, r.file);
        eq(5_000L, r.ms());

        // A short file in between does not eat the distance: A 60 s, B 4 s, back 15 s from 0:05 of C
        r = Relative.of(1, true, 10_000).settle(4_000, 3);
        eq(false, r.isDone());
        eq(0, r.file);
        eq(6_000L, r.offset);
        r = r.settle(60_000, 3);
        eq(0, r.file);
        eq(54_000L, r.ms());

        // The same forward: from 5 s before the end of A, 15 s over a 4 s file B into C at 6 s
        r = Relative.of(1, false, 10_000).settle(4_000, 3);
        eq(2, r.file);
        eq(6_000L, r.offset);
        eq(6_000L, r.settle(300_000, 3).ms());

        // The ends of the book clamp
        r = Relative.of(0, true, 70_000).settle(60_000, 2);
        eq(true, r.isDone());
        eq(0L, r.ms());
        r = Relative.of(1, false, 70_000).settle(60_000, 2);
        eq(true, r.isDone());
        eq(1, r.file);
        eq(60_000L, r.ms());

        // From the start of a file, a jump back goes into the end of the previous one (file 0: the start)
        r = Relative.of(1, false, 5_000).by(-15_000).settle(900_000, 2);
        eq(0, r.file);
        eq(10_000L, r.offset);
        eq(0L, Relative.of(0, false, 5_000).by(-15_000).settle(900_000, 2).ms());
        // From the end, a jump forward past it, at the last file: its end
        eq(900_000L, Relative.of(1, true, 5_000).by(15_000).settle(900_000, 2).ms());

        // skip(): inside the file it is done, over the end it goes into the next one with the rest, at the end of the book it stops there
        r = Relative.skip(0, 100_000, 600_000, 15_000, 2);
        eq(true, r.isDone());
        eq(115_000L, r.ms());
        r = Relative.skip(0, 595_000, 600_000, 15_000, 2);
        eq(false, r.isDone());
        eq(1, r.file);
        eq(10_000L, r.offset);
        r = Relative.skip(1, 595_000, 600_000, 15_000, 2);
        eq(true, r.isDone());
        eq(1, r.file);
        eq(600_000L, r.ms());   // not 610 000
        r = Relative.skip(1, 5_000, 600_000, -15_000, 2);
        eq(0, r.file);
        eq(10_000L, r.offset);   // before the end of file 0
        eq(0L, Relative.skip(0, 5_000, 600_000, -15_000, 2).ms());

        // The length is not known yet (the index is being built): the jump waits for it, and the next ones add up
        r = Relative.skip(0, 595_000, 0, 15_000, 2);
        eq(false, r.isDone());
        eq(0, r.file);
        eq(610_000L, r.offset);
        r = r.by(15_000);
        eq(625_000L, r.offset);
        r = r.settle(600_000, 2);
        eq(1, r.file);
        eq(25_000L, r.offset);
        // a short first file, not yet known: 4 s long, forward 15 s from its start goes 11 s into the next
        r = Relative.skip(0, 0, 0, 15_000, 2).settle(4_000, 2);
        eq(1, r.file);
        eq(11_000L, r.offset);
        // back over the start needs no length
        r = Relative.skip(2, 5_000, 0, -15_000, 3);
        eq(1, r.file);
        eq(true, r.fromEnd);
        eq(10_000L, r.offset);
        eq(true, Relative.skip(0, 5_000, 0, -15_000, 3).isDone());
    }
}
