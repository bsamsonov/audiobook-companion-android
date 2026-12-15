package com.bvs.audiobookcompanion;

public final class LanguageSwitchTest {
    public static void main(String[] args) {
        LanguageSwitch change = new LanguageSwitch();
        check(change.takeFallback() == null, "unavailable at run start is fatal");

        change.switchedFrom("en-US");
        check("en-US".equals(change.takeFallback()), "unavailable after a switch rolls it back");
        check(change.takeFallback() == null, "the rolled back language failing too is fatal");

        change.switchedFrom("en-US");
        change.switchedFrom("de-DE");
        check("en-US".equals(change.takeFallback()), "quick switches roll back to the language that worked");

        change.switchedFrom("en-US");
        change.sessionReady();
        check(change.takeFallback() == null, "unavailable after ready is fatal");
        System.out.println("LanguageSwitchTest: OK");
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
