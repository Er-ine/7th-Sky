import express from 'express';
import Database from 'better-sqlite3';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { initialMenu } from '../src/data.js';
import { notificationStatus, notifyNewOrder } from './notify.js';

// Load .env (Node 20.12+/22+); the server still runs with defaults if there is no .env file.
try {
  process.loadEnvFile();
} catch {
  /* no .env file */
}

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const rootDir = path.join(__dirname, '..');
const dataDir = process.env.DATA_DIR || path.join(__dirname, 'data');
const port = Number(process.env.PORT) || 3001;

fs.mkdirSync(dataDir, { recursive: true });

/* ---------- configuration (works with no .env; override in production) ---------- */
const staffAccounts = {
  kitchen: {
    username: (process.env.KITCHEN_USERNAME || 'kitchen').toLowerCase(),
    password: process.env.KITCHEN_PASSWORD || 'kitchen123',
  },
  owner: {
    username: (process.env.OWNER_USERNAME || 'owner').toLowerCase(),
    password: process.env.OWNER_PASSWORD || 'owner123',
  },
};

function loadSecret() {
  if (process.env.SESSION_SECRET) return process.env.SESSION_SECRET;
  const file = path.join(dataDir, 'session-secret.txt');
  try {
    return fs.readFileSync(file, 'utf8').trim();
  } catch {
    const secret = crypto.randomBytes(32).toString('hex');
    fs.writeFileSync(file, secret);
    return secret;
  }
}
const sessionSecret = loadSecret();

/* ---------- order rules ---------- */
const orderTypes = ['dine-in', 'takeaway', 'delivery'];
const statusFlows = {
  'dine-in': ['Placed', 'Preparing', 'Ready', 'Delivered', 'Completed'],
  delivery: ['Placed', 'Preparing', 'Ready', 'On the way', 'Completed'],
  takeaway: ['Placed', 'Preparing', 'Ready', 'At reception', 'Completed'],
};
const paidMethods = ['card', 'upi', 'qr'];

/* ---------- database ---------- */
const db = new Database(process.env.DB_PATH || path.join(dataDir, 'orders-live.db'));
db.pragma('journal_mode = WAL');
db.pragma('foreign_keys = ON');
db.exec(`
  CREATE TABLE IF NOT EXISTS push_devices (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    username TEXT NOT NULL,
    role TEXT NOT NULL,
    platform TEXT NOT NULL,
    token TEXT NOT NULL UNIQUE,
    acknowledged_orders TEXT NOT NULL DEFAULT '',
    updated_at TEXT NOT NULL
  );
  CREATE TABLE IF NOT EXISTS notification_deliveries (
    order_id TEXT NOT NULL,
    device_token TEXT NOT NULL,
    role TEXT NOT NULL,
    delivered_at TEXT NOT NULL,
    PRIMARY KEY (order_id, device_token)
  );
  CREATE TABLE IF NOT EXISTS notification_delivery_events (
    order_id TEXT NOT NULL,
    device_token TEXT NOT NULL,
    event_key TEXT NOT NULL,
    delivered_at TEXT NOT NULL,
    PRIMARY KEY (order_id, device_token, event_key)
  );
  CREATE TABLE IF NOT EXISTS menu_items (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    category TEXT NOT NULL,
    price INTEGER NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    image TEXT NOT NULL DEFAULT '',
    available INTEGER NOT NULL DEFAULT 1
  );
  CREATE TABLE IF NOT EXISTS business_settings (
    key TEXT PRIMARY KEY,
    value TEXT NOT NULL
  );
  CREATE TABLE IF NOT EXISTS orders (
    id TEXT PRIMARY KEY,
    checkout_attempt_id TEXT UNIQUE,
    order_type TEXT NOT NULL,
    table_number TEXT NOT NULL DEFAULT '',
    customer_name TEXT NOT NULL DEFAULT '',
    phone TEXT NOT NULL DEFAULT '',
    delivery_address TEXT NOT NULL DEFAULT '',
    instructions TEXT NOT NULL DEFAULT '',
    payment_method TEXT NOT NULL,
    payment_status TEXT NOT NULL,
    status TEXT NOT NULL,
    subtotal INTEGER NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
  );
  CREATE TABLE IF NOT EXISTS order_items (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    order_id TEXT NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    item_id TEXT NOT NULL,
    name TEXT NOT NULL,
    price INTEGER NOT NULL,
    quantity INTEGER NOT NULL,
    image TEXT NOT NULL DEFAULT ''
  );
  CREATE INDEX IF NOT EXISTS idx_items_order ON order_items(order_id);
  CREATE INDEX IF NOT EXISTS idx_orders_created ON orders(created_at);
`);

if (db.prepare('SELECT COUNT(*) AS count FROM menu_items').get().count === 0) {
  const seedMenu = db.prepare(`
    INSERT INTO menu_items (id, name, category, price, description, image, available)
    VALUES (?, ?, ?, ?, ?, ?, ?)
  `);
  const seed = db.transaction((items) => items.forEach((item) => seedMenu.run(
    item.id, item.name, item.category, item.price, item.description, item.image, item.available ? 1 : 0,
  )));
  seed(initialMenu);
}

const insertOrder = db.prepare(`
  INSERT INTO orders (id, checkout_attempt_id, order_type, table_number, customer_name, phone, delivery_address,
    instructions, payment_method, payment_status, status, subtotal, created_at, updated_at)
  VALUES (@id, @checkout_attempt_id, @order_type, @table_number, @customer_name, @phone, @delivery_address,
    @instructions, @payment_method, @payment_status, @status, @subtotal, @created_at, @updated_at)
`);
const insertItem = db.prepare(`
  INSERT INTO order_items (order_id, item_id, name, price, quantity, image) VALUES (?, ?, ?, ?, ?, ?)
`);
const selectOrder = db.prepare('SELECT * FROM orders WHERE id = ?');
const selectOrderByAttempt = db.prepare('SELECT * FROM orders WHERE checkout_attempt_id = ?');
const selectAllOrders = db.prepare('SELECT * FROM orders ORDER BY created_at DESC');
const selectItems = db.prepare('SELECT * FROM order_items WHERE order_id = ? ORDER BY id');
const updateStatus = db.prepare('UPDATE orders SET status = ?, updated_at = ? WHERE id = ?');
const upsertDevice = db.prepare(`
  INSERT INTO push_devices (username, role, platform, token, acknowledged_orders, updated_at)
  VALUES (?, ?, ?, ?, '', ?)
  ON CONFLICT(token) DO UPDATE SET username=excluded.username, role=excluded.role,
    platform=excluded.platform, updated_at=excluded.updated_at
`);
const deleteDevice = db.prepare('DELETE FROM push_devices WHERE token = ?');
const listDevices = db.prepare('SELECT token, role, platform FROM push_devices WHERE role = ?');

const createOrderTx = db.transaction((order, items) => {
  insertOrder.run(order);
  items.forEach((item) => insertItem.run(order.id, item.id, item.name, item.price, item.quantity, item.image));
});

function shapeOrder(row, { includePrivate }) {
  const items = selectItems.all(row.id).map((item) => ({
    id: item.item_id,
    name: item.name,
    price: item.price,
    quantity: item.quantity,
    image: item.image,
  }));
  const order = {
    id: row.id,
    orderNumber: row.id,
    orderType: row.order_type,
    table: row.table_number,
    customerName: row.customer_name,
    paymentMethod: row.payment_method,
    paymentStatus: row.payment_status,
    status: row.status,
    subtotal: row.subtotal,
    items,
    createdAt: row.created_at,
    updatedAt: row.updated_at,
  };
  if (includePrivate) {
    order.phone = row.phone;
    order.deliveryAddress = row.delivery_address;
    order.instructions = row.instructions;
    order.checkoutAttemptId = row.checkout_attempt_id || '';
  }
  return order;
}

async function notifyRegisteredDevices(order, eventType) {
  const serviceAccount = process.env.FIREBASE_SERVICE_ACCOUNT_JSON;
  const applicationCredentials = process.env.GOOGLE_APPLICATION_CREDENTIALS;
  if (!serviceAccount && !applicationCredentials) {
    if (listDevices.all('owner').length || listDevices.all('kitchen').length) {
      console.warn('[fcm] Registered devices are waiting for Firebase Admin credentials.');
    }
    return;
  }

  let admin;
  try {
    admin = (await import('firebase-admin')).default;
  } catch (error) {
    console.error('[fcm] Could not load Firebase Admin SDK:', error.message);
    return;
  }
  if (!admin.apps.length) {
    try {
      admin.initializeApp({
        credential: serviceAccount
          ? admin.credential.cert(JSON.parse(serviceAccount))
          : admin.credential.applicationDefault(),
        ...(process.env.FIREBASE_PROJECT_ID ? { projectId: process.env.FIREBASE_PROJECT_ID } : {}),
      });
    } catch (error) {
      console.error('[fcm] Firebase Admin initialization failed:', error.message);
      return;
    }
  }
  const roles = ['owner', 'kitchen'];
  const eventKey = eventType === 'created' ? 'created' : `status:${order.status}`;
  for (const role of roles) {
    const devices = listDevices.all(role);
    for (const device of devices) {
      if (device.platform !== 'android') {
        console.warn('[fcm] Skipping iOS device token: the current Capacitor plugin returns an APNs token, not an FCM registration token.');
        continue;
      }
      const inserted = db.prepare(`
        INSERT OR IGNORE INTO notification_delivery_events (order_id, device_token, event_key, delivered_at)
        VALUES (?, ?, ?, ?)
      `).run(order.id, device.token, eventKey, new Date().toISOString());
      if (inserted.changes !== 1) continue;
      const title = eventType === 'created'
        ? 'New Order Received — 7th Sky'
        : 'Order Update — 7th Sky';
      const orderDetails = [
        `Order ID: ${order.orderNumber}`,
        Number.isFinite(Number(order.subtotal)) ? `Amount: ₹${order.subtotal}` : '',
        order.orderType ? `Type: ${order.orderType}` : '',
      ].filter(Boolean).join(' · ');
      const body = eventType === 'created'
        ? `A new order has been placed. Tap to view order details. ${orderDetails}`
        : `${order.orderNumber} is now ${order.status}.`;
      const ownerAlarm = role === 'owner' && eventType === 'created';
      const message = {
        token: device.token,
        data: {
          orderId: String(order.id),
          orderNumber: String(order.orderNumber),
          orderAmount: String(order.subtotal ?? ''),
          orderType: String(order.orderType ?? ''),
          status: String(order.status),
          eventType,
          recipientRole: role,
          alarm: ownerAlarm ? 'repeat' : 'none',
        },
        android: {
          priority: 'high',
          ...(!ownerAlarm ? {
            notification: {
              channelId: '7th-sky-orders',
              title,
              body,
              sound: 'default',
              tag: `7sky-order-${order.id}`,
            },
          } : {}),
        },
        apns: {
          headers: { 'apns-priority': '10' },
          payload: { aps: { alert: { title, body }, sound: 'default', 'content-available': 1 } },
        },
      };

      let delivered = false;
      for (let attempt = 0; attempt < 3 && !delivered; attempt += 1) {
        try {
          await admin.messaging().send(message);
          delivered = true;
        } catch (error) {
          const invalidToken = [
            'messaging/invalid-registration-token',
            'messaging/registration-token-not-registered',
          ].includes(error.code);
          if (invalidToken) {
            deleteDevice.run(device.token);
            console.warn(`[fcm] Removed an invalid ${role} device token.`);
            break;
          }
          if (attempt === 2) {
            console.error(`[fcm] ${role} token delivery failed after retries:`, error.message);
          } else {
            await new Promise((resolve) => setTimeout(resolve, 250 * (attempt + 1)));
          }
        }
      }
      if (!delivered) {
        db.prepare(`
          DELETE FROM notification_delivery_events
          WHERE order_id = ? AND device_token = ? AND event_key = ?
        `).run(order.id, device.token, eventKey);
      }
    }
  }
}

function newOrderId() {
  const alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';
  const date = new Date().toISOString().slice(2, 10).replaceAll('-', '');
  for (let attempt = 0; attempt < 10; attempt += 1) {
    const bytes = crypto.randomBytes(6);
    const suffix = Array.from(bytes, (byte) => alphabet[byte % alphabet.length]).join('');
    const id = `7S-${date}-${suffix}`;
    if (!selectOrder.get(id)) return id;
  }
  throw new Error('Could not generate a unique order number.');
}

/* ---------- auth ---------- */
const sign = (value) => crypto.createHmac('sha256', sessionSecret).update(value).digest('base64url');

function createToken(role, username) {
  const payload = Buffer.from(JSON.stringify({ role, username, exp: Date.now() + 1000 * 60 * 60 * 12 })).toString('base64url');
  return `${payload}.${sign(payload)}`;
}

function readToken(token) {
  if (!token || !token.includes('.')) return null;
  const [payload, signature] = token.split('.');
  const expected = sign(payload);
  const a = Buffer.from(signature || '');
  const b = Buffer.from(expected);
  if (a.length !== b.length || !crypto.timingSafeEqual(a, b)) return null;
  try {
    const data = JSON.parse(Buffer.from(payload, 'base64url').toString('utf8'));
    return data.exp > Date.now() ? data : null;
  } catch {
    return null;
  }
}

function requireRole(...roles) {
  return (req, res, next) => {
    const header = req.get('authorization') || '';
    const bearer = header.startsWith('Bearer ') ? header.slice(7) : '';
    const session = readToken(bearer || String(req.query.token || ''));
    if (!session || !roles.includes(session.role)) {
      res.status(401).json({ error: 'Please sign in again.' });
      return;
    }
    req.session = session;
    next();
  };
}

const safeEqual = (a, b) => {
  const left = crypto.createHash('sha256').update(String(a)).digest();
  const right = crypto.createHash('sha256').update(String(b)).digest();
  return crypto.timingSafeEqual(left, right);
};

const loginAttempts = new Map();
function loginThrottled(ip) {
  const now = Date.now();
  const recent = (loginAttempts.get(ip) || []).filter((time) => now - time < 60_000);
  recent.push(now);
  loginAttempts.set(ip, recent);
  return recent.length > 10;
}

/* ---------- app ---------- */
const app = express();
app.disable('x-powered-by');

const allowedOrigins = new Set([
  'https://localhost',
  'http://localhost',
  'http://localhost:5173',
]);

app.use((req, res, next) => {
  const origin = req.headers.origin;

  if (origin && allowedOrigins.has(origin)) {
    res.setHeader('Access-Control-Allow-Origin', origin);
    res.setHeader('Vary', 'Origin');
    res.setHeader('Access-Control-Allow-Methods', 'GET, POST, PATCH, PUT, DELETE, OPTIONS');
    res.setHeader('Access-Control-Allow-Headers', 'Content-Type, Authorization');
  }

  if (req.method === 'OPTIONS') {
    return res.sendStatus(origin && allowedOrigins.has(origin) ? 204 : 403);
  }

  next();
});
app.use(express.json({ limit: '100kb' }));

const orderSubscribers = new Set();

function publishOrderEvent(type, order) {
  const payload = `event: orders\ndata: ${JSON.stringify({ type, order })}\n\n`;
  for (const subscriber of orderSubscribers) subscriber.write(payload);
}

const route = (handler) => (req, res, next) => {
  try {
    handler(req, res, next);
  } catch (error) {
    next(error);
  }
};

app.get('/api/health', route((req, res) => {
  const { count } = db.prepare('SELECT COUNT(*) AS count FROM orders').get();
  res.json({ ok: true, orders: count });
}));

app.get('/api/staff/events', requireRole('kitchen', 'owner'), route((req, res) => {
  res.status(200);
  res.set({
    'Content-Type': 'text/event-stream',
    'Cache-Control': 'no-cache, no-transform',
    Connection: 'keep-alive',
  });
  res.flushHeaders?.();
  res.write(': connected\n\n');
  orderSubscribers.add(res);
  req.on('close', () => orderSubscribers.delete(res));
}));

app.post('/api/login', route((req, res) => {
  if (loginThrottled(req.ip)) {
    res.status(429).json({ error: 'Too many attempts. Wait a minute and try again.' });
    return;
  }
  const { username = '', password = '', role = '' } = req.body || {};
  const account = staffAccounts[role];
  const userMatches = account && String(username).trim().toLowerCase() === account.username;
  if (!account || !userMatches || !safeEqual(password, account.password)) {
    res.status(401).json({ error: `Those details don’t match the ${role || 'staff'} account.` });
    return;
  }
  res.json({ username: account.username, role, token: createToken(role, account.username) });
}));

app.post('/api/staff/devices', requireRole('kitchen', 'owner'), route((req, res) => {
  const token = String(req.body?.token || '').trim().slice(0, 4096);
  const previousToken = String(req.body?.previousToken || '').trim().slice(0, 4096);
  const platform = String(req.body?.platform || '').trim().slice(0, 20);
  if (!token || !['android', 'ios'].includes(platform)) {
    res.status(400).json({ error: 'A valid device token and platform are required.' });
    return;
  }
  const updatedAt = new Date().toISOString();
  db.transaction(() => {
    if (previousToken && previousToken !== token) deleteDevice.run(previousToken);
    upsertDevice.run(req.session.username, req.session.role, platform, token, updatedAt);
  })();
  res.status(204).end();
}));

app.delete('/api/staff/devices', requireRole('kitchen', 'owner'), route((req, res) => {
  const token = String(req.body?.token || '').trim();
  if (token) deleteDevice.run(token);
  res.status(204).end();
}));

app.post('/api/orders', route((req, res) => {
  const body = req.body || {};
  const orderType = body.orderType;
  if (!orderTypes.includes(orderType)) {
    res.status(400).json({ error: 'Choose dine-in, takeaway or delivery.' });
    return;
  }
  const rawItems = Array.isArray(body.items) ? body.items : [];
  const items = rawItems.map((item) => ({
    id: String(item?.id || '').slice(0, 80),
    name: String(item?.name || '').trim().slice(0, 120),
    price: Math.round(Number(item?.price)),
    quantity: Math.round(Number(item?.quantity)),
    image: String(item?.image || '').slice(0, 300),
  }));
  if (!items.length || items.length > 60 || items.some((item) => !item.id || !item.name || !(item.price > 0) || !(item.quantity >= 1 && item.quantity <= 50))) {
    res.status(400).json({ error: 'Your order has no valid items.' });
    return;
  }
  const attemptId = String(body.checkoutAttemptId || '').slice(0, 80);
  if (attemptId) {
    const existing = selectOrderByAttempt.get(attemptId);
    if (existing) {
      res.json(shapeOrder(existing, { includePrivate: true }));
      return;
    }
  }

  let tableNumber = '';
  let customerName = String(body.customerName || '').trim().slice(0, 80);
  let phone = '';
  let deliveryAddress = '';
  let paymentMethod = 'pay-at-restaurant';
  let paymentStatus = 'Not Paid';

  if (orderType === 'dine-in') {
    const table = Number(body.table);
    if (!Number.isInteger(table) || table < 1 || table > 99) {
      res.status(400).json({ error: 'A valid table number is required for dine-in orders.' });
      return;
    }
    tableNumber = String(table);
    customerName = customerName || `Table ${table} guest`;
  } else {
    phone = String(body.phone || '');
    if (!customerName) {
      res.status(400).json({ error: 'Please enter your name.' });
      return;
    }
    if (!/^[6-9]\d{9}$/.test(phone)) {
      res.status(400).json({ error: 'Enter a valid 10-digit Indian mobile number.' });
      return;
    }
    if (orderType === 'delivery') {
      deliveryAddress = String(body.deliveryAddress || '').trim().slice(0, 300);
      if (!deliveryAddress) {
        res.status(400).json({ error: 'Please enter a delivery address.' });
        return;
      }
    }
    if (!paidMethods.includes(body.paymentMethod)) {
      res.status(400).json({ error: 'Choose a payment method.' });
      return;
    }
    paymentMethod = body.paymentMethod;
    paymentStatus = 'Paid';
  }

  const now = new Date().toISOString();
  const order = {
    id: newOrderId(),
    checkout_attempt_id: attemptId || null,
    order_type: orderType,
    table_number: tableNumber,
    customer_name: customerName,
    phone,
    delivery_address: deliveryAddress,
    instructions: String(body.instructions || '').trim().slice(0, 300),
    payment_method: paymentMethod,
    payment_status: paymentStatus,
    status: 'Placed',
    subtotal: items.reduce((total, item) => total + item.price * item.quantity, 0),
    created_at: now,
    updated_at: now,
  };
  createOrderTx(order, items);
  const created = shapeOrder(selectOrder.get(order.id), { includePrivate: true });
  publishOrderEvent('created', created);
  notifyNewOrder(created).catch((error) => console.error('[notify] unexpected error:', error));
  notifyRegisteredDevices(created, 'created').catch((error) => console.error('[fcm] unexpected error:', error));
  res.status(201).json(created);
}));

app.get('/api/orders', requireRole('kitchen', 'owner'), route((req, res) => {
  res.json(selectAllOrders.all().map((row) => shapeOrder(row, { includePrivate: true })));
}));

app.get('/api/menu', route((req, res) => {
  res.json(db.prepare('SELECT id, name, category, price, description, image, available FROM menu_items').all().map((item) => ({
    ...item,
    available: Boolean(item.available),
  })));
}));

app.post('/api/menu', requireRole('owner'), route((req, res) => {
  const body = req.body || {};
  const id = String(body.id || '').trim().slice(0, 80);
  if (!id || !String(body.name || '').trim() || !String(body.category || '').trim() || !(Number(body.price) > 0)) {
    res.status(400).json({ error: 'A valid menu item is required.' });
    return;
  }
  db.prepare(`
    INSERT INTO menu_items (id, name, category, price, description, image, available)
    VALUES (?, ?, ?, ?, ?, ?, ?)
    ON CONFLICT(id) DO UPDATE SET name=excluded.name, category=excluded.category, price=excluded.price,
      description=excluded.description, image=excluded.image, available=excluded.available
  `).run(id, String(body.name).trim(), String(body.category).trim(), Math.round(Number(body.price)),
    String(body.description || '').trim(), String(body.image || '').trim(), body.available === false ? 0 : 1);
  res.status(201).json(db.prepare('SELECT * FROM menu_items WHERE id = ?').get(id));
}));

app.delete('/api/menu/:id', requireRole('owner'), route((req, res) => {
  const deleted = db.prepare('DELETE FROM menu_items WHERE id = ?').run(String(req.params.id)).changes;
  if (!deleted) {
    res.status(404).json({ error: 'Menu item not found.' });
    return;
  }
  res.status(204).end();
}));

app.get('/api/settings/tables', requireRole('owner'), route((req, res) => {
  const count = db.prepare("SELECT value FROM business_settings WHERE key = 'table_count'").get();
  res.json({ tableCount: count ? Number(count.value) : 50 });
}));

app.put('/api/settings/tables', requireRole('owner'), route((req, res) => {
  const tableCount = Number(req.body?.tableCount);
  if (!Number.isInteger(tableCount) || tableCount < 1 || tableCount > 50) {
    res.status(400).json({ error: 'Table count must be from 1 to 50.' });
    return;
  }
  db.prepare("INSERT INTO business_settings (key, value) VALUES ('table_count', ?) ON CONFLICT(key) DO UPDATE SET value=excluded.value").run(String(tableCount));
  res.json({ tableCount });
}));

app.get('/api/orders/:id', route((req, res) => {
  const row = selectOrder.get(String(req.params.id).toUpperCase());
  if (!row) {
    res.status(404).json({ error: 'We couldn’t find that order.' });
    return;
  }
  res.json(shapeOrder(row, { includePrivate: false }));
}));

app.patch('/api/orders/:id/status', requireRole('kitchen'), route((req, res) => {
  const row = selectOrder.get(String(req.params.id).toUpperCase());
  if (!row) {
    res.status(404).json({ error: 'Order not found.' });
    return;
  }
  const status = String(req.body?.status || '');
  if (!statusFlows[row.order_type].includes(status)) {
    res.status(400).json({ error: `“${status}” is not a valid status for a ${row.order_type} order.` });
    return;
  }
  const currentIndex = statusFlows[row.order_type].indexOf(row.status);
  const requestedIndex = statusFlows[row.order_type].indexOf(status);
  if (requestedIndex < currentIndex) {
    res.status(409).json({ error: 'An order status cannot move backwards.' });
    return;
  }
  if (requestedIndex !== currentIndex && requestedIndex !== currentIndex + 1) {
    res.status(409).json({ error: 'Statuses must move in the existing workflow order.' });
    return;
  }
  updateStatus.run(status, new Date().toISOString(), row.id);
  const updated = shapeOrder(selectOrder.get(row.id), { includePrivate: true });
  publishOrderEvent('updated', updated);
  notifyRegisteredDevices(updated, 'status').catch((error) => console.error('[fcm] unexpected error:', error));
  res.json(updated);
}));

app.use('/api', (req, res) => res.status(404).json({ error: 'Not found.' }));

/* ---------- serve the built website in production ---------- */
const distDir = path.join(rootDir, 'dist');
if (fs.existsSync(distDir)) {
  app.use(express.static(distDir));
  app.use((req, res, next) => {
    if (req.method !== 'GET') return next();
    res.sendFile(path.join(distDir, 'index.html'));
    return undefined;
  });
}

// eslint-disable-next-line no-unused-vars
app.use((error, req, res, next) => {
  console.error(`[${new Date().toISOString()}] ${req.method} ${req.originalUrl}`, error);
  res.status(500).json({ error: 'Something went wrong on the server. Please try again.' });
});

app.listen(port, () => {
  console.log(`7th Sky server running on http://localhost:${port}`);
  const channels = notificationStatus();
  console.log(`Order alerts: ntfy ${channels.ntfy ? 'ON' : 'OFF'}, email ${channels.email ? 'ON' : 'OFF'}`);
});