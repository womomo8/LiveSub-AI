# LiveSub AI Foundation — Build and Verification Status

Version: 0.1.0-foundation

## Implemented in this source drop
- Android application skeleton
- Foreground audio service
- Unified AudioInput interface
- Android 9 AudioPolicy REMOTE_SUBMIX adapter
- 48kHz stereo PCM16 frame contract
- Bounded frame queue
- Session ID and generation
- Capture-arrival monotonic timestamp semantics
- Cleanup path for partial initialization failure

## Existing independent diagnostic evidence
The separate AudioPolicyTest application was run on the target CM311-1SA and captured non-zero 48kHz stereo PCM16 data. This proves the tested diagnostic path only.

## Not yet verified for this product integration
- Gradle build / APK packaging of this source drop
- Installation on the target box
- Manifest permissions actually granted by the ROM
- AudioPolicy reflection calls from this product APK
- Non-zero PCM captured by this product service
- Stop / restart stress tests
- ASR, translation, subtitle repository, scheduler and overlay
- Boot-time deployment and privileged allowlisting

Do not treat this foundation as a working subtitle application yet.
