# Releasing Share GX6

Created by GeniusX6 (Adhip Pandey). Same push-update flow as every
GX6 app, so installed copies prompt with the changelog.

1. Bump `versionCode`/`versionName` in `app/build.gradle.kts`,
   `build-apk.sh` and `MainActivity.VERSION`.
2. Add the `CHANGELOG.md` entry and update What's new text.
3. `./run-tests.sh` — all tests must pass.
4. `./build-apk.sh` — release-signed with the existing key in
   `release-keystore/` (gitignored, never commit, back up offline
   twice). Verify signer matches the previous release.
5. Copy the release APK to `GX6-Share-vX.Y.apk`, refresh
   `SHA256SUMS.txt` with its SHA-256.
6. Push source to `Geniusx6techtips/gx6-share` (text via connector
   snapshot; icon PNGs via browser upload — never silently drop).
7. Create GitHub release `vX.Y` titled `Share GX6 X.Y`
   (display name since v1.1; repo `gx6-share` and asset
   `GX6-Share-vX.Y.apk` stay unchanged for the updater) with the
   changelog as notes, attaching `GX6-Share-vX.Y.apk` +
   `SHA256SUMS.txt`. Installed apps check
   `releases/latest` and prompt with the notes.
8. Add the APK + `changelogs/<versionCode>.txt` to the GX6 F-Droid
   repo with `publish-fdroid.sh`.
9. Verify live: release is Latest, downloaded APK hash matches,
   in-app Check for updates says up to date on the new version.
