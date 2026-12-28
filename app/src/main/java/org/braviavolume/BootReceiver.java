package org.braviavolume;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Start quietly. Direct boot and normal boot must never create two monitors. */
public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (!Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        Options options = new Options(context);
        if (options.boot() && options.enabled()) VolumeService.reconcile(context);
    }
}
