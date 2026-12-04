package com.seventhsky.restaurant;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

public class OwnerAlarmStopReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            OwnerAlarmService.acknowledgeAllOrders(context);
        } catch (Exception error) {
            Log.e("OwnerAlarmStopReceiver", "Unable to stop and acknowledge owner order alarms.", error);
        }
    }
}
