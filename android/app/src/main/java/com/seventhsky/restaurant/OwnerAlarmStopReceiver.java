package com.seventhsky.restaurant;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class OwnerAlarmStopReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String orderId = intent == null ? null : intent.getStringExtra("orderId");
        if (orderId == null || orderId.isEmpty()) {
            Log.e("OwnerAlarmStopReceiver", "STOP action did not include an order ID.");
            return;
        }
        try {
            OwnerAlarmService.acknowledgeOrder(context, orderId);
        } catch (Exception error) {
            Log.e("OwnerAlarmStopReceiver", "Unable to acknowledge owner order alarm.", error);
        }
    }
}
