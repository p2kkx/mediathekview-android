package app.mediathek.phone;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PreviewTest {
    @Test
    public void readsOgImageWithPropertyFirst() {
        String html = "<head><meta charset=\"utf-8\"><meta property=\"og:image\" content=\"https://x.example/a.jpg\"></head>";
        assertEquals("https://x.example/a.jpg", Preview.parse(html));
    }

    @Test
    public void readsOgImageWithContentFirst() {
        String html = "<meta content='https://x.example/b.jpg' property='og:image'/>";
        assertEquals("https://x.example/b.jpg", Preview.parse(html));
    }

    @Test
    public void fallsBackToTwitterImage() {
        String html = "<meta name=\"twitter:image\" content=\"https://x.example/t.jpg\">";
        assertEquals("https://x.example/t.jpg", Preview.parse(html));
    }

    @Test
    public void prefersOgOverTwitter() {
        String html = "<meta name=\"twitter:image\" content=\"https://x.example/t.jpg\">"
                + "<meta property=\"og:image\" content=\"https://x.example/o.jpg\">";
        assertEquals("https://x.example/o.jpg", Preview.parse(html));
    }

    @Test
    public void unescapesAmpersandsAndProtocolRelativeUrls() {
        assertEquals("https://x.example/i?a=1&b=2",
                Preview.parse("<meta property=\"og:image\" content=\"//x.example/i?a=1&amp;b=2\">"));
    }

    @Test
    public void noImageGivesEmptyString() {
        assertEquals("", Preview.parse("<head><title>t</title></head>"));
    }

    @Test
    public void ardImagesAreRequestedSmall() {
        String big = "https://www.ardmediathek.de/img?imwidth=1280&url=https%3A%2F%2Fapi.ardmediathek.de%2Fx";
        assertEquals("https://www.ardmediathek.de/img?imwidth=480&url=https%3A%2F%2Fapi.ardmediathek.de%2Fx", Preview.smaller(big));
    }

    @Test
    public void arteImagesAreRequestedSmall() {
        assertEquals("https://api-cdn.arte.tv/img/v2/image/abc/640x360?type=TEXT",
                Preview.smaller("https://api-cdn.arte.tv/img/v2/image/abc/1920x1080?type=TEXT"));
    }

    @Test
    public void zdfAndOthersStayUntouched() {
        String zdf = "https://www.zdfheute.de/assets/foo-100~1280x720?cb=1";
        assertEquals(zdf, Preview.smaller(zdf));
        String sr = "http://sr-mediathek.sr-online.de/mediathek-images/thumb512/x.jpg";
        assertEquals(sr, Preview.smaller(sr));
    }
}
