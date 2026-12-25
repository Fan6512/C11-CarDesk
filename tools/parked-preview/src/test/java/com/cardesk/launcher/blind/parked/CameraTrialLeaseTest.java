package com.cardesk.launcher.blind.parked;
import org.junit.Test;
import static org.junit.Assert.*;

public class CameraTrialLeaseTest {
    @Test public void pendingCloseNeverFreesSlot() {
        CameraTrialLease x = new CameraTrialLease();
        Object first = x.acquire();
        assertNotNull(first);
        assertFalse(x.isFree());
        assertNull(x.acquire());
        assertTrue(x.release(first));
        assertTrue(x.isFree());
    }
    @Test public void staleCallbacksCannotReleaseNewSession() {
        CameraTrialLease x = new CameraTrialLease();
        Object old = x.acquire();
        assertTrue(x.release(old));
        Object current = x.acquire();
        assertFalse(x.release(old));
        assertFalse(x.release(null));
        assertNull(x.acquire());
        assertTrue(x.release(current));
    }
}
