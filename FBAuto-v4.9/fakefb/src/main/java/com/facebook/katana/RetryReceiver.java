package com.facebook.katana;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** The "Retry" button on the failed-upload notification: uploads again, this time successfully. */
public class RetryReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        FakeFb.prefs(c).edit().putInt("retries", FakeFb.prefs(c).getInt("retries", 0) + 1).commit();
        FakeFb.simulateUpload(c, false);
    }
}
