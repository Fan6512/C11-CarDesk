package com.cardesk.launcher.energy;

import android.content.Context;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = android.app.Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public class CloudSessionTest {
    private static void completeLogin(LmSession session) {
        session.accessToken = "mock-gateway-token";
        session.signKey = new byte[] { 1 };
        assertTrue(session.publishAuth());
    }

    @Test public void stagedLoginIsInvisibleUntilGatewayReadyAndStaleWritesAreRejected() {
        Context c = RuntimeEnvironment.getApplication();
        LmSession a = LmSession.load(c);
        assertTrue(a.beginAuth());
        a.oldToken = "a";
        completeLogin(a);
        LmSession stale = LmSession.load(c);
        LmSession refreshed = LmSession.load(c);
        refreshed.oldToken = "a-refreshed";
        assertTrue(refreshed.save());
        stale.oldToken = "obsolete-rotation";
        assertFalse(stale.save());
        assertEquals("a-refreshed", LmSession.load(c).oldToken);
        assertTrue(a.isCurrentIdentity());  // a UI success survives valid same-account refresh
        assertFalse(a.isCurrent());         // but its old credential snapshot cannot save

        LmSession staged = LmSession.load(c);
        assertTrue(staged.beginAuth());
        staged.oldToken = "b";
        assertTrue(staged.save()); // staged save cannot update shared preferences
        assertEquals("a-refreshed", LmSession.load(c).oldToken);
        assertFalse(staged.publishAuth()); // missing gateway credentials
        completeLogin(staged);
        assertEquals("b", LmSession.load(c).oldToken);
        assertFalse(a.isCurrentIdentity()); // delayed UI callback must not claim success
        assertFalse(EnergyCloud.refreshForSession(a)); // no stale UI refresh is scheduled
        assertFalse(refreshed.save());

        LmSession blocked = LmSession.load(c);
        assertTrue(blocked.beginAuth());
        blocked.oldToken = "c";
        blocked.accessToken = "mock-gateway-token";
        blocked.signKey = new byte[] { 1 };
        assertTrue(staged.clearAuth());
        assertFalse(blocked.publishAuth());
        assertFalse(LmSession.load(c).isLoggedIn());
    }

    @Test public void oldRefreshCannotResurrectLoggedOutOrNewAccount() {
        Context c = RuntimeEnvironment.getApplication();
        LmSession signedIn = LmSession.load(c);
        assertTrue(signedIn.beginAuth());
        signedIn.oldToken = "mock-token-a";
        signedIn.oldAccountId = "a";
        completeLogin(signedIn);
        LmSession oldWorker = LmSession.load(c);
        assertTrue(signedIn.clearAuth());
        assertFalse(oldWorker.isCurrent());
        oldWorker.oldToken = "mock-late-token";
        assertFalse(oldWorker.save());
        assertFalse(LmSession.load(c).isLoggedIn());

        LmSession next = LmSession.load(c);
        next.vin = "old-vehicle";
        assertTrue(next.beginAuth());
        next.oldToken = "mock-token-b";
        next.oldAccountId = "b";
        completeLogin(next);
        assertFalse(oldWorker.save());
        assertEquals("b", LmSession.load(c).oldAccountId);
        assertEquals("", LmSession.load(c).vin);
    }

    @Test public void logoutClearsPreviouslyBoundReadingAndRawMap() throws Exception {
        Context c = RuntimeEnvironment.getApplication();
        LmSession login = LmSession.load(c);
        assertTrue(login.beginAuth());
        login.oldToken = "mock-token";
        completeLogin(login);
        c.getSharedPreferences("vehicle-cache", Context.MODE_PRIVATE).edit()
            .putString("sessionId", login.identity()).putInt("soc", 81).apply();
        EnergyCloud.attach(c);
        assertEquals(81, EnergyCloud.last().soc);
        EnergyCloud.Snap lease = EnergyCloud.last();
        assertTrue(lease.getAsBoolean());
        assertTrue(login.save());
        assertTrue(lease.getAsBoolean());

        java.lang.reflect.Field raw = EnergyCloud.class.getDeclaredField("lastRawMap");
        raw.setAccessible(true);
        raw.set(null, java.util.Collections.singletonMap("1204", 81));
        java.lang.reflect.Field gen = EnergyCloud.class.getDeclaredField("generation");
        gen.setAccessible(true);
        java.lang.reflect.Field stateLock = EnergyCloud.class.getDeclaredField("LOCK");
        stateLock.setAccessible(true);
        Object lock = stateLock.get(null);
        assertSame(LmSession.class, lock); // one state monitor, not a second lock rank
        long oldTicket;
        synchronized (lock) { oldTicket = gen.getLong(null); }
        java.util.concurrent.atomic.AtomicInteger deliveries = new java.util.concurrent.atomic.AtomicInteger();
        EnergyCloud.setListener(s -> deliveries.incrementAndGet());
        java.lang.reflect.Method deliver = EnergyCloud.class.getDeclaredMethod(
            "deliver", EnergyCloud.Snap.class, long.class);
        deliver.setAccessible(true);
        deliver.invoke(null, EnergyCloud.last(), oldTicket);
        assertTrue(login.clearAuth());
        assertFalse(lease.getAsBoolean()); // even before another EnergyCloud read
        // No real account is logged in here. A stale explicit lease is rejected at the request entry.
        assertNull(EnergyCloud.queryRawSignalMapForDetect(lease));
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(0, deliveries.get()); // pending UI delivery cannot cross logout
        EnergyCloud.setListener(null);
        assertEquals(-1, EnergyCloud.last().soc);
        assertTrue(EnergyCloud.rawSignalMap().isEmpty());
        assertEquals(0L, EnergyCloud.rawSignalMapAtMs());
        assertFalse(c.getSharedPreferences("vehicle-cache", Context.MODE_PRIVATE).contains("soc"));
        java.lang.reflect.Method valid = EnergyCloud.class.getDeclaredMethod("valid", long.class);
        valid.setAccessible(true);
        synchronized (lock) {
            assertEquals(Boolean.FALSE, valid.invoke(null, oldTicket));
        }
        // Invoke the real fetch entry with an obsolete ticket: it must return before constructing
        // an API request and must not publish or re-create the discarded cache.
        java.lang.reflect.Method fetch = EnergyCloud.class.getDeclaredMethod("fetch", long.class);
        fetch.setAccessible(true);
        fetch.invoke(null, oldTicket);
        assertEquals(-1, EnergyCloud.last().soc);
        assertTrue(EnergyCloud.rawSignalMap().isEmpty());
        // Logged-out polling has no network requests; rapid stop/start must retire the old loop.
        EnergyCloud.start();
        long beforeStop;
        synchronized (lock) { beforeStop = gen.getLong(null); }
        EnergyCloud.stop();
        EnergyCloud.start();
        synchronized (lock) {
            assertEquals(Boolean.FALSE, valid.invoke(null, beforeStop));
        }
        EnergyCloud.stop();
    }
}
