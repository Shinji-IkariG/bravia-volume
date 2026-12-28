# TV verification and release checklist

[README](../README.md) · [简体中文](testing.zh-CN.md)

## Scope

The v1.1 app was exercised on a Sony XR-75X90K running Hong Kong firmware 6.7612, Android TV 10, with an Edifier S2000MKII. Tests used the TV’s own audio service and real Bluetooth and optical input changes. Android key events simulated remote presses. These measurements establish TV-side behavior. A listener must still verify the sound and the first moments of a reconnection.

| Check | Observed during local testing |
| --- | --- |
| Both controls off | The foreground service stopped. |
| No PCM grant | Bluetooth requests worked. Optical setup showed the grant instructions. |
| Calibration and key repeats | The system index and vendor readback agreed at rest. Check progress during a hold separately, as described below. |
| Intentional zero | A 1 → 0 key step and applying zero in calibration both saved zero. This TV also mutes on an explicit set-to-zero command. |
| Temporary mute and standby | A temporary zero did not replace the last write. Unmuting or waking reapplied the saved value. |
| Bluetooth reconnect | The TV reported absolute volume support again. The app sent a new disable request. Bluetooth key changes left the optical value alone. |
| Return to optical | The original audio-system index and PCM level were restored. |
| Automatic start setting | Reinstalling with the setting enabled resumed the service. Disabling it kept the service stopped after replacement until the UI opened. |
| Interface validation | Offline audio framework samples from mainland China 6.6464 and Hong Kong 6.7612 passed the Bluetooth contract check. Only the Hong Kong system was tested live with this app. |

Other TV models, Android releases and sound systems require their own checks. A short standby test cannot establish behavior over several days of sleep.

## Architecture

- [VolumeService](../app/src/main/java/org/braviavolume/VolumeService.java) owns the single foreground notification. Its non-exported boot receiver handles locked boot, normal boot and package replacement. The launcher never opens at boot.
- [BluetoothController](../app/src/main/java/org/braviavolume/BluetoothController.java) listens for A2DP, audio-device, adapter and screen events. It submits a global, one-way request to use TV-side gain. A short burst covers reconnection negotiation, then successful submissions stop until another event. Android handles every volume key. The app checks the installed framework’s interface, signature and generated transaction metadata. It stops if the contract cannot be verified. It never stores a speaker address or edits a persistent Bluetooth property.
- [AudioRoute](../app/src/main/java/org/braviavolume/AudioRoute.java) checks the active media device and Sony’s `audio.speakers` preference. The optical port on the reference TV uses the speaker volume index. Ambiguous speaker routes are paused if the Sony setting cannot be read. There is no independent cable or format sensor.
- [PcmController](../app/src/main/java/org/braviavolume/PcmController.java) serializes calibration, restoration and remote changes. [PcmWriter](../app/src/main/java/org/braviavolume/PcmWriter.java) keeps one call in flight and one pending target. During a hold it samples the native index just before writing, even when a newer step arrived during the output check. Mute, output changes and calibration invalidate the previous operation. The system may still finish a call already in progress. [PcmBackend](../app/src/main/java/org/braviavolume/PcmBackend.java) verifies the system package, signature, permission and service descriptor before using the TV’s proxy for `g_audio__digital_audio_out_volume`.
- Local preferences in device-protected storage hold the opt-ins, language and last accepted PCM value. App backup is disabled. No audio is recorded or uploaded. The only exported app component is the TV launcher activity.

## Held-key regression check

The TV controls key repeat and draws the volume bar. On optical output the number can keep moving even if PCM gain stalls. Version 1.1.0 could skip a write whenever the next repeat arrived before a route check finished. Comparing only the final number missed this regression.

- Pause playback. Hold the actual remote key down for at least two seconds in each direction. Record the native media index, digital output readback and release time independently. On the reference TV, the relevant log fields are `setVolumeIndex stream 3` and `getConfigValue_native` for `g_audio__digital_audio_out_volume`. Other firmware may not log them.
- Require repeated intermediate readbacks during the hold, in the correct direction. Verify the final value after release and check for trailing writes. One Android `input keyevent --longpress` command does not model a multi-second stream of repeats.
- [PcmWriterTest](../app/src/test/java/org/braviavolume/PcmWriterTest.java) uses a virtual clock with 48 and 66 ms repeats, delayed broadcasts and a 200 ms simulated check/write cycle. It checks actual setter calls, maximum gaps, cancellation, reversals and the final level.
- With Bluetooth selected, the system should change its own level without writing the optical gain. Check for a brief reconnection burst and no periodic resubmission once stable.

## Test a change

1. Build with JDK 17 and SDK 34. Run the commands in the [README](../README.md#development). Use `app/build/outputs/apk/debug/app-debug.apk` for local diagnostics. Disable the release app and both legacy packages first if present. Do not run competing controllers.
2. With no permission granted, verify Bluetooth can start. Check the optical setup instructions. Grant PCM access only if needed. For debug builds the commands are below.
3. Pause playback, lower speaker gain and record both starting levels. Test calibration, cancellation, rapid key repeats, zero, mute and unmute. Confirm changes in Sony’s **Digital audio out volume** or a native readback. A successful app status alone is insufficient. Verify that only one native volume bar appears in a player.
4. Switch to Bluetooth and wait for the TV to connect. Change its volume, then return to optical. Confirm that both numbers are preserved independently. Test other routes and check that the app pauses. Check mute during standby and key input during wake.
5. Verify each switch independently. With both off there should be no foreground service. Test an upgrade and a full TV restart with auto-start enabled and disabled. Check for background startup without an activity.
6. Listen at a safe level. Check both short and sustained presses and the transition after reconnecting. Restore the original outputs and levels.

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant org.braviavolume.debug android.permission.WRITE_SECURE_SETTINGS
adb shell dumpsys activity service org.braviavolume.debug/org.braviavolume.VolumeService
```

Release builds omit the detailed dump. Use the status screen, the Android service list and the TV menu. Keep logs, screenshots of other apps and device identifiers outside the checkout.

## Publish

Use a public GitHub handle with its matching GitHub noreply email for commits and tags. Enable the hooks locally. Public files and pinned binary assets are explicitly listed in `tools/check_public_tree.py`. Update the list and tests when adding files. Run privacy checks on a full clone with the intended files staged.

1. Update `releaseName` and `releaseCode` in the root build file. Commit, then rebuild from a clean tree. Compare the APK’s VCS metadata with the commit you intend to tag.
2. Provide `BRAVIA_KEYSTORE`, `BRAVIA_ALIAS`, `BRAVIA_STORE_PASS` and `BRAVIA_KEY_PASS` in a trusted local signing environment. Keep the keystore and output outside the checkout. CI needs no signing credentials.
3. Run the commands below. Compare the signer certificate with the previous unified release. The two legacy packages have different identities.
4. Install this exact signed APK on the reference TV and repeat the device checks before uploading. Publish only `bravia-volume.apk` and `SHA256SUMS`. Verify the downloaded bytes and the checks for the tagged commit.

```sh
./gradlew clean test lintRelease assembleDebug assembleRelease
python3 tools/check_apks.py
python3 tools/sign_release.py --output ../signed-release
python3 tools/check_apks.py --signed-dir ../signed-release
```

The sideload target stays at API 28 for the tested audio behavior. Lint flags an internal audio service call. The pinned R8 library is used exclusively for test fixtures. A newer SDK alone does not guarantee access to the vendor audio interfaces.
