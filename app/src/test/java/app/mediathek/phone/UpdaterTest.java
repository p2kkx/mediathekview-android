package app.mediathek.phone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UpdaterTest {
    private static final String LATEST =
            "{tag_name:'v0.10.0',body:'Ten\\r\\n',assets:[{browser_download_url:'https://x/app.apk'}]}";

    @Test
    public void newerReleaseWithItsNotes() throws Exception {
        Updater.Update u = Updater.newer(LATEST, "0.9.9");
        assertEquals("0.10.0", u.version);
        assertEquals("https://x/app.apk", u.apkUrl);
        assertEquals("Ten", u.changelog);
    }

    @Test
    public void nothingWhenUpToDateOrWithoutApk() throws Exception {
        assertNull(Updater.newer(LATEST, "0.10.0"));
        assertNull(Updater.newer("{tag_name:'v9',assets:[]}", "0.1.0"));
        assertTrue(Updater.compare("0.10.0", "0.9.9") > 0);
    }
}
