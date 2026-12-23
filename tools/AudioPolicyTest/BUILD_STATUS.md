# Build and verification status

Date: 2026-12-23

## Confirmed

- Target device baseline: Android 9 / API 28 / ARM32.
- Android 9 AOSP system API prebuilt exists at `platform/prebuilts/sdk/system_28/android.jar` in tag `android-9.0.0_r61`; Gitiles reports a 32,072,598-byte artifact.
- Android 9 source confirms `AudioManager.registerAudioPolicy(AudioPolicy)` is a `@SystemApi` method requiring `MODIFY_AUDIO_ROUTING`.
- Android 9 source confirms `AudioPolicy.createAudioRecordSink(AudioMix)` constructs an `AudioRecord` using `MediaRecorder.AudioSource.REMOTE_SUBMIX`.
- Android 9 source confirms the REMOTE_SUBMIX input path checks `recordingAllowed()` and `captureAudioOutputAllowed()`. The Android 9 `recordingAllowed()` implementation checks `android.permission.RECORD_AUDIO`; therefore the diagnostic app declares it and requests runtime authorization.
- Java source compiled with `javac` against locally generated minimal Android framework stubs.
- AndroidManifest.xml, strings.xml and the privileged permission XML parsed successfully.

## Not yet verified

- Android Gradle Plugin build / APK packaging locally. No Android SDK Platform 28, Gradle, AAPT2 or D8 is installed in the authoring environment; outbound network access is unavailable. A GitHub Actions workflow has been prepared to perform this actual build after the one-time source upload.
- APK packaging, signing and installation.
- Actual runtime reflection access to the system APIs on the target ROM.
- Privileged permission grant after placement in `/system/priv-app` and allowlist processing.
- Successful AudioPolicy registration, AudioRecord initialization and non-zero PCM from media playback.

## Important boundary

The current result is a source-level / static compile check only. It is not an APK and must not be described as a completed Android build. The first actual Gradle build will occur in GitHub Actions after the user uploads the source and workflow files once. No device files, boot image or GitHub repository have been changed.
