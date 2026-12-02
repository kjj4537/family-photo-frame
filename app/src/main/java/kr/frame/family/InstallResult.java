package kr.frame.family;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class InstallResult extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if ("kr.frame.family.INSTALL_RESULT".equals(intent.getAction())) AppUpdates.result(context,intent);
    }
}
