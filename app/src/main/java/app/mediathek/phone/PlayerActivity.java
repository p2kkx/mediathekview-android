package app.mediathek.phone;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Toast;

import androidx.media3.common.C;
import androidx.media3.common.ForwardingPlayer;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.PlayerView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Fullscreen ExoPlayer for one or many items; records how far each item was watched. */
public class PlayerActivity extends Activity {
    private static final long SAVE_INTERVAL_MS = 5000;
    private static final long CONTROLS_IDLE_MS = 5000;
    private static final int[] DURATIONS = {10, 15, 20, 30, 45, 60, 90, 120};

    private ExoPlayer player;
    private Player forwarding;
    private PlayerView view;
    private String[] ids;
    private String[] items;   // full item JSON per entry, for adding favorites
    private long[] durations;
    // kids timer
    private TimerStore timer;
    private boolean timerActive, finishAtEnd, exhausted, warned;
    private int finishingIndex = -1;
    private long lastTick;
    private Button closeButton, timerButton, lastEpisodeButton, favoriteButton, subsButton, autoplayButton, castButton, pinButton;
    private boolean single;      // started from one entry of a list: stop after it unless autoplay is on
    private boolean autoplay;    // remembered in prefs "player"
    /** One show of the live program (epoch milliseconds). */
    private static final class Show {
        long b, e;
        String title, sub, desc;
    }

    // Jumps land this much before the planned start of a show (0 = exactly on the scheduled time).
    private static final long LEAD_MS = 0;

    private List<Show>[] progs;   // live: the shows around now per item, null = unknown
    private android.widget.TextView infoView;   // top overlay: name, time and info of the show being watched
    private boolean subsOff = true;   // remembered in prefs "player"
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable saver = new Runnable() {
        @Override
        public void run() {
            if (player != null) {
                saveProgress(player.getCurrentMediaItemIndex(), player.getCurrentPosition());
                handler.postDelayed(this, SAVE_INTERVAL_MS);
            }
        }
    };

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            long now = SystemClock.elapsedRealtime();
            long delta = now - lastTick;
            lastTick = now;
            // Only real playback time counts: paused or buffering costs nothing.
            if (timerActive && !exhausted && player != null && player.isPlaying()) {
                if (timer.consume(delta)) {
                    onBudgetExhausted();
                } else if (!warned && timer.status().remainingMs <= 60_000) {
                    warned = true;
                    Toast.makeText(PlayerActivity.this, "Noch eine Minute", Toast.LENGTH_LONG).show();
                }
            }
            if (view != null && view.isControllerFullyVisible()) updateInfo();
            handler.postDelayed(this, 1000);
        }
    };

    // Controls must not stay on screen just because a button has focus: hide after a quiet period.
    private final Runnable idleHide = new Runnable() {
        @Override
        public void run() {
            if (view.isControllerFullyVisible()) {
                view.hideController();
                view.requestFocus();   // take the focus off the (now hidden) buttons
            }
        }
    };

    private void markActivity() {
        handler.removeCallbacks(idleHide);
        handler.postDelayed(idleHide, CONTROLS_IDLE_MS);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_PROG_YELLOW) {   // yellow remote key
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) lockAfterThisEpisode();
            return true;
        }
        if (event.getKeyCode() == KeyEvent.KEYCODE_PROG_GREEN) {   // green remote key
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) addCurrentToFavorites();
            return true;
        }
        markActivity();
        return super.dispatchKeyEvent(event);
    }

    /** Puts the running show into the favorites list the page shows (same storage). */
    private void addCurrentToFavorites() {
        if (player == null) return;
        int idx = player.getCurrentMediaItemIndex();
        if (items == null || idx < 0 || idx >= items.length || items[idx].isEmpty()) {
            Toast.makeText(this, "Diese Sendung kann nicht als Favorit gemerkt werden.", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            SharedPreferences prefs = getSharedPreferences("store", MODE_PRIVATE);
            String updated = Favorites.add(prefs.getString("favs", ""), items[idx]);
            if (updated == null) {
                Toast.makeText(this, "★ Ist schon in den Favoriten", Toast.LENGTH_SHORT).show();
                return;
            }
            prefs.edit().putString("favs", updated).apply();
            Toast.makeText(this, "★ Zu Favoriten hinzugefügt", Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Favorit konnte nicht gespeichert werden.", Toast.LENGTH_SHORT).show();
        }
    }

    /** Only the running episode may be finished, then the app is locked (with or without a timer). */
    private void lockAfterThisEpisode() {
        if (player == null) return;
        if (exhausted && finishAtEnd) {
            Toast.makeText(this, "Nach dieser Folge ist bereits gesperrt.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (!timer.status().pinSet) {
            newPin(this::lockAfterThisEpisode);
            return;
        }
        if (!timer.lockNow()) return;
        timerActive = false;     // the lock replaces a running timer
        exhausted = true;
        finishAtEnd = true;
        finishingIndex = player.getCurrentMediaItemIndex();
        player.setPauseAtEndOfMediaItems(true);
        Toast.makeText(this, "Nach dieser Folge ist gesperrt.", Toast.LENGTH_LONG).show();
        updateButtons();
    }

    /** Timer button: no PIN yet = set one, timer running = end it with the PIN, else choose the minutes and start. */
    private void onTimerButton() {
        TimerStore.Status st = timer.status();
        if (st.locked || exhausted) return;
        if (!st.pinSet) newPin(this::onTimerButton);
        else if (st.active) stopTimer();
        else timerDialog();
    }

    /** Minutes and "finish the episode" are remembered in "store"/"tprefs" (the page kept them there before). */
    private JSONObject tprefs() {
        try {
            String raw = getSharedPreferences("store", MODE_PRIVATE).getString("tprefs", "");
            if (!raw.isEmpty()) return new JSONObject(raw);
        } catch (Exception ignored) {
            // unreadable settings: defaults
        }
        return new JSONObject();
    }

    private void saveTprefs(int min, boolean finish) {
        try {
            getSharedPreferences("store", MODE_PRIVATE).edit()
                    .putString("tprefs", tprefs().put("min", min).put("finish", finish).toString()).apply();
        } catch (Exception ignored) {
            // JSONObject.put only throws for NaN keys/values
        }
    }

    private void timerDialog() {
        JSONObject p = tprefs();
        final int min = p.optInt("min", 30);
        final boolean finish = p.optBoolean("finish", true);
        final int n = DURATIONS.length;
        String[] labels = new String[n + 2];
        for (int i = 0; i < n; i++) labels[i] = "▶ " + DURATIONS[i] + " min" + (DURATIONS[i] == min ? "  (zuletzt)" : "");
        labels[n] = "Laufende Folge danach zu Ende schauen: " + (finish ? "Ja" : "Nein");
        labels[n + 1] = "PIN ändern";
        new android.app.AlertDialog.Builder(this)
                .setTitle("Timer starten: wie lange darf geschaut werden?")
                .setItems(labels, (d, w) -> {
                    if (w < n) {
                        saveTprefs(DURATIONS[w], finish);
                        startTimer(DURATIONS[w], finish);
                    } else if (w == n) {
                        saveTprefs(min, !finish);
                        timerDialog();
                    } else {
                        changePin();
                    }
                })
                .setNegativeButton("Abbrechen", null)
                .show();
    }

    private void startTimer(int min, boolean finish) {
        if (timer.start(min * 60_000L, finish)) {
            timerActive = true;
            finishAtEnd = finish;
            warned = false;
            lastTick = SystemClock.elapsedRealtime();
            Toast.makeText(this, "Timer gestartet: " + min + " min", Toast.LENGTH_LONG).show();
        }
        updateButtons();
    }

    private void stopTimer() {
        askPin("Timer beenden", "Noch " + minutes(timer.status().remainingMs) + " min. PIN zum Beenden:", pin -> {
            TimerStore.Result r = timer.unlock(pin);
            if (r.ok) {
                timerActive = false;
                Toast.makeText(this, "Timer beendet", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, pinError(r), Toast.LENGTH_LONG).show();
            }
            updateButtons();
        });
    }

    private void changePin() {
        askPin("Aktuelle PIN", null, oldPin -> askPin("Neue PIN", "4 Ziffern", newPin -> {
            TimerStore.Result r = timer.changePin(oldPin, newPin);
            Toast.makeText(this, r.ok ? "PIN geändert." : pinError(r) + " Nichts wurde geändert.", Toast.LENGTH_LONG).show();
        }));
    }

    private void newPin(final Runnable then) {
        askPin("Neue PIN festlegen", "4 Ziffern. Damit wird der Timer beendet und die Sperre aufgehoben.", p1 ->
                askPin("PIN wiederholen", null, p2 -> {
                    if (p1.equals(p2) && timer.setPin(p1)) then.run();
                    else Toast.makeText(this, "Die PINs stimmten nicht überein. Nichts wurde geändert.", Toast.LENGTH_LONG).show();
                }));
    }

    private static String pinError(TimerStore.Result r) {
        return r.waitMs > 0 ? "Zu viele Versuche. Bitte " + (r.waitMs + 999) / 1000 + " s warten." : "Falsche PIN.";
    }

    private interface PinListener {
        void onPin(String pin);
    }

    /** 4-digit PIN entry; the remote's number keys type into it, the fourth digit confirms. */
    private void askPin(String title, String msg, final PinListener onPin) {
        final android.widget.EditText in = new android.widget.EditText(this);
        in.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        in.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(4)});
        in.setGravity(Gravity.CENTER);
        in.setTextSize(28);
        final android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setView(in)
                .setNegativeButton("Abbrechen", null)
                .create();
        in.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence c, int a, int b, int d) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                if (e.length() == 4 && dlg.isShowing()) {
                    dlg.dismiss();
                    onPin.onPin(e.toString());
                }
            }
        });
        dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        dlg.show();
        in.requestFocus();
    }

    private static long minutes(long ms) {
        return Math.max(1, (ms + 59_999) / 60_000);
    }

    private void updateButtons() {
        if (timerButton == null || timer == null) return;
        TimerStore.Status st = timer.status();
        timerButton.setText(st.active ? minutes(st.remainingMs) + " min" : "");
        describe(timerButton, st.active ? "Timer beenden" : "Timer starten");
        tint(timerButton, st.active);
        timerButton.setEnabled(!st.locked);
        lastEpisodeButton.setEnabled(!(exhausted && finishAtEnd));
        describe(pinButton, isPinned() ? "App lösen" : "App anpinnen");
        tint(pinButton, isPinned());
    }

    private boolean isPinned() {
        android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
        if (android.os.Build.VERSION.SDK_INT < 23) return am.isInLockTaskMode();
        return am.getLockTaskModeState() != android.app.ActivityManager.LOCK_TASK_MODE_NONE;
    }

    /** Android screen pinning; the system asks for confirmation, so the icon follows on the next focus change. */
    private void togglePin() {
        if (isPinned()) stopLockTask();
        else startLockTask();
        updateButtons();
    }

    /** Label for screen readers and, on Android 8+, the tooltip shown when holding the button. */
    private static void describe(Button b, String text) {
        b.setContentDescription(text);
        if (android.os.Build.VERSION.SDK_INT >= 26) b.setTooltipText(text);
    }

    /** Orange icon = switched on. */
    private static void tint(Button b, boolean on) {
        b.getCompoundDrawables()[0].mutate().setTint(on ? Color.rgb(255, 107, 0) : Color.WHITE);
    }

    private Button controlButton(int icon, String description, final Runnable onClick) {
        final float d = getResources().getDisplayMetrics().density;
        final GradientDrawable normal = new GradientDrawable();
        normal.setColor(Color.argb(150, 20, 28, 38));
        normal.setCornerRadius(8 * d);
        final GradientDrawable focused = new GradientDrawable();
        focused.setColor(Color.rgb(255, 107, 0));
        focused.setCornerRadius(8 * d);
        focused.setStroke((int) (2 * d), Color.rgb(255, 107, 0));
        final Button b = new Button(this);
        b.setCompoundDrawablesWithIntrinsicBounds(icon, 0, 0, 0);
        describe(b, description);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(14);
        b.setPadding((int) (10 * d), (int) (8 * d), (int) (10 * d), (int) (8 * d));
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setBackground(normal);
        b.setFocusable(true);
        b.setOnFocusChangeListener((v, has) -> b.setBackground(has ? focused : normal));
        b.setOnClickListener(v -> onClick.run());
        return b;
    }

    /** Wall-clock time of what is on screen right now (live streams). */
    private long playbackTimeMs() {
        androidx.media3.common.Timeline tl = player.getCurrentTimeline();
        if (!tl.isEmpty()) {
            androidx.media3.common.Timeline.Window w = tl.getWindow(player.getCurrentMediaItemIndex(),
                    new androidx.media3.common.Timeline.Window());
            if (w.windowStartTimeMs != C.TIME_UNSET) return w.windowStartTimeMs + player.getCurrentPosition();
        }
        long off = player.getCurrentLiveOffset();
        return System.currentTimeMillis() - (off == C.TIME_UNSET ? 0 : off);
    }

    /** Playback time plus the lead, but never later than now (the live edge must not count as the next show). */
    private long effectiveTimeMs() {
        return Math.min(playbackTimeMs() + LEAD_MS, System.currentTimeMillis());
    }

    /** Index of the show that contains time t (the last one that began before t), or -1. */
    private static int showAt(List<Show> l, long t) {
        int found = -1;
        for (int i = 0; i < l.size(); i++) if (l.get(i).b <= t) found = i;
        return found;
    }

    private void seekToTime(long t) {
        long target = player.getCurrentPosition() + (t - playbackTimeMs());
        android.util.Log.d("live", "seek to " + clock(t) + " now playing " + clock(playbackTimeMs()) + " offset " + player.getCurrentLiveOffset());
        if (target < 0) {
            Toast.makeText(this, "Weiter zurück hat der Sender nicht gespeichert", Toast.LENGTH_SHORT).show();
            target = 0;
        }
        player.seekTo(target);
        updateInfo();
        view.showController();
    }

    private static String clock(long ms) {
        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("HH:mm", java.util.Locale.GERMANY);
        return f.format(new java.util.Date(ms));
    }

    /** Fills the top overlay with the show that is on screen (live streams with a known program). */
    private void updateInfo() {
        if (infoView == null || player == null) return;
        int idx = player.getCurrentMediaItemIndex();
        List<Show> l = progs != null && idx >= 0 && idx < progs.length ? progs[idx] : null;
        int i = l == null ? -1 : showAt(l, effectiveTimeMs());
        if (i < 0) { infoView.setVisibility(View.GONE); return; }
        Show sh = l.get(i);
        long mins = Math.max(1, (sh.e - sh.b) / 60_000);
        StringBuilder sb = new StringBuilder(sh.title);
        if (!sh.sub.isEmpty() && !sh.sub.equals(sh.title)) sb.append(" – ").append(sh.sub);
        sb.append("\n").append(clock(sh.b)).append("–").append(clock(sh.e)).append(" · ").append(mins).append(" min");
        long off = player.getCurrentLiveOffset();
        if (off != C.TIME_UNSET && off < 20_000) sb.append(" · live");
        if (!sh.desc.isEmpty()) sb.append("\n").append(sh.desc);
        infoView.setText(sb.toString());
        infoView.setVisibility(view.isControllerFullyVisible() ? View.VISIBLE : View.GONE);
    }

    private void buildInfoView() {
        final float d = getResources().getDisplayMetrics().density;
        infoView = new android.widget.TextView(this);
        infoView.setTextColor(Color.WHITE);
        infoView.setTextSize(15);
        infoView.setMaxLines(5);
        infoView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        infoView.setPadding((int) (14 * d), (int) (10 * d), (int) (14 * d), (int) (10 * d));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(190, 10, 16, 22));
        bg.setCornerRadius(10 * d);
        infoView.setBackground(bg);
        infoView.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                (int) (560 * d), ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.setMargins((int) (24 * d), (int) (20 * d), 0, 0);
        view.getOverlayFrameLayout().addView(infoView, lp);
    }

    /** Orange background on the focused standard control (play, skip, 5 s back/forward, settings, ...). */
    private void highlightControls() {
        final float d = getResources().getDisplayMetrics().density;
        int[] ids = {androidx.media3.ui.R.id.exo_play_pause, androidx.media3.ui.R.id.exo_rew, androidx.media3.ui.R.id.exo_ffwd,
                androidx.media3.ui.R.id.exo_prev, androidx.media3.ui.R.id.exo_next, androidx.media3.ui.R.id.exo_settings,
                androidx.media3.ui.R.id.exo_subtitle, androidx.media3.ui.R.id.exo_repeat_toggle, androidx.media3.ui.R.id.exo_shuffle,
                androidx.media3.ui.R.id.exo_rew_with_amount, androidx.media3.ui.R.id.exo_ffwd_with_amount};
        for (int id : ids) {
            final View v = view.findViewById(id);
            if (v == null) continue;
            final android.graphics.drawable.Drawable original = v.getBackground();
            final GradientDrawable on = new GradientDrawable();
            on.setColor(Color.rgb(255, 107, 0));
            on.setCornerRadius(10 * d);
            v.setOnFocusChangeListener((x, has) -> x.setBackground(has ? on : original));
        }
        View bar = view.findViewById(androidx.media3.ui.R.id.exo_progress);
        if (bar instanceof DefaultTimeBar) {
            ((DefaultTimeBar) bar).setPlayedColor(Color.rgb(255, 107, 0));
            ((DefaultTimeBar) bar).setScrubberColor(Color.rgb(255, 107, 0));
        }
    }

    private void castToTv() {
        if (player == null) return;
        TimerStore.Status st = timer.status();
        if (st.active || st.locked || exhausted) {   // the TV would not count this phone's time
            Toast.makeText(this, "Solange der Timer läuft, kann nicht auf den Fernseher übertragen werden.", Toast.LENGTH_LONG).show();
            return;
        }
        JSONObject request = new JSONObject();
        try {
            for (String key : new String[] {"urls", "titles", "ids", "items", "progs"}) {
                String[] values = getIntent().getStringArrayExtra(key);
                if (values != null) request.put(key, new JSONArray(java.util.Arrays.asList(values)));
            }
            request.put("start", player.getCurrentMediaItemIndex());
            request.put("pos", player.isCurrentMediaItemLive() ? 0 : player.getCurrentPosition());
            request.put("single", single && !autoplay);
            request.put("live", player.isCurrentMediaItemLive());
        } catch (org.json.JSONException e) {
            return;   // only thrown for NaN numbers
        }
        TvCast.start(this, request, this::finish);
    }

    /** Top right, shown and hidden together with the player controls. */
    private void addCloseButton() {
        final float d = getResources().getDisplayMetrics().density;
        closeButton = controlButton(R.drawable.ic_close, "Schließen", this::finish);
        int size = (int) (48 * d);
        closeButton.setPadding((int) (12 * d), 0, (int) (12 * d), 0);
        closeButton.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(size, size, Gravity.TOP | Gravity.END);
        lp.setMargins(0, (int) (16 * d), (int) (16 * d), 0);
        view.getOverlayFrameLayout().addView(closeButton, lp);
    }

    /** No status bar and no navigation bar over the video; a swipe from the edge shows them briefly. */
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {   // also runs after dialogs, which bring the bars back
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus) return;
        updateButtons();
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
    }

    /** Adds our two buttons to the controller bar, left of the settings gear. */
    private void addControlButtons() {
        View gear = view.findViewById(androidx.media3.ui.R.id.exo_settings);
        if (gear == null || !(gear.getParent() instanceof LinearLayout)) return;   // layout changed: skip the extras
        LinearLayout bar = (LinearLayout) gear.getParent();
        final float d = getResources().getDisplayMetrics().density;
        timerButton = controlButton(R.drawable.ic_timer, "Timer starten", this::onTimerButton);
        lastEpisodeButton = controlButton(R.drawable.ic_lock, "Letzte Folge: danach sperren", this::lockAfterThisEpisode);
        favoriteButton = controlButton(R.drawable.ic_star, "Zu Favoriten", this::addCurrentToFavorites);
        subsButton = controlButton(R.drawable.ic_subtitles, "Untertitel", this::toggleSubtitles);
        autoplayButton = controlButton(R.drawable.ic_autoplay, "Autoplay", this::toggleAutoplay);
        autoplayButton.setVisibility(View.GONE);
        updateSubsButton();
        castButton = controlButton(R.drawable.ic_cast, "Auf dem Fernseher abspielen", this::castToTv);
        pinButton = controlButton(R.drawable.ic_pin, "App anpinnen", this::togglePin);
        int at = bar.indexOfChild(gear);
        for (Button b : new Button[] {castButton, autoplayButton, subsButton, favoriteButton, timerButton, lastEpisodeButton, pinButton}) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = Gravity.CENTER_VERTICAL;
            lp.rightMargin = (int) (8 * d);
            bar.addView(b, at++, lp);
        }
    }

    private void toggleAutoplay() {
        autoplay = !autoplay;
        getSharedPreferences("player", MODE_PRIVATE).edit().putBoolean("autoplay", autoplay).apply();
        applyPauseAtEnd();
        updateAutoplayButton();
        Toast.makeText(this, autoplay ? "Autoplay an: danach kommt der nächste Treffer" : "Autoplay aus: nach dieser Sendung ist Schluss",
                Toast.LENGTH_SHORT).show();
    }

    /** Stop at the end of the current item: kids timer ran out (episode may finish) or a single entry without autoplay. */
    private boolean stopAtEnd() {
        return (exhausted && finishAtEnd) || (single && !autoplay);
    }

    private void applyPauseAtEnd() {
        if (player != null) player.setPauseAtEndOfMediaItems(stopAtEnd());
    }

    private void updateSubsButton() {
        if (subsButton == null) return;
        describe(subsButton, subsOff ? "Untertitel an" : "Untertitel aus");
        tint(subsButton, !subsOff);
    }

    private void updateAutoplayButton() {
        if (autoplayButton == null) return;
        describe(autoplayButton, autoplay ? "Autoplay aus" : "Autoplay an");
        tint(autoplayButton, autoplay);
    }

    /** Turns subtitles (all text tracks) off or on and remembers the choice. */
    private void applySubtitles() {
        if (player == null) return;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subsOff).build());
    }

    private void toggleSubtitles() {
        subsOff = !subsOff;
        getSharedPreferences("player", MODE_PRIVATE).edit().putBoolean("subsOff", subsOff).apply();
        applySubtitles();
        updateSubsButton();
    }

    private void onBudgetExhausted() {
        exhausted = true;   // TimerStore has already set the lock
        if (finishAtEnd) {
            finishingIndex = player.getCurrentMediaItemIndex();
            player.setPauseAtEndOfMediaItems(true);
            Toast.makeText(this, "Die Zeit ist um. Diese Folge darf noch zu Ende geschaut werden.", Toast.LENGTH_LONG).show();
        } else {
            Toast.makeText(this, "Die Zeit ist um.", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (android.os.Build.VERSION.SDK_INT >= 33) requestPermissions(new String[] {"android.permission.POST_NOTIFICATIONS"}, 1);
        timer = TimerStore.of(this);
        view = new PlayerView(this);
        view.setControllerShowTimeoutMs(4000);
        view.setFocusable(true);
        view.setControllerVisibilityListener(new PlayerView.ControllerVisibilityListener() {
            @Override
            public void onVisibilityChanged(int visibility) {
                if (closeButton != null) closeButton.setVisibility(visibility);
                if (infoView != null) {
                    if (visibility == View.VISIBLE) updateInfo(); else infoView.setVisibility(View.GONE);
                }
                if (visibility == View.VISIBLE) {
                    updateButtons();
                    markActivity();
                }
            }
        });
        highlightControls();
        addControlButtons();
        buildInfoView();
        addCloseButton();
        setContentView(view);
        view.requestFocus();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (player != null) {   // back from the background: playback never stopped, just show the video again
            view.setPlayer(forwarding);
            setVideoEnabled(true);
            return;
        }
        TimerStore.Status st = timer.status();
        if (st.locked) {   // belt and braces: the page already refuses to start playback
            finish();
            return;
        }
        timerActive = st.active;
        finishAtEnd = st.finishEpisode;
        exhausted = false;
        warned = false;
        lastTick = SystemClock.elapsedRealtime();
        String[] urls = getIntent().getStringArrayExtra("urls");
        String[] titles = getIntent().getStringArrayExtra("titles");
        ids = getIntent().getStringArrayExtra("ids");
        items = getIntent().getStringArrayExtra("items");
        String[] progJson = getIntent().getStringArrayExtra("progs");
        @SuppressWarnings("unchecked")
        List<Show>[] parsed = (List<Show>[]) new List[urls.length];
        progs = parsed;
        for (int i = 0; progJson != null && i < progJson.length && i < urls.length; i++) {
            if (progJson[i] == null || progJson[i].isEmpty()) continue;
            try {
                JSONArray a = new JSONArray(progJson[i]);
                List<Show> l = new ArrayList<>();
                for (int k = 0; k < a.length(); k++) {
                    JSONObject o = a.getJSONObject(k);
                    Show sh = new Show();
                    sh.b = o.getLong("b");
                    sh.e = o.getLong("e");
                    sh.title = o.optString("t");
                    sh.sub = o.optString("s");
                    sh.desc = o.optString("d");
                    l.add(sh);
                }
                if (!l.isEmpty()) progs[i] = l;
            } catch (Exception ignored) {
                // unreadable program list: this channel just has no show jumping
            }
        }
        durations = new long[urls.length];
        List<MediaItem> items = new ArrayList<>();
        for (int i = 0; i < urls.length; i++) {
            items.add(new MediaItem.Builder()
                    .setUri(Uri.parse(urls[i]))
                    .setMediaMetadata(new MediaMetadata.Builder().setTitle(titles[i]).build())
                    .build());
        }
        player = new ExoPlayer.Builder(this).build();
        player.setWakeMode(C.WAKE_MODE_NETWORK);   // keep CPU and wifi on while the screen is off
        subsOff = getSharedPreferences("player", MODE_PRIVATE).getBoolean("subsOff", true);   // off by default
        applySubtitles();
        updateSubsButton();
        player.addListener(new Player.Listener() {
            @Override
            public void onPlayerError(PlaybackException error) {
                // A dead stream in a playlist must not stop the whole list.
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem();
                    player.prepare();
                    player.play();
                }
            }

            @Override
            public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    long d = player.getDuration();
                    if (d != C.TIME_UNSET) durations[player.getCurrentMediaItemIndex()] = d;
                }
                if (state == Player.STATE_ENDED) {
                    saveProgress(player.getCurrentMediaItemIndex(), durations[player.getCurrentMediaItemIndex()]);
                    finish();
                }
            }

            @Override
            public void onMediaItemTransition(MediaItem item, int reason) {
                // Time is up and the allowed episode is over: do not let the playlist move on.
                if (exhausted && finishAtEnd && player.getCurrentMediaItemIndex() != finishingIndex) finish();
            }

            @Override
            public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                if (stopAtEnd() && !playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
                    saveProgress(player.getCurrentMediaItemIndex(), durations[player.getCurrentMediaItemIndex()]);
                    finish();
                }
            }

            @Override
            public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
                // Item switched (auto, skip) or seek: oldPosition is where the previous item was left.
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                    saveProgress(oldPosition.mediaItemIndex, durations[oldPosition.mediaItemIndex]);
                } else if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex) {
                    saveProgress(oldPosition.mediaItemIndex, oldPosition.positionMs);
                }
            }
        });
        forwarding = new ForwardingPlayer(player) {
            private List<Show> shows() {
                int i = getCurrentMediaItemIndex();
                return progs != null && i >= 0 && i < progs.length ? progs[i] : null;
            }

            @Override
            public Commands getAvailableCommands() {
                Commands c = super.getAvailableCommands();
                return shows() != null ? c.buildUpon().addAll(COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_NEXT).build() : c;
            }

            @Override
            public boolean isCommandAvailable(int command) {
                return getAvailableCommands().contains(command);
            }

            // Live: "back" jumps to the start of the show being watched, again to the show before it, and so on;
            // "forward" to the start of the next show that already ran, else back to live.
            @Override
            public void seekToPrevious() {
                List<Show> l = shows();
                if (l == null) { super.seekToPrevious(); return; }
                long t = effectiveTimeMs();   // the show counts as started LEAD_MS early
                int i = showAt(l, t);
                if (i < 0) { super.seekToPrevious(); return; }
                int target = t - l.get(i).b > 6000 ? i : i - 1;
                if (target < 0) {
                    Toast.makeText(PlayerActivity.this, "Keine frühere Sendung bekannt", Toast.LENGTH_SHORT).show();
                    return;
                }
                seekToTime(l.get(target).b - LEAD_MS);
            }

            @Override
            public void seekToNext() {
                List<Show> l = shows();
                if (l == null) { super.seekToNext(); return; }
                long t = effectiveTimeMs();
                int i = showAt(l, t);
                long liveNow = playbackTimeMs() + Math.max(0, getCurrentLiveOffset() == C.TIME_UNSET ? 0 : getCurrentLiveOffset());
                if (i >= 0 && i + 1 < l.size() && l.get(i + 1).b < liveNow - 5000) seekToTime(l.get(i + 1).b - LEAD_MS);
                else seekToDefaultPosition();
                updateInfo();
            }
        };
        view.setPlayer(forwarding);
        player.setMediaItems(items, getIntent().getIntExtra("start", 0), 0);
        single = getIntent().getBooleanExtra("single", false);
        autoplay = getSharedPreferences("player", MODE_PRIVATE).getBoolean("autoplay", false);
        if (autoplayButton != null) {   // null when the controller layout had no room for our buttons
            autoplayButton.setVisibility(single && urls.length > 1 ? View.VISIBLE : View.GONE);
            updateAutoplayButton();
        }
        applyPauseAtEnd();
        player.prepare();
        player.play();
        handler.postDelayed(saver, SAVE_INTERVAL_MS);
        handler.postDelayed(ticker, 1000);
        startService(new Intent(this, PlaybackService.class));
    }

    /** In the background only the sound is needed: no video decoding while the surface is gone. */
    private void setVideoEnabled(boolean on) {
        if (player == null) return;
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !on).build());
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (player == null) return;   // onStart bailed out (locked)
        saveProgress(player.getCurrentMediaItemIndex(), player.getCurrentPosition());
        if (isFinishing()) return;    // onDestroy releases
        // Minimized or screen off: keep playing (saver and ticker keep running too, the kids timer must count on).
        view.setPlayer(null);
        setVideoEnabled(false);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(saver);
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(idleHide);
        stopService(new Intent(this, PlaybackService.class));
        if (player == null) return;
        view.setPlayer(null);
        player.release();
        player = null;
    }

    /** Stores {id: [positionMs, durationMs]} in the same prefs file the web page reads. */
    private void saveProgress(int index, long positionMs) {
        if (ids == null || index < 0 || index >= ids.length || ids[index].isEmpty()) return;
        long dur = durations[index];
        if (dur <= 0 || positionMs < 3000) return;   // not known yet / barely started
        SharedPreferences prefs = getSharedPreferences("store", MODE_PRIVATE);
        try {
            String raw = prefs.getString("progress", "");
            JSONObject all = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            all.put(ids[index], new JSONArray().put(Math.min(positionMs, dur)).put(dur));
            prefs.edit().putString("progress", all.toString()).apply();
        } catch (Exception ignored) {
            // corrupt entry: skip this save, the next one rewrites it
        }
    }
}
