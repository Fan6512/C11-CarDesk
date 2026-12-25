package com.leaplay.blindassistant;

import java.nio.ByteBuffer;

/** JNI names fixed by the original arm64 library. No component or package identity change. */
public final class LegacyAisNative {
    private LegacyAisNative() {}
    public static void load() { System.loadLibrary("legacyais"); }
    public interface FrameReceiver {
        void accept(int index, ByteBuffer source);
    }
    public static native long nativeCreate();
    public static native int nativeStatus(long handle);
    public static native int nativeRead(long handle, int index, FrameReceiver receiver);
    public static native int nativeClose(long handle);
}
