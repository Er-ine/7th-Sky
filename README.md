# 7th Sky Restaurant

React + Vite website with an Express + SQLite server. Orders are stored in a real database,
so the customer's phone, The Kitchen and the Owner desk all see the same live data.

## Run it

```sh
npm install
npm run dev
```

- Website: http://localhost:5173 (also reachable from phones on the same Wi-Fi at `http://<your-computer-ip>:5173`)
- API: http://localhost:3001 (started automatically by `npm run dev`)

Production: `npm run build` then `npm start` (Express serves the built site and the API on `PORT`).

## Staff logins

Defaults (change them for a real restaurant by copying `.env.example` to `.env`):

| Portal  | Username | Password   |
| ------- | -------- | ---------- |
| Kitchen | kitchen  | kitchen123 |
| Owner   | owner    | owner123   |

## How orders work

- Dine-in (via the table QR code): placed straight away, payment status **Not Paid**.
- Takeaway and delivery: customer picks card, UPI or QR and pays; the order is saved as **Paid**.
- The Kitchen changes the status from a dropdown. The options depend on the order type:
  - Dine-in: Placed, Preparing, Ready, Delivered, Completed
  - Delivery: Placed, Preparing, Ready, On the way, Completed
  - Takeaway: Placed, Preparing, Ready, At reception, Completed
- The customer's order page (`/order/<order number>`, or **Track order** in the menu) refreshes every
  4 seconds and shows the status (for example "At reception" shows as "Ready for pickup").
- The Owner desk shows all orders read-only.

## Notes

- The database file lives in `server/data/` (set `DATA_DIR` to use a different folder). When deploying,
  use a host with a persistent disk, otherwise the file is wiped on each restart.
- Payment is an in-app step only. No real payment gateway is connected, so no money is processed.
- Menu edits made on the Owner desk are still stored in that browser only.

## Cross-platform staff app

The customer website is a customer-only interface. Staff routes are enabled only when the React
bundle is running inside Capacitor.

Build and sync:

```sh
npm install
npm run build
npx cap sync
npm run android:open
npm run ios:open
```

Android:

- Register an Android app in Firebase Console with package ID `com.seventhsky.restaurant`,
  download its genuine `google-services.json`, and put it at
  `android/app/google-services.json`. Without it, the app logs that push is unavailable and
  remains usable; Android push registration is not attempted. The file is ignored by Git.
- Open the project in Android Studio and run on a physical or emulator device.
- Android 13+ notification permission is requested before push registration. Owner new-order
  alerts use a foreground media-playback service and a bundled looping alarm sound. Both the
  ongoing notification's STOP ALARM action and the Owner dashboard's STOP ALARM button stop the
  same service and acknowledge all currently pending orders. Pending order alerts are restored
  when the app is opened again. Android notification permission must be allowed for the foreground
  alert notification to be visible. Battery Saver and manufacturer background controls can still
  delay or stop delivery; on Vivo/Funtouch OS, allow background/autostart operation for the app.
  No boot receiver is installed. A pending order alarm is resumed when the Owner opens the app
  after a reboot; a new FCM order can also start a fresh alert when Android allows it.

iOS:

- Enable Push Notifications for the iOS app's bundle ID in Xcode and configure an APNs
  authentication key in Apple Developer (the `.p8` key, Key ID and Team ID) in Firebase
  Console under Project settings > Cloud Messaging. Provision the app with the matching push
  entitlement and test on a real device.
- Run on macOS/Xcode with CocoaPods.
- iOS notifications use Apple's supported notification APIs. A continuous alarm after the app is
  backgrounded or terminated is not guaranteed. Critical Alerts require a separate Apple
  entitlement and approval.
- The installed Capacitor iOS plugin emits an APNs device token, while this backend sends via
  Firebase Admin using FCM registration tokens. Therefore iOS devices are not currently enrolled
  for backend push delivery. This iOS project currently has no Firebase Messaging SDK integration
  or `GoogleService-Info.plist`; add the Firebase Messaging SDK, include the authentic plist in
  the Xcode app target, and register its FCM token with the backend (or add a separate APNs
  provider) before expecting iOS order pushes. Do not send the current raw APNs token through
  Firebase Admin.

Firebase:

- Android `google-services.json` is client configuration only; it is not an Admin credential.
  Separately provide the backend with a Firebase service account using either
  `FIREBASE_SERVICE_ACCOUNT_JSON` (the JSON value in the server's secret environment) or
  `GOOGLE_APPLICATION_CREDENTIALS` (path to a securely mounted service-account file).
  Create/download the Admin SDK service-account key in Google Cloud IAM for the same Firebase
  project; keep it in your deployment secret store or outside the repository. `FIREBASE_PROJECT_ID`
  may be set to pin the Admin SDK project.
- For Render, open the 7th-Sky web service's **Environment** settings and add
  `FIREBASE_SERVICE_ACCOUNT_JSON` as a secret containing the service-account JSON (or use a securely
  mounted file with `GOOGLE_APPLICATION_CREDENTIALS`). Set `FIREBASE_PROJECT_ID` to the matching
  Firebase project ID if needed, save, and redeploy. Never paste the private key into chat, the
  Android config, or a frontend environment variable.
- Never put service-account JSON/private keys in the web bundle or commit them to the repository.
- Android Owner and Kitchen devices register their FCM token through the authenticated
  `POST /api/staff/devices` endpoint. Order creation and status updates continue to work if FCM
  delivery fails; failures are logged and order events remain available through SSE/polling.

Backend configuration:

- Copy `.env.example` to `.env` and replace every placeholder secret/password.
- `SESSION_SECRET` protects staff bearer sessions.
- Keep `DATA_DIR` or `DB_PATH` pointed at persistent storage on Render.
- `VITE_API_BASE_URL` defaults to the production API, `https://seventh-sky.onrender.com`. Keep it
  pointed at that backend for the Android build; the client value is a public API URL, not a secret.