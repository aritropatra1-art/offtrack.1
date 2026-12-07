# offtrack

Emergency anti-loss app for **your own Android phone**. Text a command from a trusted number and the phone obeys. Everything uses the **same code**: `command <your-code>` (e.g. `help-locate 4821`).

| SMS command | Action |
|---|---|
| `help-locate` | Lock + guard, then location by SMS (rate slows as battery drops). Adds the live map if online. |
| `help-locatefast` | Same, but always the fast 30 s rate. |
| `help-tracklive` | Live location over **internet** to your map; falls back to SMS when offline. |
| `help-lock` | Just lock the phone and raise the guard. |
| `help-ring` | Ring loudly at full volume, even on silent/vibrate (volume can't be turned down). |
| `help-flash` | Turn on the flashlight (help-stop turns it off). |
| `help-call` | Call back the trusted number that sent the command. |
| `help-status` | Battery %, connection, nearby Wi-Fi + Bluetooth. |
| `help-cam` | Silent photo from the camera. |
| `help-hideapp` | Disguise the app as a Calculator so the thief can't find it. |
| `help-unhideapp` | Put the icon back. |
| `help-delete` | Lock the whole phone, then wipe your files/photos (keeps offtrack + saved numbers). |
| `help-unlock` | Remove the guard remotely. |
| `help-stop` | Stop tracking / ringing. |
| `help-reset` | Full factory reset (**irreversible**). |

Every command is rejected unless it comes from a **trusted number** and carries your **code**. Spoofed sender IDs are why the code matters — keep it private.

## Internet live tracking
When the phone has internet, every location fix is also pushed to a Firebase Realtime Database, and `viewer/index.html` shows it on a live map with a moving orange trail. `help-tracklive` prefers the map (and only texts if the internet drops, to save SMS cost). `help-locate` texts as usual *and* feeds the map when online. If `DB_URL`/`DB_KEY` aren't set, everything still works over SMS — you just don't get the map.

## Setup
1. `cp secrets.properties.example secrets.properties` and fill in your numbers, PIN, lock password, Firebase URL and key. This file is gitignored: never commit it.
2. Firebase: create a Realtime Database and set these rules (replace `YOUR_KEY` with your `DB_KEY`):
   ```json
   {"rules":{".read":false,".write":false,"loc":{"$k":{".read":"$k==='YOUR_KEY'",".write":"$k==='YOUR_KEY'"}}}}
   ```
3. Open the project in Android Studio (it creates the Gradle wrapper) and install on the phone, or push to GitHub and download the APK from the Actions run.
4. Open the app, grant permissions, enable Device Admin, set location to "Allow all the time", and disable battery optimization.
5. Optional but recommended, from a PC: `adb shell dpm set-device-owner com.example.helpsos/.AdminReceiver` (phone must have no accounts). Needed for setting a new password, forcing GPS/Wi-Fi on and blocking airplane mode.
6. Open `viewer/index.html` in a browser; it asks for the DB URL and key once and stores them locally.

## Turning location on by itself
Android only allows this with one of two one-time setups (run from a PC with USB debugging on):
- Easiest: `adb shell pm grant com.example.helpsos android.permission.WRITE_SECURE_SETTINGS`
- Or make the app device owner (see step 5), which also does it on Android 11+.
After either, `help-locate` switches location on if it was off. The checklist row "Can turn location on by itself" shows ✅ when ready.

## What needs setup? (nothing for the basics)
| Level | Setup | What it gives you |
|---|---|---|
| 1. In-app only (no PC) | Tap the ❌ rows: permissions + **Device admin** | SMS trigger, screen lock, location SMS every 5 s, **remote factory reset** |
| 2. One adb command (PC) | `adb shell pm grant com.example.helpsos android.permission.WRITE_SECURE_SETTINGS` | Also turns location on by itself |
| 3. Device owner (PC) | `adb shell dpm set-device-owner ...` | Also sets a new lock password, forces Wi-Fi on, blocks airplane mode |

## Remote reset
`help-reset <PIN>` factory-resets the phone and needs only Device admin (level 1). The app texts "Factory reset started." first. Toggles in the app: switch remote reset on/off, also erase SD card, also erase eSIM (off by default: erasing an eSIM deletes that mobile line). After a reset, Google's factory-reset protection still asks for your Google account, which stops a thief reusing the phone. A reset cannot be undone.

## Alerts to your saved numbers
When `help-locate` arrives, the phone (1) texts every trusted number "LOST PHONE - please help" with its model and IMEI, (2) sends the first location fix to all of them (later fixes go only to the sender), and (3) rings them one by one for 30 s each (the sender is skipped). Switch texts/calls on or off in the app.
- **Voice message:** Android does not let apps speak into a normal phone call, so the call is a ring plus the caller ID; the explanation is in the text.
- **IMEI:** Android 10+ blocks apps from reading it unless the app is device owner. Dial `*#06#`, then save it once in the app (Alerts section) and it is texted every time.
- **Calls** need the Call permission row ✅ and may be blocked by some phones from the background.

## Choose which functions run
The **Functions** section in the app has a switch for each action: lock screen, new lock password, location texts, turn location on, force Wi-Fi / block airplane mode, text numbers, call numbers, remote reset. Everything defaults to ON; switch off what you don't want.

## Publishing to everyone
- **Set your own PIN first:** the app ignores all SMS commands until the user saves their own command PIN, so no shared default PIN is ever live.
- **Google Play:** Play restricts RECEIVE_SMS to default SMS/Phone/Assistant apps (SEND_SMS has an "emergency alerts" use case). An SMS-triggered anti-theft app will very likely be rejected, so distribute the APK from GitHub Releases, your own site or F-Droid, or build a Play version that is triggered over the internet instead of by incoming SMS.
- **Force location / internet for ordinary users:** apps cannot do this. Device owner and `adb` are for power users only. Realistic approach: ask for "Allow all the time" location and keep location on at setup, and keep Google Find Hub as the internet-based backup.
- **Be transparent:** keep the launcher icon and the tracking notification (never hide the app), add a privacy policy, and make clear it is for the user's own phone.

## Limits
- Android does not let apps turn mobile data on, lock individual apps, or read WhatsApp/Telegram messages.
- Without device owner it can only lock the screen (no new password).
- SMS sender IDs can be spoofed, hence the PIN. Keep the PIN private.
- Test `help-locate` first. Do **not** test `help-reset` on a phone you care about.
- Use only on devices you own. Keep Google Find Hub enabled as a backup.

## License
**Proprietary — all rights reserved.** See `LICENSE`. Third-party open-source components are listed in `THIRD-PARTY-NOTICES.md`.

Commercial-launch checklist:
- Set your own map tile provider (`TILE_URL` in the viewer) — the default OSM tile server is not for commercial use.
- Google Play review: the SMS/Call permissions, the Accessibility guard, and the device-admin factory reset all need policy declarations/justification.

## Trusted numbers
Add them inside the app: type a number or pick a contact (Trusted numbers section). Numbers can also be baked in at build time via `TRUSTED=` in `secrets.properties`. Matching uses the last 10 digits, so `+91 98765 43210` and `098765 43210` are the same person.

## Build troubleshooting
- The GitHub Action builds with Gradle 8.7, JDK 17, Android SDK 34, so no wrapper file is needed. Download the APK from the finished run's **Artifacts**.
- APKs built on GitHub use placeholder secrets (PIN `123456`). The numbers you add in the app work either way, but for your own PIN build locally with your `secrets.properties`.
- If the Action fails, open the failed step and send me the red error lines.

## Custom lock (in the app)
The **Custom lock** section lets you set your own command PIN and your own lock-screen password on the phone itself. They are stored privately on the device and never in git, so the placeholder PIN `123456` in the repo is irrelevant once you set yours. Until you save your own, the placeholders from the build are used.

## Works with the app closed? (one-SMS trigger)
The SMS receiver is registered in the manifest, so Android wakes the app for one incoming SMS even if it is closed or the phone is asleep. For that to work:
1. Open the app **once** after installing, and never "Force stop" it (that disables the receiver until you open it again).
2. All rows in the checklist are ✅, especially SMS, "Location: Allow all the time", Device admin and Battery: no restrictions.
3. Send the command as a normal **SMS** from a trusted number. RCS / "chat features" messages are not delivered to apps as SMS.
4. Xiaomi / Oppo / Vivo / Samsung: also allow Autostart and set battery to "Unrestricted" for offtrack.
5. The lock happens first and does not depend on location, so the phone locks even if tracking is blocked. Check the in-app Log if something didn't happen.

## Feature status
| Feature | Status |
|---|---|
| Trigger by SMS code word + PIN | Done |
| Lock screen | Done (needs Device admin) |
| Set new lock password | Done, needs device owner (adb) |
| Location SMS every 5 s with Maps link | Done |
| Turn location on if off | Done, after one adb command (see above) |
| Force Wi-Fi on, block airplane mode | Device owner only |
| Mobile data on | Not possible for apps |
| Lock every individual app with its own PIN | Not real on Android; whole-phone guard used instead (stronger) |
| Factory reset | Done (`help-reset`), needs only Device admin, with on/off, SD card and eSIM options |
| Trusted numbers (type or pick contact) | Done |
| Custom PIN + lock password in app | Done |
| Text all trusted numbers (lost + IMEI + location) | Done |
| Call trusted numbers one by one | Done (ring only, no spoken message possible) |
| Internet live map | **On** — pushes every fix to Firebase; `viewer/index.html` shows the moving trail |
| Ring loudly over silent (`help-ring`) | Done |
| Lock only (`help-lock`) | Done |
| Disguise app as Calculator | Done |
| App-open password (offtrack locks itself) | Done |
| Remote delete of files/photos (`help-delete`) | Partial — see "What help-delete really does" |

## What help-delete really does
`help-delete` now does two things, in this order:

1. **Locks the whole phone down first** — it locks the screen and raises the guard, so every app, quick settings, airplane mode and the power menu are blocked behind your offtrack lock password **+ fingerprint**. This is how "everything that can't be deleted gets locked": the phone itself becomes unusable to the thief, which covers every app and account at once. It unlocks only with your offtrack password + fingerprint, or remotely with `help-unlock`.
2. **Deletes your files** — photos (DCIM, Pictures), Downloads, Documents, Movies, Music, WhatsApp/Telegram/Snapchat media, screenshots. With **All files access** granted it reaches everything in shared storage; without it, only media. offtrack and your saved trusted numbers are kept.

Honest limits (no app can beat these):
- It **cannot** uninstall other apps, remove your Google/email accounts, or wipe another app's data. No Android app can — not even a device owner — short of a full factory reset. That's why step 1 *locks* them instead: a locked phone is just as useless to a thief as a wiped one.
- A separate per-app PIN on each app (AppLock-style) would be **weaker** than step 1, not stronger: it relies on the same accessibility overlay and is bypassed the same ways, while step 1 already locks every app behind the system keyguard. So offtrack locks the whole phone rather than faking per-app PINs.
- For a true "new phone" wipe, use `help-reset` — the only thing that clears accounts and apps, and it erases offtrack too.
- To reach all files, open the app and grant **All files access** (Settings > Apps > offtrack > Permissions).

## Disguise as a Calculator (`help-hideapp` / `help-unhideapp`)
- `help-hideapp` changes the home-screen **icon and name to "Calculator"**. Tapping it opens a real, working calculator — a thief sees nothing unusual. SMS commands and the guard keep working underneath.
- **To get the real app back:** open the calculator, type your **command code** and press **=** . (Also works: dial `*#*#6338725#*#*`, or send `help-unhideapp`.)
- Disguising is stronger than plain icon-hiding, which Android 10+ often blocks. On a few OEM launchers the icon may need a moment or a home-screen refresh to swap; SMS control is unaffected either way.

## Sending captured photos
A photo can only leave the phone over the **internet** (it's uploaded to the online connector when there's a connection). Android gives apps **no** way to auto-send an image through SMS (text-only), WhatsApp, or RCS, so **with no internet, a captured photo stays on the phone** until a connection returns.

## Preset ring tone
`help-ring` uses the system alarm by default. To use your own tone, drop an audio file named `alarm` (e.g. `alarm.ogg`) into `app/src/main/res/raw/` — offtrack picks it up automatically.

## App-open password (offtrack locks itself)
Set an **app-open password** in "Your code & lock". After that, opening offtrack asks for it first, so even someone holding the unlocked phone can't open offtrack and change your settings or trusted numbers. Entering the calculator secret (code + =) counts as unlocking. This is separate from your command code and your guard lock password — three independent secrets.

## New commands
| Command | Does |
|---|---|
| `help-tracklive <code>` | Live location over internet to your map (`viewer/index.html`). Texts instead only if offline. |
| `help-lock <code>` | Locks the phone and raises the guard, nothing else. |
| `help-ring <code>` | Rings at full alarm volume through silent/vibrate for up to 3 min, or until `help-stop`. |
| `help-status <code>` | One SMS: battery % + charging, connection, nearby Wi-Fi names, paired Bluetooth names. |
| `help-cam <code>` | One silent photo, saved on the phone; uploaded for viewing when online. |
| `help-hideapp` / `help-unhideapp` | Hide / restore the launcher icon. |
| `help-delete <code>` | Wipe your files/photos (see limits above). |
| `help-stop <code>` | Stop tracking and ringing. |
| `help-unlock <code>` | Remove the guard remotely. |
| `help-reset <code>` | Factory reset. |

## Battery-aware tracking speed
`help-locate` starts at a fast rate and automatically slows down as the battery drops, so the phone doesn't die mid-search:
| Battery | Update every |
|---|---|
| above 20% | 30 s |
| 20% or below | 1 min |
| 15% or below | 2 min |
| 10% or below | 3 min |
| 5% or below | 5 min |

Send `help-locatefast <PIN>` instead if you want the fast 30 s rate regardless of battery, for example in a genuine emergency.

## What I could not build, and why
- **Deleting other apps / accounts while keeping offtrack.** Covered above under "What help-delete really does" — Android has no selective-wipe API; only a full factory reset (`help-reset`) clears accounts and apps, and it removes offtrack too.
- **Guaranteed icon hiding.** Android 10+ blocks many apps from hiding their launcher icon; `help-hideapp` works on some phones, not all. SMS control is unaffected.
- **Blocking the phone from being powered off.** No app, at any permission level including device owner, can stop someone holding the power button. This is a hardware-level action Android does not let any app intercept.
- **A plain SMS carrying a photo.** SMS is text-only. A photo needs the internet connector (now on when `DB_URL`/`DB_KEY` are set).
- **Nearby Wi-Fi/Bluetooth being complete or instant.** Android throttles background Wi-Fi scans to a few per two minutes, and lists only already-paired Bluetooth devices without a slower, separate discovery scan. `help-status` reports what's available instantly rather than waiting.
- **A fully invisible photo capture.** Since Android 12, a green camera-in-use dot is shown by the OS itself whenever any app uses the camera, and nothing, not even a device owner, can suppress it.

## Guard screen (no PC setup)
After `help-locate` / `help-locatefast`, a full-screen lock covers the phone, including the lock screen and the top edge, so the thief can't pull down quick settings to turn on airplane mode or turn off location. The power menu is closed as soon as it opens.

**To remove it:** type your app lock password on the guard's keypad → unlock the phone normally (if it has a screen lock) → confirm fingerprint/face. If the fingerprint step is cancelled or not done within 90 s, the guard comes back. Remote: text `help-unlock <PIN>`.

**Setup (all in the app, no adb):** set your own lock password; set up a fingerprint or face in Android settings; turn on Settings > Accessibility > offtrack guard (if it's greyed out: App info > ⋮ > Allow restricted settings). Leave "Guard screen" switched on in Functions.

**Extra safety nets**
- If airplane mode or location still gets switched (e.g. by a hardware shortcut), the guard opens quick settings itself and taps the tile back. Tile names differ by phone, so check the Log.
- 5 wrong passwords: 30 s wait (growing each time), and the number that sent `help-locate` gets an SMS.
- After a reboot the guard reappears by itself. It is stored in direct-boot storage, so this happens before the phone is first unlocked.
- No fingerprint/face on the phone: the password alone removes it, so you can't lock yourself out.

**What it can't block**
- A forced restart (holding power + volume for about 10 s). Turn on your phone's "require unlock to power off" setting if it has one.
- A voice assistant on the lock screen ("turn on airplane mode"). Turn off Assistant on the lock screen.
- Power-menu detection matches English button text ("Power off", "Restart"). Phones in other languages may need words added to `powerWords` in `Guard.kt`.
- Removing the SIM card. The phone stays locked and keeps tracking over Wi-Fi if the online connector is on.

**Test first:** turn the guard on with the in-app Test button, try pulling down quick settings, opening the power menu, rebooting, then unlocking with password + fingerprint. Keep a second phone ready to send `help-unlock <PIN>`.
