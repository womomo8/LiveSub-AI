# LiveSub AudioPolicy Test (diagnostic-only)

**Repository destination:** `tools/AudioPolicyTest/`

**Diagnostic APK applicationId:** `com.womomo8.livesub.audiopolicytest`

This is a standalone diagnostic utility for the CM311-1SA / S905L3A-B Android 9 (API 28), ARM32 TV box. It is not the LiveSub AI production application and its package name must not be adopted as the final product applicationId without a separate architecture decision.

## What it tests

1. Reports the installed APK path and whether PackageManager marks it SYSTEM / PRIVILEGED.
2. Reports the grant state of `MODIFY_AUDIO_ROUTING`, `CAPTURE_AUDIO_OUTPUT`, and Android 9's `RECORD_AUDIO` AppOp prerequisite.
3. Builds an `AudioMixingRule` matching `USAGE_MEDIA`.
4. Builds a 48 kHz, stereo, PCM16 `AudioMix` with `ROUTE_FLAG_LOOP_BACK`.
5. Builds and registers an `AudioPolicy`, recording the raw `registerAudioPolicy` result.
6. Creates the `AudioRecord` sink, checks initialization and recording state, and reads PCM buffers.
7. Reports block count, sample count, non-zero sample percentage, RMS and peak.
8. Releases AudioRecord and unregisters AudioPolicy.

Raw PCM is held only in a short-lived memory buffer for statistics. The app does not save recordings, upload audio, access the network, run ASR, or invoke the translation model.

## Build

The package includes a GitHub Actions workflow at `ci/audio-policy-test.yml`. Upload that file to the repository root as `.github/workflows/audio-policy-test.yml`, and upload this project folder to `tools/AudioPolicyTest/`. The same push triggers a cloud build on GitHub Actions: it installs JDK 17, Android SDK Platform 28, Build Tools 34.0.0 and Gradle 8.2, then runs `:app:assembleDebug`. The resulting `app-debug.apk` is published as the workflow artifact `AudioPolicyTest-debug-apk`.

A local build can also be run from Android Studio with JDK 17, Android Gradle Plugin 8.2.2 / Gradle 8.2 and Android SDK Platform 28. APK output: `app/build/outputs/apk/debug/app-debug.apk`.

Android 9 的 `AudioPolicyInterfaceImpl.getInputForAttr()` 对 `API_INPUT_MIX_CAPTURE` 同时检查 `recordingAllowed()` 与 `captureAudioOutputAllowed()`；因此诊断 APK 声明 `RECORD_AUDIO` 并在开始采集前请求运行时授权。该权限只满足 Android 9 对 REMOTE_SUBMIX 输入的录音 AppOp 检查，采集对象仍是系统播放混音，不是物理麦克风。

The app uses reflection for the Android system-only `android.media.audiopolicy` API. This avoids requiring the system API jar at compile time; it does not bypass runtime hidden-API enforcement. If the ROM blocks reflective access, the on-screen error will identify that boundary. The target device must expose the Android 9 AudioPolicy system API at runtime.

## System installation layout (do not apply until the deployment method is separately approved)

APK target:

`/system/priv-app/LiveSubAudioPolicyTest/LiveSubAudioPolicyTest.apk`

Permission allowlist target:

`/system/etc/permissions/privapp-permissions-livesub-audio-test.xml`

The XML in this folder is an additional, standalone allowlist. It must not replace or overwrite any existing permission XML. APK and allowlist are both on the `/system` partition. PackageManager must rescan after reboot.

**Important:** Installing as a privileged app does not itself prove that either permission was granted or that system playback can be captured. The app reports the actual grant state and the PCM test is the decisive signal test. Do not modify boot.img or flash this diagnostic package as part of this source upload step.

## Test procedure (after the APK has been safely installed as a system privileged app)

1. Reboot after APK and allowlist deployment.
2. Open the test app and read its package path / permission report. Grant the requested `RECORD_AUDIO` permission when prompted.
3. Start playback in another app (YouTube or another media player) and keep audible media playing.
4. Return to this app and tap **开始采集**.
5. Wait at least 10 seconds. Non-zero PCM samples with a non-zero RMS/peak indicate that the loopback path is producing audio data.
6. Tap **停止并释放**. Confirm the log reports `unregisterAudioPolicy` completion.

A zero-only buffer while no media is playing is not a failure verdict. Repeat with known audible playback. A zero-only buffer during confirmed playback means the system loopback route is still not working on this ROM; it does not by itself identify whether the cause is permissions, policy registration, vendor audio policy, or HAL routing.

## Logcat

```bash
adb logcat -s LiveSubAPTest:D
```

## Verification status

- Source files and XML structure: reviewed.
- Java source: successfully compiled with `javac` against a local minimal Android API stub set to catch Java syntax and ordinary framework-call signature errors. This is **not** an Android SDK compile.
- Manifest and permission XML: parsed successfully.
- Android Gradle build / APK packaging: **not run locally**. This authoring environment has no Android SDK Platform 28, Gradle, AAPT2, or D8 installed, and outbound network access is unavailable. A GitHub Actions workflow is included to perform the real Gradle build after the one-time source upload.
- Device install, permission grant, AudioPolicy registration and non-zero PCM: **not tested**.

Do not treat this source package as a compiled APK or as proof that the device audio path works.
