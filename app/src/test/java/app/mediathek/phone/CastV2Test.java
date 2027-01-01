package app.mediathek.phone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

public class CastV2Test {
    private static JSONObject request() throws Exception {
        return new JSONObject().put("urls", new JSONArray().put("https://a/1.mp4").put("https://a/2.mp4"))
                .put("titles", new JSONArray().put("Eins – ü").put("Zwei")).put("start", 1).put("pos", 90500);
    }

    /** Bytes a device would send. */
    private static byte[] device(String... payloads) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        CastV2 writer = new CastV2(new ByteArrayInputStream(new byte[0]), bytes);
        for (String p : payloads) writer.send("sender-0", "ns", new JSONObject(p));
        return bytes.toByteArray();
    }

    private static final String RUNNING =
            "{type:'RECEIVER_STATUS',status:{applications:[{appId:'CC1AD845',transportId:'web-7'}]}}";

    @Test
    public void launchesThenLoads() throws Exception {
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        byte[] answers = device("{type:'PING'}", RUNNING, "{type:'MEDIA_STATUS',status:[{playerState:'PLAYING'}]}");
        assertTrue(new CastV2(new ByteArrayInputStream(answers), sent).load(request()));
        CastV2 reader = new CastV2(new ByteArrayInputStream(sent.toByteArray()), new ByteArrayOutputStream());
        assertEquals("CONNECT", new JSONObject(reader.read()[2]).getString("type"));
        assertEquals("LAUNCH", new JSONObject(reader.read()[2]).getString("type"));
        assertEquals("PONG", new JSONObject(reader.read()[2]).getString("type"));
        assertEquals("CONNECT", new JSONObject(reader.read()[2]).getString("type"));
        JSONObject load = new JSONObject(reader.read()[2]);   // longer than 127 bytes: multi-byte length
        assertEquals("LOAD", load.getString("type"));
        assertEquals("https://a/2.mp4", load.getJSONObject("media").getString("contentId"));
        assertEquals(90.5, load.getDouble("currentTime"), 0);
    }

    @Test
    public void refusedVideoIsReported() throws Exception {
        byte[] answers = device(RUNNING, "{type:'LOAD_FAILED'}");
        assertFalse(new CastV2(new ByteArrayInputStream(answers), new ByteArrayOutputStream()).load(request()));
    }

    @Test
    public void listStartsAtThePickedVideo() throws Exception {
        JSONObject m = CastV2.loadMessage(request().put("start", 0));
        assertEquals("QUEUE_LOAD", m.getString("type"));
        assertEquals(2, m.getJSONArray("items").length());
        assertEquals("LOAD", CastV2.loadMessage(request().put("start", 0).put("single", true)).getString("type"));
    }
}
