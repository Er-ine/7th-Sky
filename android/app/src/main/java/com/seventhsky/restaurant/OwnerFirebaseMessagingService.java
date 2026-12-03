package com.seventhsky.restaurant;

import android.util.Log;

import androidx.annotation.NonNull;

import com.capacitorjs.plugins.pushnotifications.MessagingService;
import com.google.firebase.messaging.RemoteMessage;

public class OwnerFirebaseMessagingService extends MessagingService {
    @Override
    public void onMessageReceived(@NonNull RemoteMessage message) {
        String eventType = message.getData().get("eventType");
        String alarm = message.getData().get("alarm");
        String orderId = message.getData().get("orderId");
        if ("created".equals(eventType) && "repeat".equals(alarm) && orderId != null) {
            try {
                String orderNumber = message.getData().get("orderNumber");
                OwnerAlarmService.startForOrder(
                        getApplicationContext(),
                        orderId,
                        orderNumber == null ? "New order" : orderNumber);
            } catch (Exception error) {
                Log.e("OwnerFirebaseMessaging", "Unable to start owner alarm for incoming order.", error);
            }
        }
        super.onMessageReceived(message);
    }
}
