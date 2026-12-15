package com.bvs.audiobookcompanion;

/**
 * After a switch of the language, a missing model rolls the run back to the last language a session got ready in,
 * however many sessions fail first for other reasons; once a session is ready in the new language, nothing to roll back.
 */
final class LanguageSwitch {
    private String fallback;

    /** Several quick switches roll back to the language that worked, not to one never tried. */
    void switchedFrom(String language) { if (fallback == null) fallback = language; }

    void sessionReady() { fallback = null; }

    /** The language to go back to, once: null means the error is fatal. */
    String takeFallback() {
        String f = fallback;
        fallback = null;
        return f;
    }
}
