package dev.limoest.airbridge;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class NotificationReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        Intent svc = new Intent(context, AirBridgeService.class);
        svc.setAction(intent.getAction());
        if (intent.hasExtra(AirBridgeService.EXTRA_ASK_ID)) {
            svc.putExtra(AirBridgeService.EXTRA_ASK_ID,
                    intent.getLongExtra(AirBridgeService.EXTRA_ASK_ID, -1));
        }
        context.startService(svc);
    }
}
