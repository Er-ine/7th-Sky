import { Preferences } from '@capacitor/preferences';
import { PushNotifications } from '@capacitor/push-notifications';
import { Capacitor, registerPlugin } from '@capacitor/core';
import { api } from './api.js';

const OwnerAlarm = registerPlugin('OwnerAlarm');
const deviceTokenKey = '7sky-staff-device-token';
const previousDeviceTokenKey = '7sky-staff-previous-device-token';
let pushListenersRegistered = false;

const pendingKey = '7sky-owner-pending-orders';

function dispatchOrderOpen(data) {
  if (!data?.orderId || !['owner', 'kitchen'].includes(data.role)) return;
  window.dispatchEvent(new CustomEvent('7sky:open-order', {
    detail: { orderId: data.orderId, role: data.role },
  }));
}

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

export async function stopOwnerAlarm() {
  if (Capacitor.getPlatform() === 'android') await OwnerAlarm.stop();
  return readPendingOwnerOrders();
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

  const [session, savedToken, previousToken] = await Promise.all([
    readSecureSession(),
    Preferences.get({ key: deviceTokenKey }),
    Preferences.get({ key: previousDeviceTokenKey }),
  ]);
  if (!session?.token || !savedToken.value) return;

  for (let attempt = 0; attempt < 3; attempt += 1) {
    try {
      await api('/api/staff/devices', {
        method: 'POST',
        token: session.token,
        body: {
          token: savedToken.value,
          platform,
          ...(previousToken.value ? { previousToken: previousToken.value } : {}),
        },
      });
      if (previousToken.value) await Preferences.remove({ key: previousDeviceTokenKey });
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
  if (platform === 'ios') {
    console.warn('[push] iOS currently supplies an APNs token, not an FCM token; backend registration requires an iOS Firebase Messaging token.');
    return;
  }

  if (!pushListenersRegistered) {
    await PushNotifications.addListener('registration', async (event) => {
      try {
        const previous = await Preferences.get({ key: deviceTokenKey });
        if (previous.value && previous.value !== event.value) {
          await Preferences.set({ key: previousDeviceTokenKey, value: previous.value });
        }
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
      if (data.recipientRole === 'owner'
          && data.eventType === 'created'
          && data.orderId
          && data.alarm === 'repeat') {
        OwnerAlarm.start({
          orderId: data.orderId,
          orderNumber: data.orderNumber || data.orderId,
          orderAmount: data.orderAmount || '',
          orderType: data.orderType || '',
        }).catch((error) => {
          console.error('[alarm] Unable to persist or start owner order alarm:', error);
        });
      }
    });
    await OwnerAlarm.addListener('orderNotificationActionPerformed', (data) => {
      dispatchOrderOpen(data);
    });
    pushListenersRegistered = true;
  }

  const firebaseResult = await OwnerAlarm.isFirebaseConfigured();
  if (firebaseResult?.configured) {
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
  } else {
    console.warn('[push] Android push registration skipped: add the Firebase Android configuration at android/app/google-services.json.');
  }

  const permissions = await PushNotifications.checkPermissions();
  let notificationsAllowed = permissions.receive === 'granted';
  if (!notificationsAllowed) {
    const requested = await PushNotifications.requestPermissions();
    notificationsAllowed = requested.receive === 'granted';
    if (!notificationsAllowed) {
      console.warn('[push] Notification permission was not granted; staff can continue using the app.');
    }
  }

  try {
    const launchOrder = await OwnerAlarm.getLaunchOrder();
    dispatchOrderOpen(launchOrder);
    await OwnerAlarm.resumePendingAlarm();
  } catch (error) {
    console.error('[alarm] Unable to restore the pending owner alarm or notification route:', error);
  }

  if (!firebaseResult?.configured || !notificationsAllowed) return;

  try {
    await PushNotifications.register();
  } catch (error) {
    console.error('[push] Registration failed; staff can continue using the app:', error);
  }
}
