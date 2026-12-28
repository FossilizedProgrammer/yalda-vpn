package com.yalda.vpn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Alarm receiver: checks profile sources every 30 minutes. */
public class ProfileCheckReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(final Context context, Intent intent) {
        final PendingResult result = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    ProfileUpdater.checkForChange(context);
                    ProfileUpdater.schedule(context);
                } finally {
                    result.finish();
                }
            }
        }, "yalda-profile-check").start();
    }
}
