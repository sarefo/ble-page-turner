# BLE Page Turner

Use your Android phone's hardware **Volume Up / Volume Down** buttons as a Bluetooth Low Energy (BLE HID) page turner for e-readers — **even with the phone's screen turned off**.

Built and tested on a **Google Pixel 7a** with an **Xteink X4 Pro** running [CrossPlay](https://github.com/ma-r-s/crossplay) (both ebooks and Instapaper), and compatible with any BLE HID host (CrossPoint, BOOX, Kobo/Kindle BLE, tablets, or laptops).

- **No root required** (uses Android's `MediaSession` + `VolumeProvider` so volume presses turn pages without changing your phone's real volume).
- **Zero network access** — does not even request `INTERNET`.
- **Quick Settings tile** (`Page Turner`) to toggle on/off in one tap without opening the app.
- **Selectable HID key presets:** Left/Right Arrows (default), Page Up/Page Down, or Up/Down Arrows, plus volume-button swap and optional haptic tick.

## Download

Grab the latest signed APK from [**Releases**](https://github.com/sarefo/ble-page-turner/releases) and sideload it (or install via Obtainium / `adb install`).

Requires **Android 12+ (API 31+)** with BLE Peripheral (advertising) support.

## Quick Start

1. Install and open **BLE Page Turner**.
2. Tap **Start Page Turner** and grant Bluetooth + Notification permissions.
3. *(Recommended for screen-off reliability)* Tap **Allow unrestricted background** so Android Doze doesn't throttle screen-off presses.
4. On your e-reader, open its Bluetooth page-turner settings and scan for your phone's Bluetooth name:
   - **CrossPlay / CrossPoint (Xteink X4 Pro, etc.):** If Android pops a Bluetooth pairing PIN prompt, enter **`123456`** (CrossPlay's BLE host uses Legacy Pairing with static passkey `123456`).
   - Default key preset (**Left / Right Arrows**) works out of the box on CrossPlay/CrossPoint without remapping.
5. Open a book (or Instapaper article), turn your phone's screen **off**, and press **Volume Down** (Next) / **Volume Up** (Previous).
6. Add the **Page Turner** Quick Settings tile (swipe down twice → edit tiles) to toggle it on and off in one tap when you start or finish reading.

## Notes & Known Limitations

- **Bluetooth address rotation (Android privacy):** Android rotates BLE peripheral addresses (RPAs) after ~15 minutes while disconnected. An active reading connection stays connected indefinitely, and toggling the tile off/on reuses the same persistent `AdvertisingSet` and GATT handles within that window. If your e-reader sleeps for >15 minutes and doesn't support BLE IRK identity resolution, briefly re-pair it from the e-reader's Bluetooth settings.
- **Audio apps:** While the page turner is toggled **ON**, it captures hardware volume buttons. Toggle it **OFF** via the Quick Settings tile or notification **Stop** button to restore normal phone volume control immediately.

## Building from Source

```bash
./gradlew :app:assembleDebug
```

To build a release APK with your own signing key, set `RELEASE_STORE_FILE`, `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD` (as environment variables or in an untracked `keystore.properties` file) and run:

```bash
./gradlew :app:assembleRelease
```

## Credits

Designed, directed, and hardware-tested by [@sarefo](https://github.com/sarefo) on Pixel 7a + Xteink X4 Pro; Kotlin implementation written with AI assistance. Licensed under the [MIT License](LICENSE).
