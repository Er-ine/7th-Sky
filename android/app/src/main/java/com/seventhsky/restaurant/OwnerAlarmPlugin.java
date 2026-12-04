package com.seventhsky.restaurant;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.media.RingtoneManager;
import android.net.Uri;
import android.app.Activity;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

@CapacitorPlugin(name = "OwnerAlarm")
public class OwnerAlarmPlugin extends Plugin {
    @Override
    protected void handleOnNewIntent(Intent intent) {
        super.handleOnNewIntent(intent);
        String orderId = intent.getStringExtra("orderId");
        String role = intent.getStringExtra("recipientRole");
        if (orderId == null || orderId.isEmpty() || role == null || role.isEmpty()) return;

        JSObject order = new JSObject();
        order.put("orderId", orderId);
        order.put("role", role);
        notifyListeners("orderNotificationActionPerformed", order, true);
        intent.removeExtra("orderId");
        intent.removeExtra("recipientRole");
    }

    @PluginMethod
    public void chooseRingtone(PluginCall call) {
        Intent intent = new Intent(RingtoneManager.ACTION_RINGTONE_PICKER);
        intent.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM);
        intent.putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Choose new-order alarm ringtone");
        intent.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true);
        intent.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true);

        SharedPreferences preferences = getContext().getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE);
        String saved = preferences.getString("7sky-owner-alarm-ringtone", "");
        if (!saved.isEmpty()) {
            intent.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(saved));
        }
        startActivityForResult(call, intent, "ringtonePickerResult");
    }

    @ActivityCallback
    private void ringtonePickerResult(PluginCall call, ActivityResult result) {
        if (call == null) return;
        Intent data = result.getData();
        if (result.getResultCode() != Activity.RESULT_OK || data == null) {
            call.resolve(new JSObject());
            return;
        }
        Uri uri = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
        if (uri == null) {
            SharedPreferences preferences = getContext().getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE);
            if (!preferences.edit().remove("7sky-owner-alarm-ringtone").commit()) {
                call.reject("Unable to clear the saved alarm ringtone.");
                return;
            }
            call.resolve(new JSObject());
            return;
        }
        SharedPreferences preferences = getContext().getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE);
        if (!preferences.edit().putString("7sky-owner-alarm-ringtone", uri.toString()).commit()) {
            call.reject("Unable to save the selected alarm ringtone.");
            return;
        }
        call.resolve(new JSObject().put("uri", uri.toString()));
    }

    @PluginMethod
    public void isFirebaseConfigured(PluginCall call) {
        int resourceId = getContext().getResources().getIdentifier(
                "google_app_id",
                "string",
                getContext().getPackageName());
        call.resolve(new JSObject().put("configured", resourceId != 0
                && !getContext().getString(resourceId).isEmpty()));
    }

    @PluginMethod
    public void getLaunchOrder(PluginCall call) {
        Activity activity = getActivity();
        JSObject result = new JSObject();
        if (activity != null) {
            Intent launchIntent = activity.getIntent();
            String orderId = launchIntent.getStringExtra("orderId");
            String role = launchIntent.getStringExtra("recipientRole");
            if (orderId != null && !orderId.isEmpty()) result.put("orderId", orderId);
            if (role != null && !role.isEmpty()) result.put("role", role);
            launchIntent.removeExtra("orderId");
            launchIntent.removeExtra("recipientRole");
        }
        call.resolve(result);
    }

    @PluginMethod
    public void start(PluginCall call) {
        try {
            OwnerAlarmService.startForOrder(
                    getContext(),
                    call.getString("orderId", ""),
                    call.getString("orderNumber", "New order"),
                    call.getString("orderAmount", ""),
                    call.getString("orderType", ""));
            call.resolve();
        } catch (Exception error) {
            call.reject("Unable to start owner order alarm.", error);
        }
    }

    @PluginMethod
    public void acknowledgeOrder(PluginCall call) {
        String orderId = call.getString("orderId", "");
        if (orderId.isEmpty()) {
            call.reject("An order ID is required to acknowledge the alarm.");
            return;
        }
        try {
            OwnerAlarmService.acknowledgeOrder(getContext(), orderId);
            call.resolve();
        } catch (Exception error) {
            call.reject("Unable to acknowledge owner order alarm.", error);
        }
    }

    @PluginMethod
    public void resumePendingAlarm(PluginCall call) {
        try {
            OwnerAlarmService.resumeIfPending(getContext());
            call.resolve();
        } catch (Exception error) {
            call.reject("Unable to restore the pending owner alarm.", error);
        }
    }

    @PluginMethod
    public void stop(PluginCall call) {
        try {
            OwnerAlarmService.acknowledgeAllOrders(getContext());
            call.resolve();
        } catch (Exception error) {
            call.reject("Unable to stop owner order alarm.", error);
        }
    }
}
