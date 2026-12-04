package com.seventhsky.restaurant;

import android.util.Log;

import androidx.annotation.NonNull;

import com.capacitorjs.plugins.pushnotifications.MessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.Map;

public class OwnerFirebaseMessagingService extends MessagingService {
    @Override
    public void onMessageReceived(@NonNull RemoteMessage message) {
        Map<String, String> data = message.getData();
        String eventType = data.get("eventType");
        String role = data.get("recipientRole");
        String orderId = data.get("orderId");
        boolean ownerAlarmStarted = false;
        if ("owner".equals(role) && "created".equals(eventType)
                && "repeat".equals(data.get("alarm")) && orderId != null) {
            try {
                String orderNumber = data.get("orderNumber");
                OwnerAlarmService.startForOrder(
                        getApplicationContext(),
                        orderId,
                        orderNumber == null ? "New order" : orderNumber,
                        data.get("orderAmount"),
                        data.get("orderType"));
                ownerAlarmStarted = true;
            } catch (Exception error) {
                Log.e("OwnerFirebaseMessaging", "Unable to start owner alarm for incoming order.", error);
            }
        }
        if (!ownerAlarmStarted && orderId != null
                && ("owner".equals(role) || "kitchen".equals(role))) {
            RemoteMessage.Notification notification = message.getNotification();
            String title = notification == null || notification.getTitle() == null
                    ? "New Order Received — 7th Sky"
                    : notification.getTitle();
            String body = notification == null || notification.getBody() == null
                    ? buildOrderBody(data, eventType)
                    : notification.getBody();
            try {
                OwnerAlarmService.showOrderNotification(
                        getApplicationContext(),
                        role,
                        orderId,
                        title,
                        body);
            } catch (Exception error) {
                Log.e("OwnerFirebaseMessaging", "Unable to show an incoming order notification.", error);
            }
        }
        super.onMessageReceived(message);
    }

    private String buildOrderBody(Map<String, String> data, String eventType) {
        String orderNumber = data.get("orderNumber");
        if (!"created".equals(eventType)) {
            return (orderNumber == null ? "Order" : orderNumber)
                    + " is now " + (data.get("status") == null ? "updated" : data.get("status")) + ".";
        }
        StringBuilder body = new StringBuilder("A new order has been placed. Tap to view order details. Order ID: ")
                .append(orderNumber == null ? data.get("orderId") : orderNumber);
        String amount = data.get("orderAmount");
        String type = data.get("orderType");
        if (amount != null && !amount.isEmpty()) body.append(" · ₹").append(amount);
        if (type != null && !type.isEmpty()) body.append(" · ").append(type);
        return body.toString();
    }
}
