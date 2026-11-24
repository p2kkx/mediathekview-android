package app.mediathek.phone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import org.json.JSONObject;
import org.junit.Test;

public class EpgTest {
    private static String show(String title, String from, String to) {
        return "{\"title\":\"" + title + "\",\"subline\":\"sub\",\"synopsis\":\"text\",\"broadcastedOn\":\"" + from
                + "\",\"broadcastEnd\":\"" + to + "\",\"images\":{\"aspect16x9\":{\"src\":\"https://x/i.jpg?w={width}\"}}}";
    }

    @Test
    public void parsesOffsetsAndZulu() {
        assertEquals(1764000000000L, Epg.parseTime("2025-11-24T16:00:00Z"));
        assertEquals(1764000000000L, Epg.parseTime("2025-11-24T17:00:00+01:00"));
        assertEquals(1764000000000L, Epg.parseTime("2025-11-24T15:30:00-00:30"));
        assertEquals(-1, Epg.parseTime("garbage"));
    }

    @Test
    public void picksCurrentAndNextShow() throws Exception {
        String json = "{\"channels\":[{\"id\":\"daserste\",\"timeSlots\":[[" +
                show("Early", "2026-11-24T05:30:00+01:00", "2026-11-24T09:00:00+01:00") + "," +
                show("Now", "2026-11-24T09:00:00+01:00", "2026-11-24T10:00:00+01:00") + "],[" +
                show("Later", "2026-11-24T11:00:00+01:00", "2026-11-24T12:00:00+01:00") + "," +
                show("Next", "2026-11-24T10:00:00+01:00", "2026-11-24T11:00:00+01:00") + "]]}," +
                "{\"id\":\"other\",\"timeSlots\":[[]]}]}";
        long now = Epg.parseTime("2026-11-24T09:30:00+01:00");
        JSONObject r = Epg.nowAndNext(json, now);
        JSONObject c = r.getJSONObject("daserste");
        assertEquals("Now", c.getString("t"));
        assertEquals("Next", c.getString("nt"));
        assertEquals("https://x/i.jpg?w=480", c.getString("i"));
        assertEquals(Epg.parseTime("2026-11-24T10:00:00+01:00"), c.getLong("e"));
        assertFalse(r.has("other"));
    }

    @Test
    public void gapTakesTheNextShowAsCurrent() throws Exception {
        String json = "{\"channels\":[{\"id\":\"kika\",\"timeSlots\":[[" +
                show("A", "2026-11-24T06:00:00+01:00", "2026-11-24T06:05:00+01:00") + "," +
                show("B", "2026-11-24T06:20:00+01:00", "2026-11-24T06:25:00+01:00") + "," +
                show("C", "2026-11-24T06:30:00+01:00", "2026-11-24T06:35:00+01:00") + "]]}]}";
        JSONObject c = Epg.nowAndNext(json, Epg.parseTime("2026-11-24T06:10:00+01:00")).getJSONObject("kika");
        assertEquals("B", c.getString("t"));
        assertEquals("C", c.getString("nt"));
    }

    @Test
    public void readsXmltvForWantedChannelsOnly() throws Exception {
        String xml = "<tv>\n<programme start=\"20261124083000 +0000\" stop=\"20261124093000 +0000\" channel=\"ZDF.de\">\n"
                + "<title lang=\"de\">Tom &amp; Jerry</title>\n<desc lang=\"de\">Text</desc>\n"
                + "<icon src=\"http://img.example/a.jpeg\" />\n</programme>\n"
                + "<programme start=\"20261124083000 +0000\" stop=\"20261124093000 +0000\" channel=\"Other.de\">\n"
                + "<title>X</title>\n</programme>\n</tv>";
        java.util.Map<String, String> wanted = new java.util.HashMap<>();
        wanted.put("ZDF.de", "zdf");
        java.util.Map<String, java.util.List<Epg.Entry>> r = Epg.xmltvEntries(
                new java.io.BufferedReader(new java.io.StringReader(xml)), wanted, 0);
        assertEquals(1, r.size());
        JSONObject o = Epg.pick(r.get("zdf"), Epg.parseTime("2026-11-24T09:00:00+01:00"));
        assertEquals("Tom & Jerry", o.getString("t"));
        assertEquals("https://img.example/a.jpeg", o.getString("i"));
        assertEquals(Epg.parseTime("2026-11-24T10:30:00+01:00"), o.getLong("e"));
    }

    @Test
    public void listsTheShowsAroundNow() throws Exception {
        String json = "{\"channels\":[{\"id\":\"x\",\"timeSlots\":[[" +
                show("Old", "2026-11-24T08:00:00+01:00", "2026-11-24T09:00:00+01:00") + "," +
                show("Now", "2026-11-24T09:00:00+01:00", "2026-11-24T10:00:00+01:00") + "," +
                show("N1", "2026-11-24T10:00:00+01:00", "2026-11-24T11:00:00+01:00") + "," +
                show("N2", "2026-11-24T11:00:00+01:00", "2026-11-24T12:00:00+01:00") + "," +
                show("N3", "2026-11-24T12:00:00+01:00", "2026-11-24T13:00:00+01:00") + "]]}]}";
        org.json.JSONArray l = Epg.nowAndNext(json, Epg.parseTime("2026-11-24T09:30:00+01:00")).getJSONObject("x").getJSONArray("l");
        assertEquals(4, l.length());
        assertEquals("Old", l.getJSONObject(0).getString("t"));
        assertEquals("Now", l.getJSONObject(1).getString("t"));
        assertEquals("N2", l.getJSONObject(3).getString("t"));
    }
}
