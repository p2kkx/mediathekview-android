package app.mediathek.phone;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.mediarouter.media.MediaRouteSelector;
import androidx.mediarouter.media.MediaRouter;

import com.google.android.gms.cast.CastMediaControlIntent;
import com.google.android.gms.cast.MediaInfo;
import com.google.android.gms.cast.MediaLoadRequestData;
import com.google.android.gms.cast.MediaMetadata;
import com.google.android.gms.cast.MediaQueueData;
import com.google.android.gms.cast.MediaQueueItem;
import com.google.android.gms.cast.framework.CastContext;
import com.google.android.gms.cast.framework.CastSession;
import com.google.android.gms.cast.framework.SessionManager;
import com.google.android.gms.cast.framework.SessionManagerListener;
import com.google.android.gms.cast.framework.media.RemoteMediaClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Fallback for TVs without our app: Google's default receiver plays the video addresses. */
final class GoogleCast {
    private static final long SEARCH_MS = 4000;

    static void start(Activity activity, JSONObject request, Runnable done) {
        final CastContext context;
        try {
            context = CastContext.getSharedInstance(activity);
        } catch (RuntimeException e) {   // no or too old Play services
            toast(activity, "Kein Fernseher gefunden (Google Cast ist auf diesem Handy nicht verfügbar).");
            return;
        }
        final SessionManager sessions = context.getSessionManager();
        CastSession current = sessions.getCurrentCastSession();
        if (current != null && current.isConnected()) {
            load(activity, current, request, done);
            return;
        }
        final MediaRouter router = MediaRouter.getInstance(activity);
        final MediaRouteSelector selector = new MediaRouteSelector.Builder().addControlCategory(
                CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)).build();
        final MediaRouter.Callback search = new MediaRouter.Callback() { };
        router.addCallback(selector, search, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY);
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            router.removeCallback(search);
            if (activity.isFinishing() || activity.isDestroyed()) return;
            List<MediaRouter.RouteInfo> routes = new ArrayList<>();
            for (MediaRouter.RouteInfo r : router.getRoutes()) {
                if (!r.isDefault() && r.matchesSelector(selector)) routes.add(r);
            }
            if (routes.isEmpty()) {
                toast(activity, "Kein Fernseher gefunden. Am TV die MediathekView-App öffnen.");
                return;
            }
            String[] names = new String[routes.size()];
            for (int i = 0; i < names.length; i++) names[i] = routes.get(i).getName();
            new AlertDialog.Builder(activity).setTitle("Mit Google Cast abspielen auf")
                    .setItems(names, (d, w) -> {
                        sessions.addSessionManagerListener(new Starting(activity, sessions, request, done), CastSession.class);
                        router.selectRoute(routes.get(w));
                    })
                    .setNegativeButton("Abbrechen", null)
                    .show();
        }, SEARCH_MS);
    }

    private static void load(Activity activity, CastSession session, JSONObject request, Runnable done) {
        RemoteMediaClient client = session.getRemoteMediaClient();
        JSONArray urls = request.optJSONArray("urls"), titles = request.optJSONArray("titles");
        if (client == null || urls == null) return;
        List<MediaQueueItem> items = new ArrayList<>();
        for (int i = 0; i < urls.length(); i++) {
            String url = urls.optString(i);
            MediaMetadata meta = new MediaMetadata(MediaMetadata.MEDIA_TYPE_GENERIC);
            if (titles != null) meta.putString(MediaMetadata.KEY_TITLE, titles.optString(i));
            MediaInfo info = new MediaInfo.Builder(url)
                    .setContentType(url.contains(".m3u8") ? "application/x-mpegURL" : "video/mp4")
                    .setStreamType(url.contains(".m3u8") ? MediaInfo.STREAM_TYPE_LIVE : MediaInfo.STREAM_TYPE_BUFFERED)
                    .setMetadata(meta)
                    .build();
            items.add(new MediaQueueItem.Builder(info).build());
        }
        // "single": only the picked video, as on the phone without autoplay
        int start = request.optInt("start");
        if (request.optBoolean("single")) {
            items = items.subList(start, start + 1);
            start = 0;
        }
        client.load(new MediaLoadRequestData.Builder()
                .setQueueData(new MediaQueueData.Builder().setItems(items).setStartIndex(start)
                        .setStartTime(request.optLong("pos")).build())
                .setCurrentTime(request.optLong("pos"))
                .build()
        ).setResultCallback(result -> {
            if (result.getStatus().isSuccess()) {
                toast(activity, "Läuft jetzt auf dem Fernseher");
                done.run();
            } else {
                toast(activity, "Der Fernseher kann dieses Video nicht abspielen.");
            }
        });
    }

    private static void toast(Activity activity, String text) {
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }

    /** Loads the video once the session of the chosen TV is up, then stops listening. */
    private static final class Starting implements SessionManagerListener<CastSession> {
        private final Activity activity;
        private final SessionManager sessions;
        private final JSONObject request;
        private final Runnable done;

        Starting(Activity activity, SessionManager sessions, JSONObject request, Runnable done) {
            this.activity = activity;
            this.sessions = sessions;
            this.request = request;
            this.done = done;
        }

        @Override public void onSessionStarted(CastSession s, String id) {
            sessions.removeSessionManagerListener(this, CastSession.class);
            load(activity, s, request, done);
        }
        @Override public void onSessionStartFailed(CastSession s, int error) {
            sessions.removeSessionManagerListener(this, CastSession.class);
            toast(activity, "Verbindung zum Fernseher fehlgeschlagen.");
        }
        @Override public void onSessionStarting(CastSession s) { }
        @Override public void onSessionEnding(CastSession s) { }
        @Override public void onSessionEnded(CastSession s, int error) { }
        @Override public void onSessionResuming(CastSession s, String id) { }
        @Override public void onSessionResumed(CastSession s, boolean wasSuspended) { }
        @Override public void onSessionResumeFailed(CastSession s, int error) { }
        @Override public void onSessionSuspended(CastSession s, int reason) { }
    }
}
