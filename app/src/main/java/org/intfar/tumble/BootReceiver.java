package org.intfar.tumble;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Resumes monitoring after a reboot or an app update, unless the owner stopped it. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if ((Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action))
                && TumbleService.isWanted(context)) {
            TumbleService.start(context);
        }
    }
}
