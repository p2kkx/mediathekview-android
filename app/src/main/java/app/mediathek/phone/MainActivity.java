package app.mediathek.phone;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Bundle;
import android.view.inputmethod.InputMethodManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Hosts the bundled web UI and bridges search/playback to native code. */
public class MainActivity extends Activity {
    private static final String API_URL = "https://mediathekviewweb.de/api/query";

    private WebView webView;

    // Preview images: the API has none, so Preview reads them from each broadcaster page.
    private static final int THUMB_CACHE_MAX = 1500;

    // XMLTV (ZDF family, KiKA): a few MB per download, so the parsed entries are kept for an hour
    private java.util.Map<String, java.util.List<Epg.Entry>> xmltvEntries;
    private long xmltvAt;

    private synchronized java.util.Map<String, java.util.List<Epg.Entry>> xmltvCache(long now) throws Exception {
        if (xmltvEntries != null && now - xmltvAt < 3600_000L) return xmltvEntries;
        java.util.Map<String, String> wanted = new java.util.HashMap<>();
        wanted.put("ZDF.de", "zdf");
        wanted.put("ZDFneo.de", "zdfneo");
        wanted.put("ZDFinfo.de", "zdfinfo");
        wanted.put("KIKA.de", "kika2");
        wanted.put("ORF.1.de", "orf1");
        wanted.put("ORF.III.de", "orf3");
        wanted.put("ORF.SPORT.+.de", "orfsport");
        wanted.put("SPORT1.de", "sport1");
        java.net.HttpURLConnection c = open("https://epgshare01.online/epgshare01/epg_ripper_DE1.xml.gz");
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.util.zip.GZIPInputStream(c.getInputStream()), java.nio.charset.StandardCharsets.UTF_8))) {
            xmltvEntries = Epg.xmltvEntries(r, wanted, now - 6 * 3600_000L);
            xmltvAt = now;
        } finally {
            c.disconnect();
        }
        return xmltvEntries;
    }

    private static java.net.HttpURLConnection open(String url) throws Exception {
        java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        c.setConnectTimeout(8000);
        c.setReadTimeout(20000);
        return c;
    }

    private static String fetchText(String url) throws Exception {
        java.net.HttpURLConnection c = open(url);
        StringBuilder sb = new StringBuilder();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                c.getInputStream(), java.nio.charset.StandardCharsets.UTF_8))) {
            char[] buf = new char[16384];
            int n;
            while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
        } finally {
            c.disconnect();
        }
        return sb.toString();
    }

    private final ExecutorService epgPool = Executors.newFixedThreadPool(2);   // separate, so thumbnails never delay the program
    private final ExecutorService thumbPool = Executors.newFixedThreadPool(3);

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        setContentView(webView);

        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        webView.setWebViewClient(new WebViewClient());
        webView.addJavascriptInterface(new Bridge(), "Android");
        webView.setFocusable(true);
        webView.requestFocus();
        webView.loadUrl("file:///android_asset/index.html");
        if (savedInstanceState == null) Updater.check(this);
    }

    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        // Green remote key: favorite the focused list entry (the page knows which one it is).
        if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_PROG_GREEN) {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                webView.evaluateJavascript("window.onGreen && window.onGreen()", null);
            }
            return true;
        }
        // Red remote key: straight to the live TV list.
        if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_PROG_RED) {
            if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                webView.evaluateJavascript("window.onRed && window.onRed()", null);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        // Let the page handle "back" (e.g. leave the result list); it calls Android.exit() when done.
        webView.evaluateJavascript("window.onBack && window.onBack()", null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Watch progress may have changed while the player was open.
        webView.evaluateJavascript("window.onResume && window.onResume()", null);
    }

    @Override
    protected void onDestroy() {
        webView.destroy();
        super.onDestroy();
    }

    private void startDownload(String url, String name) {
        // before Android 10 the public folder needs the storage permission
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT <= 28
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
            Toast.makeText(this, "Bitte erlauben und dann noch einmal herunterladen.", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            String file = name.replaceAll("[/\\\\]", " ").trim();
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url.replaceFirst("^http://", "https://")))
                    .setTitle(file)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, file);
            ((DownloadManager) getSystemService(DOWNLOAD_SERVICE)).enqueue(r);
            Toast.makeText(this, "Download gestartet: Ordner „Downloads“", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Download nicht möglich.", Toast.LENGTH_LONG).show();
        }
    }

    private void deliver(String callbackId, String payload) {
        String js = "window.onNative(" + JSONObject.quote(callbackId) + "," + JSONObject.quote(payload) + ")";
        runOnUiThread(() -> webView.evaluateJavascript(js, null));
    }

    private class Bridge {
        /** Runs a query against the existing mediathekviewweb server; result goes to window.onNative. */
        @JavascriptInterface
        public void search(String body, String callbackId) {
            new Thread(() -> {
                try {
                    HttpURLConnection c = (HttpURLConnection) new URL(API_URL).openConnection();
                    c.setRequestMethod("POST");
                    c.setConnectTimeout(15000);
                    c.setReadTimeout(30000);
                    c.setDoOutput(true);
                    // text/plain avoids a CORS preflight on the server side
                    c.setRequestProperty("Content-Type", "text/plain");
                    try (OutputStream os = c.getOutputStream()) {
                        os.write(body.getBytes(StandardCharsets.UTF_8));
                    }
                    InputStream in = c.getResponseCode() < 400 ? c.getInputStream() : c.getErrorStream();
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    deliver(callbackId, out.toString("UTF-8"));
                } catch (Exception e) {
                    deliver(callbackId, "{\"err\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}");
                }
            }).start();
        }

        /** Plays a list of {url, title} objects (JSON array) starting at the given index; single = stop after it unless autoplay is on. */
        @JavascriptInterface
        public boolean playList(String itemsJson, int start, boolean single) {
            if (TimerStore.of(MainActivity.this).status().locked) return false;   // kids timer: nothing starts while locked
            try {
                JSONArray arr = new JSONArray(itemsJson);
                String[] urls = new String[arr.length()];
                String[] titles = new String[arr.length()];
                String[] ids = new String[arr.length()];
                String[] items = new String[arr.length()];
                String[] progs = new String[arr.length()];   // live: JSON list of the shows around now, else ""
                for (int k = 0; k < arr.length(); k++) {
                    JSONArray pl = arr.getJSONObject(k).optJSONArray("progs");
                    progs[k] = pl == null ? "" : pl.toString();
                    urls[k] = arr.getJSONObject(k).getString("url");
                    titles[k] = arr.getJSONObject(k).optString("title");
                    ids[k] = arr.getJSONObject(k).optString("id");
                    JSONObject full = arr.getJSONObject(k).optJSONObject("item");
                    items[k] = full == null ? "" : full.toString();   // lets the player add it to the favorites
                }
                Intent i = new Intent(MainActivity.this, PlayerActivity.class);
                i.putExtra("urls", urls);
                i.putExtra("titles", titles);
                i.putExtra("ids", ids);
                i.putExtra("items", items);
                i.putExtra("progs", progs);
                i.putExtra("start", start);
                i.putExtra("single", single);
                startActivity(i);
                return true;
            } catch (Exception ignored) {
                // malformed list from the page: nothing to play
                return false;
            }
        }

        // ---- kids timer (state and rules live in TimerStore; the page only shows the lock screen) ----

        @JavascriptInterface
        public String timerStatus() {
            TimerStore.Status st = TimerStore.of(MainActivity.this).status();
            return "{\"pinSet\":" + st.pinSet + ",\"active\":" + st.active + ",\"finishEpisode\":" + st.finishEpisode
                    + ",\"locked\":" + st.locked + ",\"remainingMs\":" + st.remainingMs
                    + ",\"unlockInMs\":" + st.unlockInMs + "}";
        }

        /** Ends a running timer or releases the lock. Returns {"ok":bool,"waitSec":n}. */
        @JavascriptInterface
        public String timerUnlock(String pin) {
            return result(TimerStore.of(MainActivity.this).unlock(pin));
        }

        private String result(TimerStore.Result r) {
            return "{\"ok\":" + r.ok + ",\"waitSec\":" + (r.waitMs + 999) / 1000 + "}";
        }

        /** Persistent key/value storage (favorites, playlist, saved searches, settings). */
        @JavascriptInterface
        public String getStore(String key) {
            return getSharedPreferences("store", MODE_PRIVATE).getString(key, "");
        }

        @JavascriptInterface
        public void setStore(String key, String value) {
            getSharedPreferences("store", MODE_PRIVATE).edit().putString(key, value).apply();
        }

        /** WebView does not raise the keyboard for an input that was read-only a moment ago. */
        @JavascriptInterface
        public void showKeyboard() {
            runOnUiThread(() -> {
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                imm.showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT);
            });
        }

        /** Cached preview URL for an item id, or "". */
        @JavascriptInterface
        public String thumbCached(String id) {
            return getSharedPreferences("thumbs", MODE_PRIVATE).getString(id, "");
        }

        /** Looks up the preview image of a broadcaster page; answers {"u": url} (empty url = none found). */
        @JavascriptInterface
        public void thumb(String id, String pageUrl, String callbackId) {
            thumbPool.execute(() -> {
                String url = "";
                try {
                    url = Preview.fetch(pageUrl);
                } catch (Exception ignored) {
                    // offline, blocked, timeout: the tile just shows its title
                }
                if (!url.isEmpty()) {
                    SharedPreferences p = getSharedPreferences("thumbs", MODE_PRIVATE);
                    SharedPreferences.Editor e = p.edit();
                    if (p.getAll().size() >= THUMB_CACHE_MAX) e.clear();   // simple bound, refills on demand
                    e.putString(id, url).apply();
                }
                deliver(callbackId, "{\"u\":" + JSONObject.quote(url) + "}");
            });
        }

        /** What is on now and next; source "ard" (ARD program API) or "xmltv" (ZDF family, KiKA). Answers {"ch": {...}} (see Epg). */
        @JavascriptInterface
        public void epg(String callbackId, String source) {
            epgPool.execute(() -> {
                long now = System.currentTimeMillis();
                try {
                    org.json.JSONObject out;
                    if ("ard".equals(source)) {
                        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US);
                        f.setTimeZone(java.util.TimeZone.getTimeZone("Europe/Berlin"));
                        String day = f.format(new java.util.Date(now - 6 * 3600_000L));   // the ARD program day starts at 05:30
                        out = Epg.nowAndNext(fetchText("https://programm-api.ard.de/program/api/program?day=" + day), now);
                    } else {
                        out = Epg.toJson(xmltvCache(now), now);
                    }
                    deliver(callbackId, "{\"ch\":" + out + "}");
                } catch (Exception e) {
                    deliver(callbackId, "{\"err\":" + JSONObject.quote(String.valueOf(e.getMessage())) + "}");
                }
            });
        }

        /** Saves a video file into the public Downloads folder; the system shows progress and result. */
        @JavascriptInterface
        public void download(String url, String name) {
            runOnUiThread(() -> startDownload(url, name));
        }

        @JavascriptInterface
        public void exit() {
            runOnUiThread(MainActivity.this::finish);
        }
    }
}
