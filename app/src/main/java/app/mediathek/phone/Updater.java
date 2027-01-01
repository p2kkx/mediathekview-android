package app.mediathek.phone;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Looks for a newer GitHub release, shows what changed and installs it. Android asks the user to confirm. */
final class Updater {
    private static final String LATEST = "https://api.github.com/repos/p2kkx/mediathekview-android/releases/latest";
    private static final String STATUS = "app.mediathek.phone.INSTALL_STATUS";

    static final class Update {
        String version, apkUrl, changelog;
    }

    static void check(Activity activity) {
        final String installed;
        try {
            // debug builds are a separate app, the release APK would not update them
            if (activity.getPackageName().endsWith(".dev")) return;
            installed = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
        } catch (android.content.pm.PackageManager.NameNotFoundException e) {
            return;
        }
        new Thread(() -> {
            try {
                ByteArrayOutputStream json = new ByteArrayOutputStream();
                download(LATEST, json);
                Update u = newer(json.toString("UTF-8"), installed);
                if (u != null) activity.runOnUiThread(() -> offer(activity, u));
            } catch (IOException | JSONException ignored) {
                // offline or GitHub unreachable: the next start asks again
            }
        }).start();
    }

    /** The latest release if it is newer than the installed version and has an APK, else null. */
    static Update newer(String release, String installed) throws JSONException {
        JSONObject r = new JSONObject(release);
        String version = r.optString("tag_name").replaceFirst("^v", "");
        JSONArray assets = r.optJSONArray("assets");
        if (compare(version, installed) <= 0) return null;
        for (int i = 0; assets != null && i < assets.length(); i++) {
            String url = assets.getJSONObject(i).optString("browser_download_url");
            if (url.startsWith("https://") && url.endsWith(".apk")) {
                Update u = new Update();
                u.version = version;
                u.apkUrl = url;
                u.changelog = r.optString("body").replace("\r", "").trim();
                return u;
            }
        }
        return null;
    }

    /** Compares dotted version numbers; anything unreadable counts as 0. */
    static int compare(String a, String b) {
        String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = number(x, i), q = number(y, i);
            if (p != q) return p < q ? -1 : 1;
        }
        return 0;
    }

    private static int number(String[] parts, int i) {
        try {
            return i < parts.length ? Integer.parseInt(parts[i]) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void offer(Activity activity, Update u) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (TimerStore.of(activity).status().locked) return;   // kids timer lock: nothing else on screen
        new AlertDialog.Builder(activity)
                .setTitle("Update auf Version " + u.version)
                .setMessage(u.changelog)
                .setPositiveButton("Aktualisieren", (d, w) -> {
                    toast(activity, "Update wird geladen …");
                    new Thread(() -> install(activity, u)).start();
                })
                .setNegativeButton("Später", null)
                .show();
    }

    /** Streams the APK into an install session; Android only accepts it with our own signature. */
    private static void install(Activity activity, Update u) {
        Context app = activity.getApplicationContext();
        try {
            PackageInstaller installer = app.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(app.getPackageName());
            int id = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(id)) {
                try (OutputStream out = session.openWrite("update.apk", 0, -1)) {
                    download(u.apkUrl, out);
                    session.fsync(out);
                } catch (IOException e) {
                    session.abandon();
                    throw e;
                }
                listen(app);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                session.commit(PendingIntent.getBroadcast(app, id, new Intent(STATUS).setPackage(app.getPackageName()), flags)
                        .getIntentSender());
            }
        } catch (IOException | RuntimeException e) {
            activity.runOnUiThread(() -> toast(app, "Update fehlgeschlagen."));
        }
    }

    private static BroadcastReceiver receiver;

    private static synchronized void listen(Context app) {
        if (receiver != null) return;
        receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                    Intent confirm = i.getParcelableExtra(Intent.EXTRA_INTENT);
                    if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } else if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
                    toast(c, "Update fehlgeschlagen.");
                }
            }
        };
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, new IntentFilter(STATUS), Context.RECEIVER_NOT_EXPORTED);
        else app.registerReceiver(receiver, new IntentFilter(STATUS));
    }

    private static void download(String url, OutputStream out) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent", "MediathekView");
        try (InputStream in = c.getInputStream()) {
            byte[] buf = new byte[16384];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        } finally {
            c.disconnect();
        }
    }

    private static void toast(Context c, String text) {
        Toast.makeText(c, text, Toast.LENGTH_LONG).show();
    }
}
