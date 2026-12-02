# FitsMate

An Android app for travelling with a DWARF mini smart telescope: browse its files, preview
JPG and FITS images, and (coming next) copy or move them to phone storage or a USB-C NVMe drive.

## Status

Milestone 1, read over WiFi:

- Connects to the telescope's FTP server (`192.168.88.1`, guest login) over its WiFi, routing
  traffic over WiFi even when mobile data is on.
- Lists captures as sessions (target, date, exposure, gain, size) with thumbnails and filters.
- Previews JPG and PNG with pinch zoom, and FITS with an automatic stretch and the full header.
- Night mode with an all-red theme.

Planned: copy to phone or NVMe drive with resume, USB cable access, move (copy, verify, delete),
and phone-to-drive backup.

## Install

Every push builds a debug APK on GitHub Actions. Open the latest run under **Actions → Build**,
download `fitsmate-debug-apk`, unzip it and open the `.apk` on your phone (allow installs from
your browser or file manager when Android asks).

## Build locally

Needs JDK 17+ and the Android SDK (API 35).

```
./gradlew :app:assembleDebug        # APK in app/build/outputs/apk/debug/
FITSMATE_CORE_ONLY=1 ./gradlew :core:test   # core logic only, no Android SDK needed
```

## Layout

- `core/`: plain Kotlin, no Android. FTP client, DWARF folder parsing, `shotsInfo.json`, FITS
  decoding and auto-stretch. Tested against a fake FTP server laid out like the telescope.
- `app/`: the Android app (Jetpack Compose).
