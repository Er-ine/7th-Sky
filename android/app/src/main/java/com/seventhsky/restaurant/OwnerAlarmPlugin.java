package com.seventhsky.restaurant;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.Intent;
import android.media.RingtoneManager;
import android.net.Uri;
import android.app.Activity;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;

@CapacitorPlugin(name = "OwnerAlarm")
public class OwnerAlarmPlugin extends Plugin {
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
            call.resolve(new com.getcapacitor.JSObject());
            return;
        }
        Uri uri = data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI);
        if (uri == null) {
            SharedPreferences preferences = getContext().getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE);
            if (!preferences.edit().remove("7sky-owner-alarm-ringtone").commit()) {
                call.reject("Unable to clear the saved alarm ringtone.");
                return;
            }
            call.resolve(new com.getcapacitor.JSObject());
            return;
        }
        SharedPreferences preferences = getContext().getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE);
        if (!preferences.edit().putString("7sky-owner-alarm-ringtone", uri.toString()).commit()) {
            call.reject("Unable to save the selected alarm ringtone.");
            return;
        }
        call.resolve(new com.getcapacitor.JSObject().put("uri", uri.toString()));
    }

    @PluginMethod
    public void isFirebaseConfigured(PluginCall call) {
        int resourceId = getContext().getResources().getIdentifier(
                "google_app_id",
                "string",
                getContext().getPackageName());
        call.resolve(new com.getcapacitor.JSObject().put("configured", resourceId != 0
                && !getContext().getString(resourceId).isEmpty()));
    }

    @PluginMethod
    public void start(PluginCall call) {
        try {
            OwnerAlarmService.startForOrder(
                    getContext(),
                    call.getString("orderId", ""),
                    call.getString("orderNumber", "New order"));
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
    public void stop(PluginCall call) {
        try {
            SharedPreferences preferences = getContext().getSharedPreferences("CapacitorStorage", Context.MODE_PRIVATE);
            if (new JSONArray(preferences.getString("7sky-owner-pending-orders", "[]")).length() == 0) {
                getContext().stopService(new Intent(getContext(), OwnerAlarmService.class));
            }
            call.resolve();
        } catch (Exception error) {
            call.reject("Unable to stop owner order alarm.", error);
        }
    }
}
