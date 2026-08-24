# Testing

## Local gates

```powershell
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew verifyDebugApkAbis
```

Unit tests cover decibel conversion, pan-law endpoints/center, MAIN downmix headroom, click/cue routing defaults, click-reference safety, beat/bar spacing, duration selection, safe metronome defaults, schema migration/rejection through v7, marker/grid/reference persistence, non-destructive splits, independent-master extraction, marker lead timing, real PCM waveform analysis, persistent waveform-cache encoding/rejection, playlist completion policy, and updater selection when API entries are malformed or unordered. The ABI gate checks that `liblivetracks_audio.so`, `liboboe.so`, and `libc++_shared.so` are packaged for `armeabi-v7a`, `arm64-v8a`, and `x86_64`. A successful build verifies Kotlin/JNI/CMake linkage; it does not verify audible output.

For metronome editing, type a decimal value such as `137.5` BPM and a non-preset meter such as `7/10`. Confirm the same exact values drive the beat grid, survive relaunch, and remain editable for both the project default and the selected song. Values outside BPM 20–400 or meter parts 1–32 must never reach persistence or the native engine.

## Emulator

Use an API 31 or newer emulator for navigation, state restoration, persistence, route-state UI, system-picker imports, and real-WAV smoke tests. Emulator audio does not validate latency, USB routing, multichannel output, drift, or long-run stability.

The repository includes a CLI smoke runner that installs the current debug APK when requested, launches the correct debug package, drives both orientations, verifies the four navigation cells and primary workspaces, and fails on an Android runtime crash:

```powershell
# Start an existing AVD from the CLI when emulator-5554 is not already running.
./scripts/emulator-smoke.ps1 -Avd Pixel_6_API_31_2 -Install

# Also exercise Play when the emulator contains a configured playlist with real audio.
./scripts/emulator-smoke.ps1 -ExercisePlayback

# With at least two cues, prove that natural completion starts the next timeline.
./scripts/emulator-smoke.ps1 -ExerciseContinuousPlayback
```

The runner restores the emulator's prior rotation settings when it exits. Its navigation assertions are data-independent; the optional playback assertion deliberately requires a configured cue and does not claim audible or hardware validation. Playback uses a bounded poll and only passes when the requested cue is selected, reaches `LIVE`, and visibly advances. The continuous-playback check then polls until the first cue's reported duration plus a safety margin, and only passes after the second cue is both selected and visibly advancing; both waits check Android runtime crashes throughout.

Run the Compose instrumentation suite on a populated work AVD only through the non-destructive runner:

```powershell
./scripts/instrumentation-smoke.ps1 -Serial emulator-5554
```

It builds both APKs, updates them with `adb install -r`, executes `LiveTracksSmokeTest` directly, and never uninstalls the app. The suite snapshots and restores `library.ltdata`, its `.bak`/`.tmp` recovery files, `app_settings`, and updater preferences in `finally`, including when an assertion fails. **Do not run `connectedDebugAndroidTest` (or another Gradle `connected*` task) against the populated work AVD:** Android Gradle Plugin uninstalls the target debug package after the task and permanently wipes that package's local data. Use a disposable AVD if the Gradle connected task itself must be validated.

Run every edited workspace once in portrait and once in landscape with system autorotation enabled; the manifest must not lock either orientation. Confirm project, playlist, and stem mixers use vertical strips with horizontal scrolling in portrait and horizontal strips with vertical scrolling in landscape. For timeline changes, verify beat density at overview and millisecond zoom, marker drag/edit/delete, voice render success/failure state, split then extract, and Undo/Redo across the newly inserted master. Load at least two masters backed by real WAV files: verify visible envelopes and immediate audible output, relaunch twice to confirm no repeated analysis state, and verify previous/next availability at playlist boundaries. Grant and revoke Notification Policy access and confirm exclusive mode never prevents playback, restores the prior policy on Pause/Stop/Panic, and leaves media output audible.

Keep Timeline zoom-out, zoom-in, and the current scale visible in both orientations. With Snap enabled, drag at every zoom step and assert the persisted frame offset is an exact multiple of that displayed unit. Disable Snap, perform a deliberately off-grid drag, confirm the toolbar reads `FREE`/`LIBRE`, and verify the exact offset and preference survive relaunch. A free drag must not show a magnetic guide.

For Stage Mode, verify the Playlist preparation header collapses/restores and retains that state after entering and leaving the full-screen view. In portrait and landscape, confirm every cue remains readable and all four transport targets remain visible. Single tap must only arm; double tap must select and play. Previous/Next stop before arming, Stop resets to zero, natural completion selects and starts the next cue without another Play action, the last cue stops without wrapping, Android Back returns to editing, and no edit/navigation controls leak into the performance view. In editable Playlist, double tap must open that cue's Timeline instead of playing it.

For the signed updater path, start from an older release-signed APK. Test stable and pre-release filtering, interrupted-download recovery, a valid upgrade, and deliberately altered metadata/checksum/package/signature. Debug builds use the separate `com.thomrnowtea.livetracks.debug` application id and certificate so they can coexist with a release installation; they must reject a release APK, and that rejection is expected rather than an updater failure.

## Recorded release checks

- `2026-08-23`, `v0.2.0-alpha.9` candidate: 75 unit tests passed with zero failures; lint, debug APK assembly, and native packaging for `armeabi-v7a`, `arm64-v8a`, and `x86_64` passed from a full rerun. The non-destructive Compose suite passed 4/4 on `emulator-5554`; the CLI smoke then passed portrait/landscape navigation, configured playback advancement, and automatic continuation into the second cue. This is emulator evidence only and does not replace the real-device checklist.
- `2026-08-13`: the project owner completed the in-app update from signed `v0.1.0-alpha.1` (version code 1) to signed `v0.2.0-alpha.1` (version code 2) on a physical Android phone.
- Both published APKs were independently checked against their release SHA-256 files and verified as package `com.thomrnowtea.livetracks` with the same signing-certificate digest.
- An emulator package upgrade preserved `firstInstallTime` and a project created under schema v5 was visible after migration to schema v6.

The physical device model is deliberately omitted because this check validates release discovery/download/install and persistence migration only. It must not be cited as evidence for latency, routing, USB or long-session stability.

## Physical sequence

Use [Real-device release checklist](REAL_DEVICE_RELEASE_CHECKLIST.md) for the complete pass/fail matrix and the evidence to record for each case. Keep the filled copy private: do not commit device identity, serial numbers, private audio filenames, screenshots, or logs containing personal data.

1. Internal speaker: open output, run conservative tone, verify Single Mix and diagnostics.
2. Stereo USB-C DAC: select Stereo Split and identify left/right with output tests.
3. USB interface: compare reported channels with actual opened channels before enabling multichannel.
4. While rendering, unplug USB: output must stop, state must become UNSAFE, and no click may continue on speaker.
5. Run 5, 30, and 60-minute WAV sessions at 2/4/8 stems; record xruns, memory, temperature, and failures. Extend to 16 only if stable.
6. On a 32-bit ARM target, confirm `armeabi-v7a` appears in `ro.product.cpu.abilist`, begin with one short WAV, and record process-memory pressure before increasing stem count or duration. The native engine rejects aggregate PCM16 source data beyond 192 MiB in a 32-bit process or 384 MiB in a 64-bit process; this guard is not a substitute for streaming or a long-session soak test.
7. On every target OEM/Android version, test audio-focus loss and Notification Policy access before relying on Exclusive Performance Mode. Confirm media remains audible while enabled and that the prior interruption policy is restored after Pause, Stop, Panic, and route invalidation. Record process-restart and interrupted-session behavior separately; those OEM/lifecycle cases remain pending physical validation.

Useful collection commands:

```text
adb shell getprop ro.build.version.release
adb shell getprop ro.product.cpu.abilist
adb shell dumpsys media.audio_flinger
adb logcat --pid=$(adb shell pidof com.thomrnowtea.livetracks)
adb shell dumpsys package com.thomrnowtea.livetracks
```
