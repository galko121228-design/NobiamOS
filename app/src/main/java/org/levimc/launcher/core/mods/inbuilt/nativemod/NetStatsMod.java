package org.levimc.launcher.core.mods.inbuilt.nativemod;

/**
 * Live ping readout for the current Bedrock server connection.
 * The native side watches the game's UDP traffic (read-only); see netstats_core.h.
 */
public class NetStatsMod {
    public static final int STATE_IDLE = 0;
    public static final int STATE_CONNECTED = 1;
    public static final int STATE_STALLED = 2;
    public static final int STATE_LOST = 3;

    public static final int IDX_STATE = 0;
    public static final int IDX_PING = 1;
    public static final int IDX_JITTER = 2;
    public static final int IDX_MS_SINCE_RECV = 3;
    public static final int STATS_SIZE = 4;

    public static boolean init() {
        if (!InbuiltModsNative.loadLibrary()) {
            return false;
        }
        return nativeInit();
    }

    public static native boolean nativeInit();
    public static native void nativeSetEnabled(boolean enabled);
    public static native boolean nativeIsInitialized();
    /** Fills {@code out} (length {@link #STATS_SIZE}); -1 means "unknown". Returns the connection state. */
    public static native int nativeFillStats(float[] out);
    /** Datagrams seen by the hooks: sent in the high 16 bits, received in the low 16 (for logcat diagnostics). */
    public static native int nativeSeenPackets();
}
