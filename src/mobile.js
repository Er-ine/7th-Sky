import { Preferences } from '@capacitor/preferences';
import { PushNotifications } from '@capacitor/push-notifications';
import { Capacitor, registerPlugin } from '@capacitor/core';
import { api } from './api.js';

const OwnerAlarm = registerPlugin('OwnerAlarm');
const deviceTokenKey = '7sky-staff-device-token';
let pushListenersRegistered = false;

const pendingKey = '7sky-owner-pending-orders';

export async function readSecureSession() {
  const saved = await Preferences.get({ key: '7sky-secure-session' });
  if (!saved.value) return null;
  try {
    return JSON.parse(saved.value);
  } catch {
    return null;
  }
}

export async function writeSecureSession(session) {
  if (!session) {
    await Preferences.remove({ key: '7sky-secure-session' });
    return;
  }
  await Preferences.set({ key: '7sky-secure-session', value: JSON.stringify(session) });
}

export async function addPendingOwnerOrder(order) {
  const result = await Preferences.get({ key: pendingKey });
  let pending = [];
  try {
    pending = result.value ? JSON.parse(result.value) : [];
  } catch {
    pending = [];
  }
  if (!pending.some((item) => item.id === order.id)) {
    pending.push(order);
    await Preferences.set({ key: pendingKey, value: JSON.stringify(pending) });
  }
  return pending;
}

export async function acknowledgeOwnerOrder(orderId) {
  if (Capacitor.getPlatform() === 'android') {
    await OwnerAlarm.acknowledgeOrder({ orderId });
    return readPendingOwnerOrders();
  }

  const result = await Preferences.get({ key: pendingKey });
  let pending = [];
  try {
    pending = result.value ? JSON.parse(result.value) : [];
  } catch {
    pending = [];
  }
  pending = pending.filter((item) => item.id !== orderId);
  await Preferences.set({ key: pendingKey, value: JSON.stringify(pending) });
  return pending;
}

export async function readPendingOwnerOrders() {
  const result = await Preferences.get({ key: pendingKey });
  try {
    return result.value ? JSON.parse(result.value) : [];
  } catch {
    return [];
  }
}

export async function chooseOwnerAlarmRingtone() {
  if (Capacitor.getPlatform() !== 'android') return null;
  try {
    const result = await OwnerAlarm.chooseRingtone();
    return result?.uri ? String(result.uri) : null;
  } catch (error) {
    console.error('[alarm] Unable to choose owner alarm ringtone:', error);
    throw error;
  }
}

export async function registerStaffDevice() {
  const platform = Capacitor.getPlatform();
  if (!['android', 'ios'].includes(platform)) return;
  if (platform === 'ios') {
    console.warn('[push] iOS currently supplies an APNs token, not an FCM token; backend registration requires an iOS Firebase Messaging token.');
    return;
  }

  const [session, savedToken] = await Promise.all([
    readSecureSession(),
    Preferences.get({ key: deviceTokenKey }),
  ]);
  if (!session?.token || !savedToken.value) return;

  for (let attempt = 0; attempt < 3; attempt += 1) {
    try {
      await api('/api/staff/devices', {
        method: 'POST',
        token: session.token,
        body: { token: savedToken.value, platform },
      });
      return;
    } catch (error) {
      if (attempt === 2 || (error.status >= 400 && error.status < 500)) throw error;
      await new Promise((resolve) => window.setTimeout(resolve, 500 * (attempt + 1)));
    }
  }
}

export async function initializeMobileStaff() {
  const platform = Capacitor.getPlatform();
  if (!Capacitor.isNativePlatform() || !['android', 'ios'].includes(platform)) return;

  if (platform === 'android') {
    const firebaseResult = await OwnerAlarm.isFirebaseConfigured();
    if (!firebaseResult?.configured) {
      console.warn('[push] Android push registration skipped: add the Firebase Android configuration at android/app/google-services.json.');
      return;
    }
    await PushNotifications.createChannel({
      id: '7th-sky-orders',
      name: '7th Sky order updates',
      description: 'Order status updates',
      importance: 5,
      vibration: true,
      sound: 'default',
    }).catch((error) => {
      console.error('[push] Could not create the order-update notification channel:', error);
    });
  }

  const permissions = await PushNotifications.checkPermissions();
  if (permissions.receive !== 'granted') {
    const requested = await PushNotifications.requestPermissions();
    if (requested.receive !== 'granted') {
      console.warn('[push] Notification permission was not granted; staff can continue using the app.');
      return;
    }
  }

  if (!pushListenersRegistered) {
    pushListenersRegistered = true;
    await PushNotifications.addListener('registration', async (event) => {
      try {
        await Preferences.set({ key: deviceTokenKey, value: event.value });
        await registerStaffDevice();
      } catch (error) {
        console.error('[push] Device token registration failed:', error);
      }
    });
    await PushNotifications.addListener('registrationError', (error) => {
      console.error('[push] Native push registration failed:', error);
    });
    await PushNotifications.addListener('pushNotificationReceived', (event) => {
      const data = event.notification?.data || {};
      if (data.eventType === 'created' && data.orderId && data.alarm === 'repeat') {
        const order = {
          id: data.orderId,
          orderNumber: data.orderNumber || data.orderId,
          status: data.status || 'Placed',
        };
        addPendingOwnerOrder(order).then(() => {
          if (platform === 'android') {
            return OwnerAlarm.start({
              orderId: order.id,
              orderNumber: order.orderNumber,
            });
          }
          return undefined;
        }).catch((error) => {
          console.error('[alarm] Unable to persist or start owner order alarm:', error);
        });
      }
    });
  }

  try {
    await PushNotifications.register();
  } catch (error) {
    console.error('[push] Registration failed; staff can continue using the app:', error);
  }
}
