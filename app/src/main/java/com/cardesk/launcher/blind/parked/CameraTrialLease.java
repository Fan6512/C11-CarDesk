package com.cardesk.launcher.blind.parked;

/** One camera attempt in this process; a pending/uncertain close is never a free slot. */
public final class CameraTrialLease {
    private Object owner;
    public synchronized Object acquire() {
        if (owner != null) return null;
        owner = new Object();
        return owner;
    }
    public synchronized boolean release(Object ticket) {
        if (ticket == null || ticket != owner) return false;
        owner = null;
        return true;
    }
    public synchronized boolean isFree() { return owner == null; }
}
