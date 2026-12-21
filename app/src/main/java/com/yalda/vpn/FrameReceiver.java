package com.yalda.vpn;

public interface FrameReceiver {
    boolean onFrame(byte[] frame);

    void onClosed();
}
