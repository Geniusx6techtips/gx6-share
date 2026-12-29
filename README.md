# GX6 Share

**Send photos, files and text between Android, iPhone and PC on your
home Wi-Fi. No account, no cloud, no compression. Free and unlimited.**

Created by **GeniusX6 (Adhip Pandey)**.

![GX6 Share icon](icon-512.png)

## How it works

1. On the Android phone, open GX6 Share and tap **Start receiving**.
2. Scan the QR code with the other device's camera — iPhone and PC
   just use their browser, nothing to install on their side — or
   open the shown address and type the 6-digit PIN.
3. Send photos/files/text from the web page. The phone owner approves
   before anything is saved (or turns on auto-accept).
4. Files land at original quality in the **GX6 Share** folder
   (Pictures/Movies/Music/Downloads, by type).

Sending the other way: pick photos/files or type text in the **Send**
tab, choose a GX6 Share device found on your Wi-Fi (or type its
address and PIN), and send. App-to-app sends are SHA-256 verified.
You can also share files *for download* and share text both ways,
and share into GX6 Share from other Android apps.

## Honest security note

GX6 Share v1.0 uses **plain HTTP on your local network**, protected
by a 6-digit PIN, expiring sessions, lockout after wrong PINs, and
approval before saving. That is right for **trusted home Wi-Fi** —
do not use it on public or shared Wi-Fi. Encrypted transport is on
the roadmap; this app will never claim encryption it does not have.
Keep GX6 Share open while receiving. Interrupted sends restart from
the beginning (no resume in v1.0).

No account, no cloud, no ads, no analytics, no tracking. Files go
device-to-device on your network; the only internet use is the
optional update check against GitHub Releases.

## Permissions

- Internet / network state / Wi-Fi state / Wi-Fi multicast: run the
  local server and find GX6 Share devices on your Wi-Fi.
- Install unknown apps (optional, revocable): only so the in-app
  updater can offer Android's install prompt; you tap Install once.

Files come from the Android system picker. GX6 Share never scans
your photos, contacts or messages.

## Install

Download `GX6-Share-v1.0.apk` from
[Releases](https://github.com/Geniusx6techtips/gx6-share/releases),
verify it against `SHA256SUMS.txt`, and install (Android 8.0+).
Future updates arrive in-app with their changelog, and through the
GX6 F-Droid repo.

## Build

`./build-apk.sh` builds debug + release-signed APKs with no Gradle
or Android Studio needed (JDK 17, Kotlin compiler, Android SDK 34).
`./run-tests.sh` runs JVM tests plus a curl loopback proof of the
server. No third-party app libraries; the Kotlin standard library
(Apache-2.0) is bundled — see `THIRD-PARTY-LICENSES.md`.

## Licence

MIT — see `LICENSE`. Copyright (c) 2026 GeniusX6 (Adhip Pandey).

GX6 Share by GeniusX6 (Adhip Pandey) is an independent, unofficial
app. It is not affiliated with, endorsed by, or sponsored by Apple,
Samsung or Google. All product and company names are trademarks of
their respective owners and are used only to describe compatibility.

More free GX6 apps: GX6 Find, GX6 Remote, GX6 Cam, GX6 Sound,
GX6 Sentinel, GX6 Turbo — https://github.com/Geniusx6techtips
