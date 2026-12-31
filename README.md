# Share GX6

**Send photos, files and text between Android, iPhone and PC on your
home Wi-Fi. No account, no cloud, no compression. Free and unlimited.**

Created by **GeniusX6 (Adhip Pandey)**. Same app, new name:
Share GX6 was called GX6 Share in v1.0 — your settings and
data stay, and v1.1 installs straight over v1.0.

![Share GX6 icon](icon-512.png)

## What's new in 1.1

- **New name: Share GX6** (was GX6 Share) — same app, your
  settings and data stay. Received files still land in the
  **GX6 Share** folder, so nothing moves.

Polished professional refresh: GX design system, light/dark/system
themes, clear loading/empty/offline/error states, one-time
dismissible tips, 48dp+ accessible targets, tidier Settings/About/
Licences, and a polished browser page for other devices. All 1.0
function is unchanged. See `CHANGELOG.md`.

## How it works

1. On the Android phone, open Share GX6 and tap **Start receiving**.
2. Scan the QR code with the other device's camera — iPhone and PC
   just use their browser, nothing to install on their side — or
   open the shown address and type the 6-digit PIN.
3. Send photos/files/text from the web page. The phone owner approves
   before anything is saved (or turns on auto-accept).
4. Files land at original quality in the **GX6 Share** folder
   (Pictures/Movies/Music/Downloads, by type).

Sending the other way: pick photos/files or type text in the **Send**
tab, choose a Share GX6 device found on your Wi-Fi (or type its
address and PIN), and send. App-to-app sends are SHA-256 verified.
You can also share files *for download* and share text both ways,
and share into Share GX6 from other Android apps.

## Honest security note

Share GX6 uses **plain HTTP on your local network**, protected
by a 6-digit PIN, expiring sessions, lockout after wrong PINs, and
approval before saving. That is right for **trusted home Wi-Fi** —
do not use it on public or shared Wi-Fi. Encrypted transport is on
the roadmap; this app will never claim encryption it does not have.
Keep Share GX6 open while receiving. Interrupted sends restart from
the beginning (no resume yet).

No account, no cloud, no ads, no analytics, no tracking. Files go
device-to-device on your network; the only internet use is the
optional update check against GitHub Releases.

## Permissions

- Internet / network state / Wi-Fi state / Wi-Fi multicast: run the
  local server and find Share GX6 devices on your Wi-Fi.
- Install unknown apps (optional, revocable, GitHub build only):
  only so the in-app updater can offer Android's install prompt;
  you tap Install once. The F-Droid build (`fdroid` flavour) has
  no self-updater and no install permission at all — updates come
  from F-Droid. INTERNET stays in the F-Droid build because
  Android requires it for local Wi-Fi sockets; that build only
  ever talks to devices on your local network.

Files come from the Android system picker. Share GX6 never scans
your photos, contacts or messages.

## Install

Download `GX6-Share-v1.1.apk` from
[Releases](https://github.com/Geniusx6techtips/gx6-share/releases),
verify it against `SHA256SUMS.txt`, and install (Android 8.0+).
Future updates arrive in-app with their changelog (GitHub build),
or through F-Droid (F-Droid build, no self-updater).

## Build

`./build-apk.sh` builds debug + release-signed APKs with no Gradle
or Android Studio needed (JDK 17, Kotlin compiler, Android SDK 34).
`./run-tests.sh` runs JVM tests plus a curl loopback proof of the
server. No third-party app libraries; the Kotlin standard library
(Apache-2.0) is bundled — see `THIRD-PARTY-LICENSES.md`.

## Licence

MIT — see `LICENSE`. Copyright (c) 2026 GeniusX6 (Adhip Pandey).

Share GX6 by GeniusX6 (Adhip Pandey) is an independent, unofficial
app. It is not affiliated with, endorsed by, or sponsored by Apple,
Samsung or Google. All product and company names are trademarks of
their respective owners and are used only to describe compatibility.

More free GX6 apps: GX6 Find, GX6 Remote, GX6 Cam, GX6 Sound,
GX6 Sentinel, GX6 Turbo — https://github.com/Geniusx6techtips
