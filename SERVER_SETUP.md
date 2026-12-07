# OffTrack photo-room backend (Firebase)

This is the backend for the **protected photo viewer**. A captured photo is uploaded to the
phone's private *room*; the trusted contact gets a short **expiring link / code** by SMS and
views it in the in-app viewer. Storage and Firestore are locked — the only way in is a valid,
unexpired token served by the Cloud Functions.

## What you get

- `functions/index.js` — `uploadPhoto` (POST image → room), `viewPhoto` (serve, 410 after expiry),
  `cleanupExpired` (scheduled delete of expired photos).
- `firestore.rules`, `storage.rules` — deny all direct client access (functions use the Admin SDK).
- `firebase.json` — Hosting rewrites so both functions share one domain:
  `/uploadPhoto` and `/viewPhoto`.
- Links expire after **10 minutes** (change `TTL_MS` in `functions/index.js`).

## One-time setup

1. Install the CLI and log in:
   ```
   npm install -g firebase-tools
   firebase login
   ```
2. Create a Firebase project at <https://console.firebase.google.com> (or use an existing one).
   You need the **Blaze (pay-as-you-go)** plan — Cloud Functions + the scheduled cleanup require it.
   (Free tier covers a lot; you just need a card on file.)
3. In the project, enable **Cloud Firestore** and **Cloud Storage**.
4. Put your project ID in `.firebaserc` (replace `YOUR_FIREBASE_PROJECT_ID`), or run:
   ```
   firebase use --add
   ```
5. Install function deps:
   ```
   cd functions && npm install && cd ..
   ```

## Deploy

```
firebase deploy --only functions,firestore:rules,storage,hosting
```

After deploy, your base URL is:
```
https://<YOUR_PROJECT_ID>.web.app
```

## Point the app at it

In `secrets.properties` (local, gitignored) add:
```
FUNCTION_URL=https://<YOUR_PROJECT_ID>.web.app
```
Rebuild the app. Now `help-cam` uploads to the room and texts the recipient a room code + expiring
link; they open **OffTrack → "View a received photo"** and paste the room + code (or tap the link).

## Notes

- **Identity / audit:** every upload and view is written to the `audit` collection (deviceId,
  photoId, timestamp) and kept even after the image is deleted — the basis for a misuse report.
  For stronger accountability, add phone-number (OTP) verification at device registration later.
- **Expiry vs. one-view:** default is time-expiry (10 min). One-view is intentionally OFF, because
  some SMS apps pre-fetch link previews and would consume a single view.
- **Keyless on the app side:** the phone needs only `FUNCTION_URL`; it generates its own device
  id + secret key on first use. No `google-services.json` required.
