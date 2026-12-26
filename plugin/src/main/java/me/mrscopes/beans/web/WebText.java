package me.mrscopes.beans.web;

/** Script text as the site shows it: plain, without colors or sprites. */
public final class WebText {

    private WebText() {}

    public static String plain(Object text) {
        return WebData.plain(text);
    }
}
