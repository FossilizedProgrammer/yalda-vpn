package com.yalda.vpn;

public final class Mobile {
    public static volatile String loadError;

    static {
        try {
            System.loadLibrary("core_jni");
        } catch (Throwable t) {
            loadError = t.toString();
            AppLog.e("YaldaVpn", "failed to load libcore_jni.so", t);
        }
    }

    private Mobile() {}

    public static native long openSession(FrameReceiver receiver);

    public static native boolean sendFrame(long session, byte[] frame);

    public static native void closeSession(long session);

    public static native void setPlatformHost(PlatformHost host);

    public static native long adoptFd(int fd);
}