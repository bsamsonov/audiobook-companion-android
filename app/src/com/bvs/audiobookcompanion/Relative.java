package com.bvs.audiobookcompanion;

/**
 * A place in the book given as a distance from the start or from the end of one file, before the length of that file is known
 * (it is known only once the file is prepared). Jumps add up while it waits; {@link #settle} then either finds the place or
 * hands the rest of the distance over to the neighbouring file, clamped at the ends of the book.
 */
final class Relative {
    final int file;
    final boolean fromEnd;
    final long offset;
    private final boolean done;

    private Relative(int file, boolean fromEnd, long offset, boolean done) {
        this.file = file;
        this.fromEnd = fromEnd;
        this.offset = offset;
        this.done = done;
    }

    /** {@code offset} ms after the start of {@code file}, or before its end. A negative offset means beyond the other edge. */
    static Relative of(int file, boolean fromEnd, long offset) { return new Relative(file, fromEnd, offset, false); }

    /** Found: {@link #ms()} in {@link #file}. */
    boolean isDone() { return done; }

    long ms() { return offset; }

    /** Another jump of {@code delta} ms (negative: back) on top of this place. */
    Relative by(long delta) { return new Relative(file, fromEnd, fromEnd ? offset - delta : offset + delta, false); }

    /**
     * A jump of {@code delta} ms (negative: back) from {@code ms} of {@code file}, whose length is {@code length} (0: not known yet).
     * Done if it lands in the file (at the end of the book it stops at the end); otherwise the same distance in the neighbour file,
     * or, while the length is not known and the jump does not go back over the start, waiting for it.
     */
    static Relative skip(int file, long ms, long length, long delta, int files) {
        Relative r = of(file, false, ms).by(delta);
        return length > 0 || r.offset < 0 ? r.settle(length, files) : r;
    }

    /** With the length of {@link #file}: the place itself, or the same distance left over in the neighbour file. */
    Relative settle(long length, int files) {
        length = Math.max(0, length);
        if (offset < 0) {   // past the other edge of this file
            if (fromEnd) return file + 1 < files ? of(file + 1, false, -offset) : found(file, length);
            return file > 0 ? of(file - 1, true, -offset) : found(file, 0);
        }
        if (offset <= length) return found(file, fromEnd ? length - offset : offset);
        if (fromEnd) return file > 0 ? of(file - 1, true, offset - length) : found(file, 0);
        return file + 1 < files ? of(file + 1, false, offset - length) : found(file, length);
    }

    private static Relative found(int file, long ms) { return new Relative(file, false, ms, true); }
}
