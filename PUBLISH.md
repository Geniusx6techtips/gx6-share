# Share GX6 — staged publish checklist for parent browser

> Rename note (30 Dec 2026): display name is now **Share GX6**
> (was GX6 Share in v1.0) — same app, settings/data stay.
> Package `com.geniusx6.gx6share`, repo `gx6-share` and APK
> asset pattern `GX6-Share-vX.Y.apk` are unchanged for the
> updater. Steps below are the original v1.0 staging; for a
> v1.1 release use title `Share GX6 1.1`,
> `release-notes-v1.1.md` and `GX6-Share-v1.1.apk`.

Created by GeniusX6 (Adhip Pandey). Do not publish until the
six-app apply/publish pass is done (browser contention).

1. Create public repo `Geniusx6techtips/gx6-share`, no README/
   licence/gitignore init, description:
   "GX6 Share — send photos, files and text between Android, iPhone
   and PC on home Wi-Fi. No account, no cloud, no compression. Free
   and unlimited. Created by GeniusX6 (Adhip Pandey)."
   Select it for Muse GitHub App access.
2. Push text source via connector snapshot (all .md/.kt/.kts/.xml/
   .sh/.txt/.yml/.py files except release-keystore/, app/build/,
   tests/build/). Never upload release-keystore/ or passwords.
3. Browser-upload binary icons preserving paths:
   - icon-512.png
   - app/src/main/res/mipmap-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/
     ic_launcher.png, ic_launcher_round.png,
     ic_launcher_foreground.png, ic_launcher_background.png
   - fdroid-metadata/com.geniusx6.gx6share/en-US/images/icon.png
4. Topics: android, file-sharing, wifi, kotlin, open-source,
   privacy, samsung
5. Release: tag `v1.0`, title `GX6 Share 1.0`, notes from
   `release-notes-v1.0.md`, assets:
   - `~/workspace/your_files/GX6-Share-v1.0.apk`
     sha256 fc995c9c6b515d3de657af3489ca2925c7076da1aa5361a9fed98653b4ca58e9
   - `SHA256SUMS.txt`
6. Verify live: repo public, README + icon render, release Latest,
   downloaded APK hash matches, updater endpoint
   api.github.com/repos/Geniusx6techtips/gx6-share/releases/latest
   returns v1.0 with GX6-Share-v1.0.apk.
7. Add to GX6 F-Droid repo: metadata staged in `fdroid-metadata/`
   (yml + en-US title/short/full/changelogs/1.txt + icon), then
   publish-fdroid.sh with the v1.0 APK.
8. Pin only if nothing else gets unpinned.
