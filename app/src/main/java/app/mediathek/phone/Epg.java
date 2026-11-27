package app.mediathek.phone;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.GregorianCalendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Program data for the live tab: "now" and "next" per channel.
 * Sources: the ARD program API (one JSON for all ARD channels) and an XMLTV file (ZDF family, KiKA).
 */
final class Epg {
    /** One broadcast. Times are epoch milliseconds. */
    static final class Entry {
        String title = "", sub = "", desc = "", img = "";
        long b = -1, e = -1;
    }

    private static final Pattern ISO = Pattern.compile(
            "(\\d{4})-(\\d\\d)-(\\d\\d)T(\\d\\d):(\\d\\d):(\\d\\d)(?:\\.\\d+)?(Z|[+-]\\d\\d:\\d\\d)");
    private static final Pattern XMLTV_TIME = Pattern.compile("(\\d{4})(\\d\\d)(\\d\\d)(\\d\\d)(\\d\\d)(\\d\\d) ?([+-]\\d{4})?");
    private static final Pattern PROGRAMME = Pattern.compile("<programme\\s+([^>]*)>");
    private static final Pattern ATTR = Pattern.compile("(\\w+)=\"([^\"]*)\"");

    private Epg() {}

    private static long utc(String y, String mo, String d, String h, String mi, String s, long offsetMs) {
        GregorianCalendar c = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        c.clear();
        c.set(Integer.parseInt(y), Integer.parseInt(mo) - 1, Integer.parseInt(d),
                Integer.parseInt(h), Integer.parseInt(mi), Integer.parseInt(s));
        return c.getTimeInMillis() - offsetMs;
    }

    /** Epoch milliseconds of an ISO-8601 time with offset, or -1. (java.time needs API 26, the app starts at 21.) */
    static long parseTime(String s) {
        if (s == null) return -1;
        Matcher m = ISO.matcher(s);
        if (!m.find()) return -1;
        long off = 0;
        String z = m.group(7);
        if (!z.equals("Z")) {
            int sign = z.charAt(0) == '-' ? -1 : 1;
            off = sign * (Integer.parseInt(z.substring(1, 3)) * 3600_000L + Integer.parseInt(z.substring(4, 6)) * 60_000L);
        }
        return utc(m.group(1), m.group(2), m.group(3), m.group(4), m.group(5), m.group(6), off);
    }

    /** XMLTV time like "20261124043000 +0000", or -1. */
    static long parseXmltvTime(String s) {
        if (s == null) return -1;
        Matcher m = XMLTV_TIME.matcher(s);
        if (!m.find()) return -1;
        long off = 0;
        String z = m.group(7);
        if (z != null) {
            int sign = z.charAt(0) == '-' ? -1 : 1;
            off = sign * (Integer.parseInt(z.substring(1, 3)) * 3600_000L + Integer.parseInt(z.substring(3, 5)) * 60_000L);
        }
        return utc(m.group(1), m.group(2), m.group(3), m.group(4), m.group(5), m.group(6), off);
    }

    /** All entries per ARD channel id. */
    static Map<String, List<Entry>> ardEntries(String json) throws Exception {
        Map<String, List<Entry>> out = new HashMap<>();
        JSONArray channels = new JSONObject(json).getJSONArray("channels");
        for (int c = 0; c < channels.length(); c++) {
            JSONObject ch = channels.getJSONObject(c);
            JSONArray slots = ch.optJSONArray("timeSlots");
            if (slots == null) continue;
            List<Entry> list = new ArrayList<>();
            for (int i = 0; i < slots.length(); i++) {
                JSONArray arr = slots.optJSONArray(i);
                if (arr == null) continue;
                for (int k = 0; k < arr.length(); k++) {
                    JSONObject j = arr.optJSONObject(k);
                    if (j == null) continue;
                    Entry e = new Entry();
                    e.b = parseTime(j.optString("broadcastedOn"));
                    e.e = parseTime(j.optString("broadcastEnd"));
                    if (e.b < 0 || e.e < 0) continue;
                    e.title = j.optString("title");
                    e.sub = j.optString("subline");
                    e.desc = cleanDesc(j.optString("synopsis"));
                    JSONObject img = j.optJSONObject("images");
                    JSONObject a = img == null ? null : img.optJSONObject("aspect16x9");
                    e.img = a == null ? "" : a.optString("src").replace("{width}", "480");
                    list.add(e);
                }
            }
            out.put(ch.getString("id"), list);
        }
        return out;
    }

    /** Some feeds contain a literal backslash-n instead of a line break. */
    static String cleanDesc(String s) {
        return s.replaceAll("\\\\r\\\\n|\\\\n|\\\\r", " ").replaceAll("\\s+", " ").trim();
    }

    private static String xmlText(String line, String tag) {
        int s = line.indexOf('>', line.indexOf("<" + tag));
        int e = line.indexOf("</" + tag + ">");
        return s < 0 || e < s ? "" : unescape(line.substring(s + 1, e));
    }

    static String unescape(String s) {
        return s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
                .replace("&#39;", "'").replace("&amp;", "&").trim();
    }

    /**
     * Reads an XMLTV file line by line and keeps the programmes of the wanted channels (XMLTV id -> our id).
     * Only entries that end after {@code fromMs} are kept, which keeps the result small.
     */
    static Map<String, List<Entry>> xmltvEntries(BufferedReader in, Map<String, String> wanted, long fromMs) throws Exception {
        Map<String, List<Entry>> out = new HashMap<>();
        Entry cur = null;
        String curId = null;
        String line;
        while ((line = in.readLine()) != null) {
            if (cur == null) {
                if (!line.contains("<programme")) continue;
                Matcher m = PROGRAMME.matcher(line);
                if (!m.find()) continue;
                Map<String, String> attrs = new HashMap<>();
                Matcher a = ATTR.matcher(m.group(1));
                while (a.find()) attrs.put(a.group(1), a.group(2));
                curId = wanted.get(attrs.get("channel"));
                if (curId == null) continue;
                cur = new Entry();
                cur.b = parseXmltvTime(attrs.get("start"));
                cur.e = parseXmltvTime(attrs.get("stop"));
                continue;
            }
            if (line.contains("<title")) cur.title = xmlText(line, "title");
            else if (line.contains("<sub-title")) cur.sub = xmlText(line, "sub-title");
            else if (line.contains("<desc")) cur.desc = cleanDesc(xmlText(line, "desc"));
            else if (line.contains("<icon")) {
                Matcher m = Pattern.compile("src=\"([^\"]+)\"").matcher(line);
                if (m.find()) cur.img = unescape(m.group(1)).replaceFirst("^http://", "https://");
            } else if (line.contains("</programme>")) {
                if (cur.b >= 0 && cur.e > fromMs) {
                    List<Entry> l = out.get(curId);
                    if (l == null) { l = new ArrayList<>(); out.put(curId, l); }
                    l.add(cur);
                }
                cur = null;
            }
        }
        return out;
    }

    /**
     * What is on now (and what follows). In a gap between two shows (KiKA has many) the next show takes the place
     * of the current one, so the tile still shows something; the page marks it as "soon" because it starts later.
     * Null if nothing is known.
     */
    static JSONObject pick(List<Entry> list, long nowMs) throws Exception {
        if (list == null) return null;
        List<Entry> sorted = new ArrayList<>(list);
        Collections.sort(sorted, new Comparator<Entry>() {
            @Override public int compare(Entry x, Entry y) { return Long.compare(x.b, y.b); }
        });
        Entry cur = null;
        List<Entry> next = new ArrayList<>();
        for (Entry e : sorted) {
            if (e.b <= nowMs && nowMs < e.e) cur = e;
            else if (e.b > nowMs) next.add(e);
        }
        Entry main = cur;
        int ni = 0;
        if (main == null) {
            if (next.isEmpty()) return null;
            main = next.get(0);
            ni = 1;
        }
        JSONObject o = new JSONObject();
        o.put("t", main.title);
        o.put("s", main.sub);
        o.put("d", main.desc);
        o.put("i", main.img);
        o.put("b", main.b);
        o.put("e", main.e);
        if (ni < next.size()) {
            o.put("nt", next.get(ni).title);
            o.put("nb", next.get(ni).b);
        }
        // "l": the shows around now (up to 10 up to and including the current one, then 2 more), for jumping between them
        JSONArray around = new JSONArray();
        List<Entry> before = new ArrayList<>();
        for (Entry e : sorted) if (e.b <= nowMs && e.e > nowMs - 6 * 3600_000L) before.add(e);
        for (int i = Math.max(0, before.size() - 10); i < before.size(); i++) around.put(brief(before.get(i)));
        for (int i = 0; i < Math.min(2, next.size()); i++) around.put(brief(next.get(i)));
        o.put("l", around);
        return o;
    }

    private static JSONObject brief(Entry e) throws Exception {
        JSONObject o = new JSONObject();
        o.put("t", e.title);
        o.put("s", e.sub);
        o.put("d", e.desc.length() > 300 ? e.desc.substring(0, 300) : e.desc);
        o.put("b", e.b);
        o.put("e", e.e);
        return o;
    }

    /** {channelId: {t, s, d, i, b, e, nt, nb, l}} for every channel that has something to show. */
    static JSONObject toJson(Map<String, List<Entry>> all, long nowMs) throws Exception {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, List<Entry>> en : all.entrySet()) {
            JSONObject o = pick(en.getValue(), nowMs);
            if (o != null) out.put(en.getKey(), o);
        }
        return out;
    }

    /** ARD program API JSON to the page format. */
    static JSONObject nowAndNext(String json, long nowMs) throws Exception {
        return toJson(ardEntries(json), nowMs);
    }
}
