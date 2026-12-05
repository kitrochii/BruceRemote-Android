# Bruce Remote for Android

An unofficial Android port of [BruceDevices/App-IOS](https://github.com/BruceDevices/App-IOS). Mirror the Bruce display over Bluetooth LE and control the device with a D-pad. The app also supports PNG screenshots, a serial terminal, diagnostics, and power controls.

## Install and connect

1. Install the APK from [Releases](../../releases/latest) on a phone running Android 8.0 or later.
2. On Bruce, enable **Config → Advanced → Toggle BLE API**. Your firmware must support `nav` and `display start`.
3. Open Bruce Remote, tap **Connect**, and select your device.

Android 12+ asks for **Nearby devices** permission. On Android 8–11, BLE scanning requires location permission and may require Location to be switched on. If Bruce is already connected to another client, disconnect that client first.

## Build

Open the repository in Android Studio, or install JDK 17+ and Android SDK Platform 34 with Build Tools 34. Set `ANDROID_HOME` or let Android Studio configure the SDK.

```sh
./gradlew assembleDebug testDebugUnitTest lintDebug
```

On Windows, use `gradlew.bat` and a checkout path without Cyrillic characters: the Gradle test worker may fail to load classes from a non-ASCII path. The APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

## Protocol and limitations

- Supports Bruce’s custom serial GATT service and Nordic UART Service.
- Bruce sends draw calls. Android renders them locally, so the font may differ, and images stored on the device are not mirrored.
- When a frame already exists, **Refresh** nudges the firmware with `nav next` followed by `nav prev`; the selection may briefly change. With no frame, **Refresh** restarts the stream.
- Streaming pauses in the background and outside the Remote tab. Reconnect manually after a dropped link.
- The app store, file manager, capture library, IR/RF/NFC tools, and firmware updates are outside this port.

See the [hardware checklist](docs/HARDWARE_CHECKLIST.md) for testing on a Bruce device.

## License

[AGPL-3.0-only](LICENSE). See [NOTICE](NOTICE) for upstream attribution.
