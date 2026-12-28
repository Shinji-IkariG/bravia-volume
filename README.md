# BRAVIA Volume

English · [简体中文](README.zh-CN.md) · [Noncommercial license](LICENSE)

Use the Sony TV remote to control Bluetooth speakers and optical PCM output. One Android TV app keeps the original volume bar, button repeat rate and separate listening levels. Enable the controls you need.

**[Download the APK](https://github.com/Shinji-IkariG/bravia-volume/releases/latest/download/bravia-volume.apk)** · [Releases and checksums](https://github.com/Shinji-IkariG/bravia-volume/releases/latest) · [Tests and development](docs/testing.md)

![BRAVIA Volume on Android TV with independent controls for Bluetooth and optical PCM](docs/dashboard.png)

| If you hear this | Turn on | What changes |
| --- | --- | --- |
| A Bluetooth speaker stays loud while the TV volume bar moves | **Bluetooth volume** | Requests TV-side gain control at startup and on reconnection. The change affects all Bluetooth audio devices on the TV. |
| Optical audio stays at a fixed level | **Optical PCM sync** | Sends the TV’s native 0–100 volume to Sony’s digital audio output. Remembers the last successful write and restores it on wake or return from Bluetooth. |

The app runs on the TV. No root, accessibility service, overlay, network permission or permanent computer connection is required. The speaker’s own volume remains independent.

## Install

**Turn the speaker down before setup.** Switching inputs, reconnecting or calibrating may cause an immediate change in loudness. Connect a trusted computer to the TV with ADB. Download `bravia-volume.apk` and `SHA256SUMS` from the same release.

```sh
shasum -a 256 -c SHA256SUMS
adb install -r bravia-volume.apk
```

**Upgrading from the two v1.0 apps?** Note your optical level, then disable or uninstall the old apps in Android TV settings. The new package, `org.braviavolume`, has a new signing identity and its own settings. It checks for conflicting installations. A disabled legacy app can be kept for rollback. The new app needs its own PCM grant and initial calibration.

### Bluetooth

Open **BRAVIA Volume** and enable **Bluetooth volume**. Connect the speaker and test a few volume steps at a low listening level. This control needs no ADB grant. To return to the TV’s default handling, turn it off and reconnect the device.

Android can renegotiate absolute volume when a device connects. The app reapplies the request when the audio route appears and during a short retry period. There can still be a brief change in loudness. A submitted request alone cannot confirm how a speaker sounds.

### Optical PCM

1. In the TV’s audio settings, select **Audio system** and set **Digital audio out** to **PCM**. Note the **Digital audio out volume**. Leave the TV unmuted and pause playback.
2. Grant the app the following permission once. It is a broad Android developer permission used here to bind to Sony’s settings service. The write is limited in code to the digital output volume.
3. Open **Optical PCM sync**. Use left and right to match the starting level to the one you noted. Select **Apply and enable sync**. This immediately aligns the native bar and PCM level.
4. Press Back to exit. Test the volume buttons during playback. Use **PCM calibration** if you later adjust the Sony menu directly.

```sh
adb shell pm grant org.braviavolume android.permission.WRITE_SECURE_SETTINGS
```

The app checks the active media output and Sony’s speaker preference. It pauses for Bluetooth, headphones, unrelated outputs, standby or mute. The TV cannot report which input you selected on the external speaker. The dashboard shows the TV index and **last successful PCM write**. It cannot independently measure gain or confirm your digital output format.

Both controls start off on a fresh install. **Start with TV** is on by default and resumes only controls you enabled. Turn this option off to resume by opening the app after a restart or package update. Turning off both controls stops the foreground service. You can change the interface language under **Status and setup → Display language**.

To remove the PCM grant, first turn off sync. Uninstalling also removes the app’s permission and local preferences. The TV keeps its last digital output setting.

```sh
adb shell pm revoke org.braviavolume android.permission.WRITE_SECURE_SETTINGS
```

## Compatibility

- Intended for sideloading on Sony BRAVIA Android TV, Android 9 or newer. The reference TV is an XR-75X90K on Android TV 10 with Hong Kong firmware 6.7612 and an Edifier S2000MKII. See [test scope and limitations](docs/testing.md).
- Bluetooth checks the installed audio interface before submitting a request. PCM requires a 0–100 media range, a supported route and the platform-signed Sony ProSettings service. A firmware update can change or restrict these non-public interfaces. There is no firmware build or region allowlist.
- ARC/eARC, compressed output and passthrough are outside the tested scope. The app does not convert audio or configure digital output formats.

## Development

Use JDK 17, Android SDK Platform 34 and Build Tools 34.0.0. Set `ANDROID_HOME` and use the checked-in Gradle wrapper. The single `app` module has no third-party runtime dependencies. English, Simplified Chinese and Traditional Chinese are included.

```sh
git config --local core.hooksPath .githooks
python3 tools/check_public_tree.py --identity --staged
python3 tools/test_public_tree.py
./gradlew test lintRelease assembleDebug assembleRelease
python3 tools/check_apks.py
```

See [the developer checklist](docs/testing.md) for local diagnostics, privacy requirements and signing.

## License

The source is available under [PolyForm Noncommercial 1.0.0](LICENSE). You may use, modify and redistribute it for noncommercial purposes under those terms. Commercial use requires separate permission. The [Gradle wrapper](gradle/LICENSE) retains its own license.

An independent community project. BRAVIA is a trademark of Sony.
