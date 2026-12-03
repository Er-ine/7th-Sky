package com.seventhsky.restaurant;

import android.content.Intent;
import android.content.Context;
import android.content.SharedPreferences;

import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;

import org.json.JSONArray;

@CapacitorPlugin(name = "OwnerAlarm")
public class OwnerAlarmPlugin extends Plugin {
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
