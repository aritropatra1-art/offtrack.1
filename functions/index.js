// OffTrack photo-room backend (Firebase Cloud Functions, 1st-gen API).
// Each phone has a private "room" (its deviceId). A captured photo is uploaded to the room,
// and the trusted contact gets a short, EXPIRING link/token to view it. The raw image never
// travels by SMS and is deleted after it expires. Storage + Firestore are locked to clients;
// the only way in is a valid, unexpired token served by these functions (which use the Admin SDK).
const functions = require("firebase-functions/v1");
const admin = require("firebase-admin");
const crypto = require("crypto");

admin.initializeApp();
const db = admin.firestore();
const bucket = admin.storage().bucket();

const TTL_MS = 10 * 60 * 1000;          // a link lives 10 minutes
const MAX_BYTES = 8 * 1024 * 1024;      // reject photos larger than 8 MB

const sha256 = (s) => crypto.createHash("sha256").update(s).digest("hex");
const rand = (n) => crypto.randomBytes(n).toString("base64url");

// POST /uploadPhoto   headers: x-device-id, x-device-key   body: raw JPEG bytes
// -> { room, token, url, expiresAt }
exports.uploadPhoto = functions.runWith({ memory: "256MB" }).https.onRequest(async (req, res) => {
  try {
    if (req.method !== "POST") return res.status(405).send("POST only");
    const deviceId = String(req.get("x-device-id") || "");
    const key = String(req.get("x-device-key") || "");
    if (!deviceId || !key) return res.status(400).send("missing device id/key");
    const body = req.rawBody;
    if (!body || !body.length) return res.status(400).send("empty body");
    if (body.length > MAX_BYTES) return res.status(413).send("too large");

    // Per-device key check (trust the key presented on first use, then require it to match).
    const devRef = db.collection("devices").doc(deviceId);
    const dev = await devRef.get();
    const keyHash = sha256(key);
    if (!dev.exists) await devRef.set({ keyHash, createdAt: Date.now() });
    else if (dev.data().keyHash !== keyHash) return res.status(403).send("bad key");

    const photoId = rand(8);
    const token = rand(16);
    const path = `rooms/${deviceId}/${photoId}.jpg`;
    await bucket.file(path).save(body, { contentType: "image/jpeg", resumable: false });

    const expiresAt = Date.now() + TTL_MS;
    await db.collection("links").doc(token).set({ deviceId, photoId, path, createdAt: Date.now(), expiresAt });
    // Audit trail: who sent what, when. Kept even after the image is deleted, for a misuse report.
    await db.collection("audit").add({ type: "upload", deviceId, photoId, at: Date.now() });

    const base = `https://${req.get("host")}`;
    return res.json({ room: deviceId, token, url: `${base}/viewPhoto?room=${deviceId}&t=${token}`, expiresAt });
  } catch (e) {
    console.error(e);
    return res.status(500).send("error");
  }
});

// GET /viewPhoto?room=..&t=..   -> streams the JPEG, 410 once expired (and deletes it).
exports.viewPhoto = functions.https.onRequest(async (req, res) => {
  try {
    const token = String(req.query.t || "");
    if (!token) return res.status(400).send("missing token");
    const ref = db.collection("links").doc(token);
    const snap = await ref.get();
    if (!snap.exists) return res.status(410).send("link not found or expired");
    const link = snap.data();
    if (Date.now() > link.expiresAt) {
      try { await bucket.file(link.path).delete(); } catch (_) {}
      try { await ref.delete(); } catch (_) {}
      return res.status(410).send("link expired");
    }
    await db.collection("audit").add({ type: "view", deviceId: link.deviceId, photoId: link.photoId, at: Date.now() });
    const [buf] = await bucket.file(link.path).download();
    res.set("Content-Type", "image/jpeg");
    res.set("Cache-Control", "no-store");
    return res.status(200).send(buf);
  } catch (e) {
    console.error(e);
    return res.status(500).send("error");
  }
});

// Every 15 min: delete expired links and their stored images (needs the Blaze plan).
exports.cleanupExpired = functions.pubsub.schedule("every 15 minutes").onRun(async () => {
  const now = Date.now();
  const q = await db.collection("links").where("expiresAt", "<", now).limit(300).get();
  const batch = db.batch();
  for (const doc of q.docs) {
    try { await bucket.file(doc.data().path).delete(); } catch (_) {}
    batch.delete(doc.ref);
  }
  await batch.commit();
  return null;
});
