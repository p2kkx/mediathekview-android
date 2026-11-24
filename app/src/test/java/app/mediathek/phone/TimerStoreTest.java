package app.mediathek.phone;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class TimerStoreTest {
    private static final long MIN = 60_000;
    private long now;
    private TimerStore store;

    @Before
    public void setUp() {
        now = 1_000_000;
        final Map<String, String> map = new HashMap<>();
        store = new TimerStore(new TimerStore.Kv() {
            @Override public String get(String key) { return map.containsKey(key) ? map.get(key) : ""; }
            @Override public void put(String key, String value) { map.put(key, value); }
        }, () -> now);
    }

    @Test
    public void startNeedsPin() {
        assertFalse(store.start(30 * MIN, true));
        assertTrue(store.setPin("1234"));
        assertTrue(store.start(30 * MIN, true));
        TimerStore.Status s = store.status();
        assertTrue(s.active);
        assertEquals(30 * MIN, s.remainingMs);
        assertTrue(s.finishEpisode);
        assertFalse(s.locked);
    }

    @Test
    public void rejectsBadPins() {
        assertFalse(store.setPin("123"));
        assertFalse(store.setPin("12a4"));
        assertFalse(store.setPin(null));
        assertTrue(store.setPin("0000"));
        assertFalse("PIN can only be set once, changing needs the old one", store.setPin("1111"));
    }

    @Test
    public void budgetRunsOutAndLocks() {
        store.setPin("1234");
        store.start(2 * MIN, false);
        assertFalse(store.consume(MIN));
        assertEquals(MIN, store.status().remainingMs);
        assertTrue(store.consume(MIN));
        TimerStore.Status s = store.status();
        assertTrue(s.locked);
        assertFalse(s.active);
        assertFalse("no new timer while locked", store.start(MIN, true));
    }

    @Test
    public void consumeWithoutTimerDoesNothing() {
        store.setPin("1234");
        assertFalse(store.consume(10 * MIN));
        assertFalse(store.status().locked);
    }

    @Test
    public void lockReleasesAfterTwelveHours() {
        store.setPin("1234");
        store.start(MIN, false);
        store.consume(MIN);
        now += 12 * 60 * MIN - 1;
        assertTrue(store.status().locked);
        assertEquals(1, store.status().unlockInMs);
        now += 1;
        assertFalse(store.status().locked);
    }

    @Test
    public void pinUnlocks() {
        store.setPin("1234");
        store.start(MIN, false);
        store.consume(MIN);
        assertFalse(store.unlock("9999").ok);
        assertTrue(store.status().locked);
        assertTrue(store.unlock("1234").ok);
        assertFalse(store.status().locked);
    }

    @Test
    public void pinEndsRunningTimer() {
        store.setPin("1234");
        store.start(10 * MIN, true);
        assertFalse(store.unlock("0000").ok);
        assertTrue(store.status().active);
        assertTrue(store.unlock("1234").ok);
        assertFalse(store.status().active);
    }

    @Test
    public void throttlesGuessing() {
        store.setPin("1234");
        assertEquals(0, store.verify("1111").waitMs);
        assertEquals(0, store.verify("2222").waitMs);
        TimerStore.Result third = store.verify("3333");
        assertEquals(TimerStore.PIN_DELAY_MS, third.waitMs);
        TimerStore.Result blocked = store.verify("1234");
        assertFalse("even the right PIN is refused during the delay", blocked.ok);
        assertTrue(blocked.waitMs > 0);
        now += TimerStore.PIN_DELAY_MS;
        assertTrue(store.verify("1234").ok);
        assertEquals("success resets the counter", 0, store.verify("0000").waitMs);
    }

    @Test
    public void lockNowNeedsPin() {
        assertFalse(store.lockNow());
        assertFalse(store.status().locked);
    }

    @Test
    public void lockNowWorksWithoutTimerAndDropsARunningOne() {
        store.setPin("1234");
        assertTrue(store.lockNow());
        assertTrue(store.status().locked);
        assertFalse(store.status().active);

        assertTrue(store.unlock("1234").ok);
        store.start(30 * MIN, true);
        assertTrue(store.lockNow());
        TimerStore.Status s = store.status();
        assertTrue(s.locked);
        assertFalse("the running timer is replaced by the lock", s.active);
        assertFalse(store.start(MIN, true));
    }

    @Test
    public void lockNowReleasesAfterTwelveHours() {
        store.setPin("1234");
        store.lockNow();
        now += 12 * 60 * MIN;
        assertFalse(store.status().locked);
    }

    @Test
    public void lockNowKeepsTheOriginalLockTime() {
        store.setPin("1234");
        store.lockNow();
        now += 5 * 60 * MIN;
        assertTrue("a second call must not restart the 12 h", store.lockNow());
        assertEquals(7 * 60 * MIN, store.status().unlockInMs);
    }

    @Test
    public void changePinNeedsOldPin() {
        store.setPin("1234");
        assertFalse(store.changePin("0000", "5678").ok);
        assertTrue(store.verify("1234").ok);
        assertTrue(store.changePin("1234", "5678").ok);
        assertTrue(store.verify("5678").ok);
        assertFalse(store.changePin("5678", "12").ok);
    }
}
