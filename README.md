# FitsMate

An Android app for travelling with a DWARF mini or ZWO Seestar S50 smart telescope: browse its files, preview
JPG and FITS images, and (coming next) copy or move them to phone storage or a USB-C NVMe drive.

## Status

Milestone 1, read over WiFi:

- Connects to the telescope's FTP server (`192.168.88.1`, guest login) over its WiFi, routing
  traffic over WiFi even when mobile data is on.
- Lists captures as sessions (target, date, exposure, gain, size) with thumbnails and filters.
- Previews JPG and PNG with pinch zoom, and FITS with an automatic stretch and the full header.
- Night mode with an all-red theme.

Google Drive as a destination needs a one-time setup: see [docs/google-drive-setup.md](docs/google-drive-setup.md).

Planned: USB cable access and phone-to-drive backup.

## Install

Every push to `main` builds a debug APK and publishes it on the
[latest release](../../releases/latest). On your phone, open that page, tap `fitsmate-debug.apk`,
and open the download (allow installs from your browser when Android asks).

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
