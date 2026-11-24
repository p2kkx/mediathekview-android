package app.mediathek.phone;

import android.content.Context;
import android.content.SharedPreferences;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;

/**
 * Kids timer state: a budget of playback time, a lock once it is used up, and a 4-digit PIN.
 * Pure logic on top of a tiny key/value store and a clock, so it can be unit tested.
 */
final class TimerStore {
    interface Kv {
        String get(String key);
        void put(String key, String value);
    }

    interface Clock {
        long now();
    }

    static final long LOCK_RELEASE_MS = 12L * 60 * 60 * 1000;
    static final int FREE_PIN_TRIES = 3;
    static final long PIN_DELAY_MS = 30_000;

    static final class Status {
        boolean pinSet, active, finishEpisode, locked;
        long remainingMs, unlockInMs;
    }

    static final class Result {
        final boolean ok;
        final long waitMs;   // > 0: too many wrong tries, wait this long

        Result(boolean ok, long waitMs) {
            this.ok = ok;
            this.waitMs = waitMs;
        }
    }

    private final Kv kv;
    private final Clock clock;

    TimerStore(Kv kv, Clock clock) {
        this.kv = kv;
        this.clock = clock;
    }

    static TimerStore of(Context ctx) {
        final SharedPreferences p = ctx.getSharedPreferences("timer", Context.MODE_PRIVATE);
        return new TimerStore(new Kv() {
            @Override public String get(String key) { return p.getString(key, ""); }
            @Override public void put(String key, String value) { p.edit().putString(key, value).apply(); }
        }, System::currentTimeMillis);
    }

    // ---- state ----

    /** Current state; also releases an expired lock (12 h). */
    Status status() {
        long lockedAt = num("lockedAt");
        if (lockedAt > 0 && clock.now() - lockedAt >= LOCK_RELEASE_MS) clearLockAndTimer();
        lockedAt = num("lockedAt");
        Status s = new Status();
        s.pinSet = !kv.get("pinHash").isEmpty();
        s.active = flag("active");
        s.finishEpisode = flag("finish");
        s.remainingMs = s.active ? num("remaining") : 0;
        s.locked = lockedAt > 0;
        s.unlockInMs = s.locked ? Math.max(0, LOCK_RELEASE_MS - (clock.now() - lockedAt)) : 0;
        return s;
    }

    /** Starts a timer. Needs a PIN and must not be locked or already running. */
    boolean start(long durationMs, boolean finishEpisode) {
        Status s = status();
        if (!s.pinSet || s.locked || s.active || durationMs <= 0) return false;
        kv.put("active", "1");
        kv.put("remaining", String.valueOf(durationMs));
        kv.put("finish", finishEpisode ? "1" : "0");
        return true;
    }

    /**
     * Locks right now (used by "only this episode, then lock"), no matter whether a timer runs.
     * Needs a PIN, otherwise nobody could unlock again. Returns false without a PIN.
     */
    boolean lockNow() {
        if (kv.get("pinHash").isEmpty()) return false;
        if (status().locked) return true;
        kv.put("active", "0");
        kv.put("remaining", "0");
        kv.put("lockedAt", String.valueOf(clock.now()));
        return true;
    }

    /** Uses up playback time. Returns true when the budget just ran out (the lock is set). */
    boolean consume(long ms) {
        if (!status().active || ms <= 0) return false;
        long left = num("remaining") - ms;
        if (left > 0) {
            kv.put("remaining", String.valueOf(left));
            return false;
        }
        kv.put("remaining", "0");
        kv.put("active", "0");
        kv.put("lockedAt", String.valueOf(clock.now()));
        return true;
    }

    // ---- PIN ----

    boolean setPin(String pin) {
        if (!validPin(pin) || !kv.get("pinHash").isEmpty()) return false;
        storePin(pin);
        return true;
    }

    Result changePin(String oldPin, String newPin) {
        if (!validPin(newPin)) return new Result(false, 0);
        Result r = verify(oldPin);
        if (r.ok) storePin(newPin);
        return r;
    }

    /** Ends a running timer or releases the lock, if the PIN is right. */
    Result unlock(String pin) {
        Result r = verify(pin);
        if (r.ok) clearLockAndTimer();
        return r;
    }

    Result verify(String pin) {
        long now = clock.now();
        long nextTry = num("nextTry");
        if (now < nextTry) return new Result(false, nextTry - now);
        if (validPin(pin) && hash(kv.get("pinSalt"), pin).equals(kv.get("pinHash"))) {
            kv.put("fails", "0");
            return new Result(true, 0);
        }
        long fails = num("fails") + 1;
        kv.put("fails", String.valueOf(fails));
        if (fails >= FREE_PIN_TRIES) {
            kv.put("nextTry", String.valueOf(now + PIN_DELAY_MS));
            return new Result(false, PIN_DELAY_MS);
        }
        return new Result(false, 0);
    }

    // ---- internals ----

    private void clearLockAndTimer() {
        kv.put("lockedAt", "0");
        kv.put("active", "0");
        kv.put("remaining", "0");
    }

    private void storePin(String pin) {
        byte[] salt = new byte[8];
        new SecureRandom().nextBytes(salt);
        StringBuilder sb = new StringBuilder();
        for (byte b : salt) sb.append(String.format("%02x", b));
        kv.put("pinSalt", sb.toString());
        kv.put("pinHash", hash(sb.toString(), pin));
        kv.put("fails", "0");
        kv.put("nextTry", "0");
    }

    private static boolean validPin(String pin) {
        return pin != null && pin.matches("\\d{4}");
    }

    private static String hash(String salt, String pin) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest((salt + pin).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private long num(String key) {
        String v = kv.get(key);
        try {
            return v.isEmpty() ? 0 : Long.parseLong(v);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private boolean flag(String key) {
        return "1".equals(kv.get(key));
    }
}
