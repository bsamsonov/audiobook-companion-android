package com.bvs.audiobookcompanion;

final class RetryTest {
    private static int failures;

    public static void main(String[] args) {
        int[] calls = {0};
        check("first try", Retry.run(() -> { calls[0]++; return "ok"; }, "failed", 2, 0), "ok");
        check("one call", calls[0], 1);

        calls[0] = 0;
        check("second try", Retry.run(() -> {
            if (++calls[0] == 1) throw new IllegalStateException("cold");
            return "ok";
        }, "failed", 2, 0), "ok");
        check("two calls", calls[0], 2);

        calls[0] = 0;
        check("gives up", Retry.run(() -> {
            calls[0]++;
            throw new IllegalStateException("cold");
        }, "failed", 2, 0), "failed");
        check("two calls only", calls[0], 2);

        calls[0] = 0;
        Thread.currentThread().interrupt();
        check("interrupted", Retry.run(() -> {
            calls[0]++;
            throw new IllegalStateException("cold");
        }, "failed", 2, 10), "failed");
        check("no second call", calls[0], 1);
        check("interrupt kept", Thread.interrupted(), true);

        if (failures == 0) System.out.println("RetryTest: OK");
        else System.exit(1);
    }

    private static void check(String label, Object actual, Object expected) {
        if (expected.equals(actual)) return;
        failures++;
        System.out.println("FAIL " + label + " -> " + actual + ", expected " + expected);
    }
}
