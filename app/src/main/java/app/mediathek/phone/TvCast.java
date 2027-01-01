package app.mediathek.phone;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import android.os.Looper;
import android.widget.EditText;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** Sends the running video to our TV app (see CastProtocol there); Google Cast if no such TV answers. */
final class TvCast {
    private static final long SEARCH_MS = 3000;

    private final Activity activity;
    private final JSONObject request;
    private final Runnable done;   // the TV plays now
    private final Handler handler = new Handler(Looper.getMainLooper());

    private TvCast(Activity activity, JSONObject request, Runnable done) {
        this.activity = activity;
        this.request = request;
        this.done = done;
    }

    static void start(Activity activity, JSONObject request, Runnable done) {
        new TvCast(activity, request, done).search();
    }

    private interface OnFound {
        void found(NsdManager nsd, List<NsdServiceInfo> devices);
    }

    private interface OnResolved {
        void resolved(NsdServiceInfo device);
    }

    /** Collects the devices of one service type for a few seconds. */
    private void discover(String type, OnFound then) {
        final NsdManager nsd = (NsdManager) activity.getApplicationContext().getSystemService(Context.NSD_SERVICE);
        final List<NsdServiceInfo> found = new ArrayList<>();
        final NsdManager.DiscoveryListener listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onStartDiscoveryFailed(String t, int error) { }
            @Override public void onStopDiscoveryFailed(String t, int error) { }
            @Override public void onServiceLost(NsdServiceInfo info) { }
            @Override public void onServiceFound(NsdServiceInfo info) {
                handler.post(() -> {   // one TV can be reported once per network interface
                    for (NsdServiceInfo f : found) if (f.getServiceName().equals(info.getServiceName())) return;
                    found.add(info);
                });
            }
        };
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener);
        handler.postDelayed(() -> {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (IllegalArgumentException ignored) {
                // discovery never started
            }
            if (!gone()) then.found(nsd, found);
        }, SEARCH_MS);
    }

    private void search() {
        toast("Suche Fernseher …");
        discover("_mediathek._tcp.", (nsd, found) -> {
            if (found.isEmpty()) googleCast();
            else if (found.size() == 1) resolve(nsd, found.get(0), tv -> send(tv, null));
            else choose("Auf welchem Fernseher?", null, nsd, found, tv -> send(tv, null));
        });
    }

    private void choose(String title, String hint, NsdManager nsd, List<NsdServiceInfo> devices, OnResolved then) {
        String[] names = new String[devices.size()];
        // Cast devices announce "Model-Name-<32 hex digits>"
        for (int i = 0; i < names.length; i++) {
            names[i] = devices.get(i).getServiceName().replaceAll("-[0-9a-f]{32}$", "").replace('-', ' ');
        }
        // a dialog cannot have both a message and a list, so the hint is part of the title view
        android.widget.TextView head = new android.widget.TextView(activity);
        head.setText(title);
        head.setTextSize(20);
        if (hint != null) {
            android.text.SpannableString text = new android.text.SpannableString(title + "\n" + hint);
            text.setSpan(new android.text.style.RelativeSizeSpan(0.7f), title.length(), text.length(), 0);
            head.setText(text);
        }
        int pad = (int) (24 * activity.getResources().getDisplayMetrics().density);
        head.setPadding(pad, pad * 3 / 4, pad, pad / 4);
        new AlertDialog.Builder(activity).setCustomTitle(head)
                .setItems(names, (d, w) -> resolve(nsd, devices.get(w), then))
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    private void resolve(NsdManager nsd, NsdServiceInfo info, OnResolved then) {
        nsd.resolveService(info, new NsdManager.ResolveListener() {
            @Override public void onResolveFailed(NsdServiceInfo i, int error) {
                handler.post(() -> toast("Der Fernseher ist nicht erreichbar."));
            }
            @Override public void onServiceResolved(NsdServiceInfo i) {
                handler.post(() -> {
                    if (!gone()) then.resolved(i);
                });
            }
        });
    }

    private void send(NsdServiceInfo tv, String code) {
        if (gone()) return;
        final SharedPreferences tokens = activity.getSharedPreferences("cast", Context.MODE_PRIVATE);
        final String line;
        try {
            request.put("token", tokens.getString(tv.getServiceName(), ""));
            request.put("code", code);   // null removes it
            line = request + "\n";
        } catch (JSONException e) {
            return;   // only thrown for NaN numbers
        }
        new Thread(() -> {
            JSONObject answer = null;
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(tv.getHost(), tv.getPort()), 4000);
                s.setSoTimeout(6000);
                s.getOutputStream().write(line.getBytes(StandardCharsets.UTF_8));
                String in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8)).readLine();
                if (in != null) answer = new JSONObject(in);
            } catch (Exception ignored) {
                // TV gone or not answering: handled below
            }
            final JSONObject a = answer;
            handler.post(() -> {
                if (gone()) return;
                if (a == null) { googleCast(); return; }
                if (a.has("token")) tokens.edit().putString(tv.getServiceName(), a.optString("token")).apply();
                String err = a.optString("err");
                if (a.optBoolean("ok")) {
                    toast("Läuft jetzt auf dem Fernseher");
                    done.run();
                } else if (err.equals("pair")) askCode(tv, code != null);
                // a locked TV must stay locked: no Google Cast here
                else if (err.equals("locked")) toast("Der Fernseher ist durch den Timer gesperrt.");
                else toast("Der Fernseher konnte das Video nicht übernehmen.");
            });
        }).start();
    }

    private void askCode(NsdServiceInfo tv, boolean wrong) {
        final EditText in = new EditText(activity);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        // the player is landscape only; typing the code may also happen in portrait
        final int landscape = activity.getRequestedOrientation();
        activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER);
        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(wrong ? "Falscher Code" : "Fernseher koppeln")
                .setMessage("Gib den Code ein, den der Fernseher anzeigt.")
                .setView(in)
                .setPositiveButton("Koppeln", (d, w) -> send(tv, in.getText().toString().trim()))
                .setNegativeButton("Abbrechen", null)
                .create();
        dialog.setOnDismissListener(d -> activity.setRequestedOrientation(landscape));
        dialog.show();
    }

    /** Fallback for TVs without our app open: Google Cast, spoken by CastV2 itself. */
    private void googleCast() {
        if (gone()) return;
        discover("_googlecast._tcp.", (nsd, found) -> {
            if (found.isEmpty()) toast("Kein Fernseher gefunden.");
            else choose("Mit Google Cast abspielen auf", "Tipp: Öffne vorher die MediathekView-App auf dem Fernseher. "
                    + "Dann übernimmt sie die Wiedergabe, mit allen Einstellungen einschließlich Kinder-Timer.",
                    nsd, found, this::playOnCast);
        });
    }

    private void playOnCast(NsdServiceInfo device) {
        toast("Verbinde …");
        new Thread(() -> {
            boolean ok = false;
            try {
                ok = CastV2.play(device.getHost().getHostAddress(), device.getPort(), request);
            } catch (Exception ignored) {
                // device gone or speaking something else: reported below
            }
            final boolean playing = ok;
            handler.post(() -> {
                if (gone()) return;
                if (playing) {
                    toast("Läuft jetzt auf dem Fernseher");
                    done.run();
                } else toast("Der Fernseher konnte das Video nicht abspielen.");
            });
        }).start();
    }

    private boolean gone() {
        return activity.isFinishing() || activity.isDestroyed();
    }

    private void toast(String text) {
        Toast.makeText(activity, text, Toast.LENGTH_SHORT).show();
    }
}
