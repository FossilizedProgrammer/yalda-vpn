package com.yalda.vpn;

public final class Mobile {
    static {
        System.loadLibrary("core_jni");
    }

    private Mobile() {}

    public static native long openSession(FrameReceiver receiver);

    public static native boolean sendFrame(long session, byte[] frame);

    public static native void closeSession(long session);

    public static native void setPlatformHost(PlatformHost host);

    public static native long adoptFd(int fd);
}
