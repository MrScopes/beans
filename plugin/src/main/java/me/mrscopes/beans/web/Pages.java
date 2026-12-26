package me.mrscopes.beans.web;

/** The few pages the server writes itself (linking), in the site's style. */
final class Pages {

    private Pages() {}

    static String esc(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
    }

    static String page(String title, String body) {
        return "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>" + esc(title) + " · beans</title><link rel=\"stylesheet\" href=\"style.css?v=" + Website.version("style.css") + "\"></head><body>"
                + "<header class=\"site\"><div class=\"site-inner\"><a class=\"brand\" href=\"./\">beans</a></div></header>"
                + "<main class=\"solo\"><section class=\"panel\"><h1>" + esc(title) + "</h1>" + body + "</section></main>"
                + "</body></html>";
    }
}
