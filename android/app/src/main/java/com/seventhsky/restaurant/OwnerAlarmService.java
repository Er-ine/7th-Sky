package com.seventhsky.restaurant;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import androidx.core.app.NotificationCompat;

import org.json.JSONArray;
import org.json.JSONObject;

public class OwnerAlarmService extends Service {
    public static final String CHANNEL_ID = "7th-sky-owner-alarm";
    private static final String PREFS = "CapacitorStorage";
    private static final String PENDING_KEY = "7sky-owner-pending-orders";
    private static final String RINGTONE_KEY = "7sky-owner-alarm-ringtone";
    private static final String ACTION_REFRESH = "com.seventhsky.restaurant.REFRESH_OWNER_ALARM";
    private static final int NOTIFICATION_ID = 7001;

    private MediaPlayer alarmPlayer;

    public static void startForOrder(Context context, String orderId, String orderNumber) {
        if (orderId == null || orderId.trim().isEmpty()) {
            throw new IllegalArgumentException("An order ID is required.");
        }

        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray pending;
        try {
            pending = new JSONArray(preferences.getString(PENDING_KEY, "[]"));
        } catch (Exception error) {
            throw new IllegalStateException("Could not read pending owner orders.", error);
        }

        boolean alreadyPending = false;
        for (int i = 0; i < pending.length(); i++) {
            JSONObject item = pending.optJSONObject(i);
            if (item != null && orderId.equals(item.optString("id"))) {
                alreadyPending = true;
                break;
            }
        }
        if (!alreadyPending) {
            JSONObject order = new JSONObject();
            try {
                order.put("id", orderId);
                order.put("orderNumber", orderNumber == null ? "New order" : orderNumber);
                order.put("status", "Placed");
                pending.put(order);
            } catch (Exception error) {
                throw new IllegalStateException("Could not save pending owner order.", error);
            }
            if (!preferences.edit().putString(PENDING_KEY, pending.toString()).commit()) {
                throw new IllegalStateException("Could not persist pending owner order.");
            }
        }

        Intent serviceIntent = new Intent(context, OwnerAlarmService.class);
        serviceIntent.setAction(ACTION_REFRESH);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(serviceIntent);
        } else {
            context.startService(serviceIntent);
        }
    }

    public static void acknowledgeOrder(Context context, String orderId) {
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray pending;
        try {
            pending = new JSONArray(preferences.getString(PENDING_KEY, "[]"));
        } catch (Exception error) {
            throw new IllegalStateException("Could not read pending owner orders.", error);
        }
        JSONArray remaining = new JSONArray();
        for (int i = 0; i < pending.length(); i++) {
            JSONObject item = pending.optJSONObject(i);
            if (item != null && !orderId.equals(item.optString("id"))) {
                remaining.put(item);
            }
        }
        if (!preferences.edit().putString(PENDING_KEY, remaining.toString()).commit()) {
            throw new IllegalStateException("Could not persist acknowledged owner order.");
        }
        if (remaining.length() == 0) {
            context.stopService(new Intent(context, OwnerAlarmService.class));
        } else {
            Intent serviceIntent = new Intent(context, OwnerAlarmService.class);
            serviceIntent.setAction(ACTION_REFRESH);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent);
            } else {
                context.startService(serviceIntent);
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
            Uri sound = configuredRingtone();
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    "Owner new-order alarm",
                    NotificationManager.IMPORTANCE_HIGH);
            channel.setSound(sound, new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
            channel.enableVibration(true);
            manager.createNotificationChannel(channel);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        JSONArray pending = readPendingOrders();
        if (pending.length() == 0) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        JSONObject order = pending.optJSONObject(0);
        String orderId = order == null ? "" : order.optString("id");
        String orderNumber = order == null ? "New order" : order.optString("orderNumber", "New order");
        startForeground(NOTIFICATION_ID, buildNotification(orderId, orderNumber));

        if (alarmPlayer == null) startAlarm();
        return START_STICKY;
    }

    private void startAlarm() {
        MediaPlayer player = new MediaPlayer();
        try {
            player.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build());
            player.setDataSource(this, configuredRingtone());
            player.setLooping(true);
            player.setOnPreparedListener(preparedPlayer -> {
                if (alarmPlayer == preparedPlayer) preparedPlayer.start();
            });
            player.setOnErrorListener((failedPlayer, what, extra) -> {
                Log.e("OwnerAlarmService", "Owner alarm audio playback failed: " + what + "/" + extra);
                failedPlayer.release();
                if (alarmPlayer == failedPlayer) alarmPlayer = null;
                return true;
            });
            alarmPlayer = player;
            player.prepareAsync();
        } catch (Exception error) {
            player.release();
            alarmPlayer = null;
            Log.e("OwnerAlarmService", "Could not initialize owner alarm audio.", error);
        }
    }

    private Uri configuredRingtone() {
        String saved = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(RINGTONE_KEY, "");
        return saved.isEmpty()
                ? RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                : Uri.parse(saved);
    }

    private JSONArray readPendingOrders() {
        try {
            return new JSONArray(getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(PENDING_KEY, "[]"));
        } catch (Exception error) {
            Log.e("OwnerAlarmService", "Could not read pending owner orders.", error);
            return new JSONArray();
        }
    }

    private Notification buildNotification(String orderId, String orderNumber) {
        Intent stopIntent = new Intent(this, OwnerAlarmStopReceiver.class);
        stopIntent.putExtra("orderId", orderId);
        PendingIntent stopPending = PendingIntent.getBroadcast(
                this,
                orderId.hashCode(),
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.putExtra("orderId", orderId);
        PendingIntent openPending = PendingIntent.getActivity(
                this,
                orderId.hashCode(),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("New 7th Sky order")
                .setContentText(orderNumber)
                .setContentIntent(openPending)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(R.mipmap.ic_launcher, "STOP / ACKNOWLEDGE", stopPending)
                .build();
    }

    @Override
    public void onDestroy() {
        if (alarmPlayer != null) {
            alarmPlayer.release();
            alarmPlayer = null;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
