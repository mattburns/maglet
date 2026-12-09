# Maglet

A magic slate for Android. Draw something, tap the wooden frame three times, and
it appears on someone else's slate on the same Wi-Fi, drawn by an invisible hand.

No accounts, no cloud, no internet: slates find each other on the local network
and talk directly.

**Every message is visible to everyone on the network**, not only the person it
was sent to. That is deliberate (it is for a family), and the slate says so on
the list of names and at the top of the history.

## Install on a Galaxy Tab S9

Do this on each tablet (and each phone that wants to join).

1. On the tablet, open **Samsung Internet** or **Chrome** and go to
   **https://github.com/mattburns/maglet/releases/latest/download/maglet.apk**
2. When the download finishes, tap **Open** (or find it in *My Files → Downloads*).
3. The first time, Android says the browser isn't allowed to install apps.
   Tap **Settings**, switch on **Allow from this source**, then go back and tap **Install**.
   - If *Auto Blocker* stops it: *Settings → Security and privacy → Auto Blocker → Off*,
     install, then turn it back on.
   - If *Play Protect* asks, choose **Install anyway** (the app is not on the Play Store).
4. Open **Maglet**. Write your name on the parchment and tap the wooden frame three times.
5. The slate then asks for two things, each on its own page. Say **Allow** to both:
   - **Notifications**, so it can chime when a message arrives while it is asleep.
   - **Battery** ("let the app always run in the background"), so Samsung doesn't
     put it to sleep.
6. Check the battery setting stuck, because Samsung is strict about this:
   *Settings → Apps → Maglet → Battery →* **Unrestricted**. Also make sure Maglet is
   not listed under *Settings → Battery → Background usage limits → Sleeping apps /
   Deep sleeping apps*.

**Updating:** download `maglet.apk` again from the same link and open it. It installs
over the top and keeps the name and history, because every build is signed with the
same key.

All the slates must be on the **same Wi-Fi network**. Guest networks and some mesh
systems block devices from seeing each other ("client isolation"); if nobody appears,
check that first.

## Using it

- **Choose who it's for.** The parchment lists the handwritten names of everyone
  nearby. Tap one.
- **Draw.** S Pen pressure changes the line; fingers work too. While the pen is in
  use, fingers and palms are ignored.
- **Tap the wooden frame three times to send.** Five times wipes the slate without
  sending. There is no eraser and no undo.
- Tap the name in the corner to go back to the list.
- A message for you draws itself on your slate with a chime. If you are in the middle
  of a drawing it waits behind a small golden star; tap the star, or it appears when
  you next send or wipe.
- **The eye carved into the frame** opens the history: every message anyone has sent,
  newest first. Tap one to see it full size. Tap the eye again to return.

To change a name, clear the app's data (*Settings → Apps → Maglet → Storage → Clear
data*) and write a new one. The slate then counts as a new witch.

## How it works

- `core/` is plain Kotlin with no Android in it: the stroke model, the tap counter,
  the message store and the sync protocol, all unit-tested (including two in-process
  slates reconciling their history, and the same over real sockets).
- `app/` is the Android app: one full-screen view drawn entirely in code, a foreground
  service (type `connectedDevice`), and Android NSD (mDNS, `_maglet._tcp`) for discovery.
- The service is light on the battery. It holds no permanent locks: an arriving
  connection wakes the tablet, and the CPU is kept awake only while that connection is
  dealt with. On screen a slate searches continuously and re-greets everyone twice a
  minute; off screen it only answers, and wakes for a few seconds every quarter of an
  hour or so to look around and catch up.
- Each slate runs a small TCP server. Every message is sent to every peer, tagged
  with who it is from and to. When two slates meet they compare message ids and fetch
  whatever each is missing, so a slate that was off catches up. Each keeps the most
  recent 500 messages, stored as strokes (points and pressure), not pictures.

## Building

GitHub Actions builds on every push (`.github/workflows/build.yml`): it runs the tests,
builds the APK, and publishes it as a GitHub Release.

Signing uses four repository secrets, under *Settings → Secrets and variables → Actions*:

| Secret | What it is |
| --- | --- |
| `KEYSTORE_BASE64` | the keystore file, base64-encoded |
| `KEYSTORE_PASSWORD` | the keystore's password |
| `KEY_ALIAS` | the key's alias |
| `KEY_PASSWORD` | the key's password |

The keystore itself is never committed. **Keep a copy of it and its password somewhere
safe**: if it is lost, new builds cannot update the installed app and every device has
to uninstall and start again.

Without the secrets (for example a pull request from a fork) the workflow builds a
debug APK instead and, on pushes, publishes it as a pre-release that is not meant for
the tablets.

To build locally: `./gradlew test :app:assembleDebug` (needs JDK 17+ and the Android SDK).

## Credits

Handwriting font: [Loved by the King](https://fonts.google.com/specimen/Loved+by+the+King)
by Kimberly Geswein, SIL Open Font License. The chime is synthesised by `tools/make_chime.py`. The frame, parchment and
icons are drawn in code. This is a family project and is not affiliated with any
television programme or broadcaster.
