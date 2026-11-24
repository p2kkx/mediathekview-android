package app.mediathek.phone;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finds the preview image of a broadcaster page (the film list API has no images). */
final class Preview {
    private static final int READ_MAX = 400_000;
    private static final String BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 9; BRAVIA 4K GB ATV3) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36";
    // og:image first, twitter:image as fallback; the attribute order differs between sites
    private static final Pattern[] IMAGE_TAGS = {
        Pattern.compile("<meta[^>]+(?:property|name)=[\"']og:image[\"'][^>]*?content=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE),
        Pattern.compile("<meta[^>]+content=[\"']([^\"']+)[\"'][^>]*?(?:property|name)=[\"']og:image[\"']", Pattern.CASE_INSENSITIVE),
        Pattern.compile("<meta[^>]+(?:property|name)=[\"']twitter:image[\"'][^>]*?content=[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE),
        Pattern.compile("<meta[^>]+content=[\"']([^\"']+)[\"'][^>]*?(?:property|name)=[\"']twitter:image[\"']", Pattern.CASE_INSENSITIVE),
    };

    private Preview() {}

    /** Downloads the head of the page (stops at the closing head tag) and returns a preview URL, or "". */
    static String fetch(String pageUrl) throws Exception {
        if (pageUrl == null || !(pageUrl.startsWith("https://") || pageUrl.startsWith("http://"))) return "";
        HttpURLConnection c = (HttpURLConnection) new URL(pageUrl).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", BROWSER_UA);
        c.setRequestProperty("Accept-Language", "de");
        StringBuilder html = new StringBuilder();
        try (InputStream in = c.getInputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0 && html.length() < READ_MAX) {
                html.append(new String(buf, 0, n, StandardCharsets.UTF_8));
                if (html.indexOf("</head>") >= 0 || html.indexOf("</HEAD>") >= 0) break;
            }
        } finally {
            c.disconnect();
        }
        return parse(html.toString());
    }

    /** Picks the preview URL out of page HTML; "" if there is none. */
    static String parse(String html) {
        for (Pattern p : IMAGE_TAGS) {
            Matcher m = p.matcher(html);
            if (m.find()) return smaller(unescape(m.group(1)));
        }
        return "";
    }

    private static String unescape(String s) {
        String u = s.replace("&amp;", "&").replace("&#38;", "&").replace("&quot;", "\"");
        return u.startsWith("//") ? "https:" + u : u;
    }

    /** ARD and ARTE scale on request; ZDF and 3sat reject changed sizes, so other URLs stay as they are. */
    static String smaller(String u) {
        if (u.contains("ardmediathek.de/img")) return u.replaceAll("imwidth=\\d+", "imwidth=480");
        if (u.contains("api-cdn.arte.tv/img/")) return u.replace("/1920x1080", "/640x360");
        return u;
    }
}
