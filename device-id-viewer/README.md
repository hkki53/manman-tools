# Device ID Viewer （设备编号查看）

An Android app that shows the device identifiers your phone exposes to apps,
all read **on-device**. It declares **no `INTERNET` permission**, so nothing
can leave the phone.

## What it shows

- Android ID (SSAID)
- OAID (anonymous device identifier, via local Binder IPC — no closed SDK)
- Advertising ID (GAID, via local Binder IPC — no Play Services SDK)
- Widevine / MediaDrm ID
- User ID / UID of the current space (main space vs. secure folder)
- IMEI slots, Wi-Fi / Bluetooth MAC (usually restricted by Android, shown as
  unavailable when the system blocks them)
- Carrier, timezone and locale

## Why

Install it in the main space and in a secure folder / work profile, then
compare side by side to see exactly which identifiers are per-space and
which are shared across the whole device. Verified on a Galaxy S23 Ultra:
Android ID, OAID, GAID and User ID differ between spaces; Widevine ID is
shared.

## Build

```bash
./gradlew assembleDebug
```

Requires JDK 17 and the Android SDK (compileSdk 34).

## License

MIT
