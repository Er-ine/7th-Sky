package com.seventhsky.restaurant;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

public class OwnerAlarmService extends Service {
    public static final String CHANNEL_ID = "7th-sky-owner-alarm";
    public static final String ORDER_CHANNEL_ID = "7th-sky-orders";
    private static final String PREFS = "CapacitorStorage";
    private static final String PENDING_KEY = "7sky-owner-pending-orders";
    private static final String ACKNOWLEDGED_KEY = "7sky-owner-acknowledged-orders";
    private static final String RINGTONE_KEY = "7sky-owner-alarm-ringtone";
    private static final int NOTIFICATION_ID = 7001;
    private static final int ORDER_NOTIFICATION_ID = 7002;
    private static final int MAX_ACKNOWLEDGED_IDS = 256;
    private static final Object PENDING_LOCK = new Object();

    private MediaPlayer alarmPlayer;
    private AudioManager audioManager;
    private AudioManager.OnAudioFocusChangeListener audioFocusChangeListener;
    private boolean alarmPrepared;

    public static void startForOrder(Context context, String orderId, String orderNumber) {
        startForOrder(context, orderId, orderNumber, "", "");
    }

    public static void startForOrder(
            Context context,
            String orderId,
            String orderNumber,
            String orderAmount,
            String orderType) {
        if (orderId == null || orderId.trim().isEmpty()) {
            throw new IllegalArgumentException("An order ID is required.");
        }

        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        synchronized (PENDING_LOCK) {
            JSONArray acknowledged = readArray(preferences, ACKNOWLEDGED_KEY);
            if (containsOrder(acknowledged, orderId)) return;

            JSONArray pending = readArray(preferences, PENDING_KEY);
            if (!containsOrder(pending, orderId)) {
                JSONObject order = new JSONObject();
                try {
                    order.put("id", orderId);
                    order.put("orderNumber", orderNumber == null ? "New order" : orderNumber);
                    order.put("orderAmount", orderAmount == null ? "" : orderAmount);
                    order.put("orderType", orderType == null ? "" : orderType);
                    order.put("status", "Placed");
                    pending.put(order);
                } catch (JSONException error) {
                    throw new IllegalStateException("Could not save pending owner order.", error);
                }
                if (!preferences.edit().putString(PENDING_KEY, pending.toString()).commit()) {
                    throw new IllegalStateException("Could not persist pending owner order.");
                }
            }
        }

        startService(context);
    }

    public static void acknowledgeOrder(Context context, String orderId) {
        if (orderId == null || orderId.trim().isEmpty()) {
            throw new IllegalArgumentException("An order ID is required.");
        }
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        JSONArray remaining;
        synchronized (PENDING_LOCK) {
            JSONArray pending = readArray(preferences, PENDING_KEY);
            JSONArray acknowledged = readArray(preferences, ACKNOWLEDGED_KEY);
            remaining = new JSONArray();
            for (int i = 0; i < pending.length(); i++) {
                JSONObject item = pending.optJSONObject(i);
                if (item != null && !orderId.equals(item.optString("id"))) remaining.put(item);
            }
            appendAcknowledged(acknowledged, orderId);
            if (!preferences.edit()
                    .putString(PENDING_KEY, remaining.toString())
                    .putString(ACKNOWLEDGED_KEY, acknowledged.toString())
                    .commit()) {
                throw new IllegalStateException("Could not persist acknowledged owner order.");
            }
        }
        refreshOrStop(context, remaining);
    }

    public static void acknowledgeAllOrders(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        synchronized (PENDING_LOCK) {
            JSONArray pending = readArray(preferences, PENDING_KEY);
            JSONArray acknowledged = readArray(preferences, ACKNOWLEDGED_KEY);
            for (int i = 0; i < pending.length(); i++) {
                JSONObject item = pending.optJSONObject(i);
                if (item != null) appendAcknowledged(acknowledged, item.optString("id"));
            }
            if (!preferences.edit()
                    .putString(PENDING_KEY, "[]")
                    .putString(ACKNOWLEDGED_KEY, acknowledged.toString())
                    .commit()) {
                throw new IllegalStateException("Could not persist acknowledged owner orders.");
            }
        }
        context.stopService(new Intent(context, OwnerAlarmService.class));
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(NOTIFICATION_ID);
    }

    public static void resumeIfPending(Context context) {
        SharedPreferences preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        synchronized (PENDING_LOCK) {
            if (readArray(preferences, PENDING_KEY).length() == 0) return;
        }
        startService(context);
    }

    public static void showOrderNotification(
            Context context,
            String role,
            String orderId,
            String title,
            String body) {
        if (!"owner".equals(role) && !"kitchen".equals(role)) {
            throw new IllegalArgumentException("A valid staff role is required.");
        }
        if (orderId == null || orderId.trim().isEmpty()) {
            throw new IllegalArgumentException("An order ID is required.");
        }

        createNotificationChannels(context);
        Intent openIntent = new Intent(context, MainActivity.class)
                .setAction(Intent.ACTION_VIEW)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("orderId", orderId)
                .putExtra("recipientRole", role);
        PendingIntent openPending = PendingIntent.getActivity(
                context,
                orderId.hashCode(),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification notification = new NotificationCompat.Builder(context, ORDER_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(openPending)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) throw new IllegalStateException("Android notification service is unavailable.");
        manager.notify("7sky-order-" + orderId, ORDER_NOTIFICATION_ID, notification);
    }

    private static void startService(Context context) {
        Intent serviceIntent = new Intent(context, OwnerAlarmService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(serviceIntent);
        } else {
            context.startService(serviceIntent);
        }
    }

    private static void refreshOrStop(Context context, JSONArray remaining) {
        if (remaining.length() == 0) {
            context.stopService(new Intent(context, OwnerAlarmService.class));
            NotificationManager manager = context.getSystemService(NotificationManager.class);
            if (manager != null) manager.cancel(NOTIFICATION_ID);
        } else {
            startService(context);
        }
    }

    private static JSONArray readArray(SharedPreferences preferences, String key) {
        try {
            return new JSONArray(preferences.getString(key, "[]"));
        } catch (JSONException error) {
            throw new IllegalStateException("Could not read saved owner alarm state.", error);
        }
    }

    private static boolean containsOrder(JSONArray orders, String orderId) {
        for (int i = 0; i < orders.length(); i++) {
            JSONObject item = orders.optJSONObject(i);
            if (item != null && orderId.equals(item.optString("id"))) return true;
        }
        return false;
    }

    private static void appendAcknowledged(JSONArray acknowledged, String orderId) {
        if (orderId.isEmpty() || containsOrder(acknowledged, orderId)) return;
        try {
            acknowledged.put(new JSONObject().put("id", orderId));
        } catch (JSONException error) {
            throw new IllegalStateException("Could not record an acknowledged owner order.", error);
        }
        while (acknowledged.length() > MAX_ACKNOWLEDGED_IDS) acknowledged.remove(0);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        audioManager = getSystemService(AudioManager.class);
        createNotificationChannels(this);
    }

    private static void createNotificationChannels(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) return;

        NotificationChannel alarmChannel = new NotificationChannel(
                CHANNEL_ID,
                "Owner new-order alarm",
                NotificationManager.IMPORTANCE_HIGH);
        alarmChannel.setDescription("Continuous audio alert for unacknowledged new orders.");
        Uri alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (alarmSound == null) {
            alarmSound = Uri.parse("android.resource://" + context.getPackageName() + "/" + R.raw.owner_order_alarm);
        }
        alarmChannel.setSound(
                alarmSound,
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
        alarmChannel.enableVibration(true);
        manager.createNotificationChannel(alarmChannel);

        NotificationChannel orderChannel = new NotificationChannel(
                ORDER_CHANNEL_ID,
                "7th Sky order updates",
                NotificationManager.IMPORTANCE_HIGH);
        orderChannel.setDescription("New orders and order status updates.");
        Uri notificationSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
        if (notificationSound == null) notificationSound = alarmSound;
        orderChannel.setSound(
                notificationSound,
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
        orderChannel.enableVibration(true);
        manager.createNotificationChannel(orderChannel);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        JSONArray pending = readPendingOrders();
        if (pending.length() == 0) {
            removeForegroundNotification();
            stopSelf(startId);
            return START_NOT_STICKY;
        }

        JSONObject order = pending.optJSONObject(0);
        startInForeground(buildAlarmNotification(order));
        startAlarm();
        return START_STICKY;
    }

    private void startInForeground(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIFICATION_ID, notification);
        }
    }

    private void startAlarm() {
        if (alarmPlayer != null) return;
        requestAudioFocus();

        Uri selected = selectedRingtone();
        Uri bundled = bundledRingtone();
        try {
            prepareAlarmPlayer(selected == null ? bundled : selected, bundled);
        } catch (Exception error) {
            if (selected != null && !selected.equals(bundled)) {
                Log.w("OwnerAlarmService", "Selected alarm sound is unavailable; using the bundled alarm.", error);
                try {
                    prepareAlarmPlayer(bundled, bundled);
                    return;
                } catch (Exception fallbackError) {
                    error = fallbackError;
                }
            }
            abandonAudioFocus();
            Log.e("OwnerAlarmService", "Could not initialize the bundled owner alarm.", error);
        }
    }

    private void prepareAlarmPlayer(Uri sound, Uri bundled) throws IOException {
        MediaPlayer player = new MediaPlayer();
        player.setWakeMode(getApplicationContext(), PowerManager.PARTIAL_WAKE_LOCK);
        player.setAudioAttributes(alarmAudioAttributes());
        player.setDataSource(this, sound);
        player.setLooping(true);
        player.setOnPreparedListener(preparedPlayer -> {
            if (alarmPlayer == preparedPlayer) {
                alarmPrepared = true;
                preparedPlayer.start();
            }
        });
        player.setOnErrorListener((failedPlayer, what, extra) -> {
            Log.e("OwnerAlarmService", "Owner alarm audio playback failed: " + what + "/" + extra);
            failedPlayer.release();
            if (alarmPlayer == failedPlayer) {
                alarmPlayer = null;
                alarmPrepared = false;
                if (!sound.equals(bundled)) {
                    try {
                        prepareAlarmPlayer(bundled, bundled);
                    } catch (Exception fallbackError) {
                        abandonAudioFocus();
                        Log.e("OwnerAlarmService", "Could not play the bundled owner alarm.", fallbackError);
                    }
                }
            }
            return true;
        });
        alarmPlayer = player;
        player.prepareAsync();
    }

    @SuppressWarnings("deprecation")
    private void requestAudioFocus() {
        if (audioManager == null) {
            Log.e("OwnerAlarmService", "Android audio service is unavailable.");
            return;
        }
        audioFocusChangeListener = focusChange -> {
            if (alarmPlayer == null || !alarmPrepared) return;
            if (focusChange == AudioManager.AUDIOFOCUS_GAIN) {
                alarmPlayer.setVolume(1f, 1f);
                if (!alarmPlayer.isPlaying()) alarmPlayer.start();
            } else if (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                if (alarmPlayer.isPlaying()) alarmPlayer.pause();
            } else if (focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) {
                alarmPlayer.setVolume(0.35f, 0.35f);
            } else if (focusChange == AudioManager.AUDIOFOCUS_LOSS) {
                Log.w("OwnerAlarmService", "Audio focus was lost while the owner alarm is active.");
            }
        };

        int result = audioManager.requestAudioFocus(
                audioFocusChangeListener,
                AudioManager.STREAM_ALARM,
                AudioManager.AUDIOFOCUS_GAIN);
        if (result != 1) {
            Log.w("OwnerAlarmService", "Alarm audio focus was not granted; attempting alarm playback with system audio settings.");
        }
    }

    @SuppressWarnings("deprecation")
    private void abandonAudioFocus() {
        if (audioManager == null || audioFocusChangeListener == null) return;
        audioManager.abandonAudioFocus(audioFocusChangeListener);
        audioFocusChangeListener = null;
    }

    private AudioAttributes alarmAudioAttributes() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
    }

    private void removeForegroundNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } else {
            stopForeground(true);
        }
    }

    private Uri selectedRingtone() {
        String saved = getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(RINGTONE_KEY, "");
        if (!saved.isEmpty()) return Uri.parse(saved);
        Uri systemAlarm = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        return systemAlarm;
    }

    private Uri bundledRingtone() {
        return Uri.parse("android.resource://" + getPackageName() + "/" + R.raw.owner_order_alarm);
    }

    private JSONArray readPendingOrders() {
        try {
            SharedPreferences preferences = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            synchronized (PENDING_LOCK) {
                return readArray(preferences, PENDING_KEY);
            }
        } catch (Exception error) {
            Log.e("OwnerAlarmService", "Could not read pending owner orders.", error);
            return new JSONArray();
        }
    }

    private Notification buildAlarmNotification(JSONObject order) {
        String orderId = order == null ? "" : order.optString("id");
        String orderNumber = order == null ? "New order" : order.optString("orderNumber", "New order");
        String amount = order == null ? "" : order.optString("orderAmount", "");
        String type = order == null ? "" : order.optString("orderType", "");
        String details = formatOrderDetails(orderNumber, amount, type);

        Intent stopIntent = new Intent(this, OwnerAlarmStopReceiver.class);
        PendingIntent stopPending = PendingIntent.getBroadcast(
                this,
                NOTIFICATION_ID,
                stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent openIntent = new Intent(this, MainActivity.class)
                .setAction(Intent.ACTION_VIEW)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("orderId", orderId)
                .putExtra("recipientRole", "owner");
        PendingIntent openPending = PendingIntent.getActivity(
                this,
                orderId.hashCode(),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String body = "A new order has been placed. Tap to view order details. " + details;
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("New Order Received — 7th Sky")
                .setContentText(body)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(openPending)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(R.drawable.ic_notification, "STOP ALARM", stopPending)
                .build();
    }

    private static String formatOrderDetails(String orderNumber, String amount, String type) {
        StringBuilder details = new StringBuilder("Order ID: ").append(orderNumber);
        if (amount != null && !amount.isEmpty()) details.append(" · ₹").append(amount);
        if (type != null && !type.isEmpty()) details.append(" · ").append(type);
        return details.toString();
    }

    @Override
    public void onDestroy() {
        if (alarmPlayer != null) {
            alarmPlayer.release();
            alarmPlayer = null;
        }
        alarmPrepared = false;
        abandonAudioFocus();
        removeForegroundNotification();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
