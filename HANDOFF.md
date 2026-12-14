# Playback Pause Investigation (4)

**Updated:** 2026-12-13 (Central Time)  
**Repository:** `mike111769/TabloStreamPlayer`  
**Active branch:** `alpha-alpha-mpeg2-inspection`  
**Latest implementation commit:** `e606800e935e75f42488d831a2877b4adcab3b3a` — Fix duplicated native function opening that blocks C++ compilation

## Confirmed objective

FOX 26.1 plays substantially better than the other three test channels. Determine why their playback behavior differs by comparing equivalent per-channel diagnostic traces. Do not assume a particular pause interval, symptom frequency, or cause. The inherited “10–15-second pause” is not a currently verified symptom and must not be used as a premise.

## Project safeguards and environment

- Continue on `alpha-alpha-mpeg2-inspection`; never create or switch branches without explicit permission.
- Keep TabloView Player, TabloView Player Alpha, TabloStream Player Alpha, and other TabloStream variants distinct.
- Current target package: `com.tablostream.player.alpha`. Verify package identity before any APK installation.
- ONN ADB target: `adb -s 192.168.0.137:5555`.
- Ubuntu clone: `~/Downloads/TabloStreamPlayer-Alpha-GitSync`.
- Gradle wrapper: `~/.local/share/tablo-gradle-wrapper/gradlew assembleDebug`.
- Android SDK: `/home/mike/android-sdk`.
- User runs local commands; assistant cannot access the user's Ubuntu clone or ONN directly.
- Group related terminal commands in one block, start routine blocks with `clear`, and do not use `exit`, `exit 1`, or `|| exit`.
- Avoid unnecessary log uploads; user prefers roughly two uploads per 24 hours. Collect the four channel traces together.
- Handoff cadence: update this file every **4 user messages** (not assistant turns), using the `<TOPIC> (x)` naming format. This update resets the count.

## Current build and device state

- Latest source fix commit: `e606800e935e75f42488d831a2877b4adcab3b3a`.
- User successfully pulled the branch and ran `assembleDebug`: **BUILD SUCCESSFUL**.
- APK package verified as `com.tablostream.player.alpha`, version `0.1.0`.
- User then successfully installed the APK on ONN with `adb -s 192.168.0.137:5555 install -r ...`; ADB returned **Success** and package version remained `0.1.0`.
- This updates only TabloStream Player Alpha; no other Tablo app was overwritten.
- The new diagnostic build is installed, but no post-install playback trace has yet been retrieved or validated.

## Diagnostic logger and decoder context

- Each playback session writes a CSV under app-private path:
  `/data/user/0/com.tablostream.player.alpha/files/diagnostics/`
- Filename pattern: `native-trace-YYYYMMDD-HHMMSS-mmm-<channel>.csv`.
- Retains newest four traces; each file capped at 32 MiB; bounded 8,192-event queue and dedicated writer thread.
- Trace includes wall-clock timestamp with UTC offset, monotonic time, sequence, stream metadata, MPEG-2 headers, per-packet demux timing, codec lifecycle/output/release timing, rendered-frame callbacks, audio/AudioTrack state, and trace drop counts.
- `onFrameRendered` is a MediaCodec render callback, not proof of physical panel scanout.
- Target hardware video decoder is `c2.amlogic.mpeg2.decoder`; code attempts explicit creation then MIME fallback. Verify `CODEC_ACTIVE` in the trace; do not assume explicit component succeeded.
- FFmpeg handles demuxing and audio decode; Android MediaCodec remains the hardware MPEG-2 video decoder.
- Do not change decoder selection, buffering, timing, or synchronization policy during this diagnostic comparison.

## Existing FOX capture

Older uploaded capture: `tmp/diagnostics/native-debug-program-commercial-20261213.txt`. It predates the new event logger and cannot provide the same per-event comparison. It showed 720p59.94 progressive MPEG-2, 14 AudioTrack underruns, and rising late-frame rates near the end, but cumulative metrics do not establish cause. Do not conflate it with the new four-channel trace set.

## Latest test observations and partial collection (2026-12-13 evening, Central)

The new diagnostic APK is installed and the user has begun the four-channel comparison.

- The user clarified the FOX capture context: on FOX 26.1, they watched the football game through its transition into commercials. The KPRC 2.1 and KHOU 11.1 tests began while those channels were already showing commercials. These are not identical program-content intervals; preserve this distinction when interpreting results.
- The user then tested KPRC 2.3 while watching an original Star Trek episode. They believe it is a 4:3 presentation; do not assume encoded dimensions or interlace mode until the trace confirms them.
- Around 7:46 PM Central, during an action/gun scene, the user observed an unusual slow-motion/Matrix-like presentation effect. The user clarified that the scene/action (not Kirk himself) was the relevant reference.
- Later, during an Enterprise-in-orbit scene, motion appeared as repeated step → pause → repeat. This is a qualitative playback observation, not yet a diagnosis. Correlate both observations with the KPRC 2.3 trace's wall-clock and monotonic event timing.
- Before KPRC 2.3 was played, the ONN diagnostics directory contained three new CSV traces:
  - native-trace-20261213-192342-997-26_1__KRIVDT1.csv — FOX 26.1, 33,554,355 bytes (reached the 32 MiB file cap).
  - native-trace-20261213-192949-851-2_1__KPRCDT1.csv — KPRC 2.1, 21,375,796 bytes.
  - native-trace-20261213-193425-155-11_1__KHOUDT1.csv — KHOU 11.1, 9,919,324 bytes.
- Those three files were copied successfully into a dated local tmp/diagnostics/channel-comparison-* folder, but were not committed or pushed, because the script correctly found only three CSVs.
- native-debug.txt was also present on the ONN (255 KB), separate from the CSV traces. Do not upload it automatically unless analysis shows it is needed.
- KPRC 2.3 playback has now completed, but its trace has not yet been collected. Retrieve the newest four CSVs promptly; the app retains only the newest four. Verify the 2.3 filename is present and ensure the four expected channels are represented before committing.

## Exact next steps

1. Run the installed app on FOX 26.1, then each of the other three test channels, using the same settings and roughly comparable playback durations.
2. After all four runs, retrieve the four newest CSVs from the app-private diagnostics directory using `run-as com.tablostream.player.alpha` and ADB; the debug APK should permit `run-as`.
3. Copy the files into a uniquely named folder under `tmp/diagnostics/` in the local clone, inspect filenames/sizes, then `git add`, commit, and push to the **same active branch**.
4. Confirm all four expected channel traces are present and include `SESSION_START`, `CODEC_ACTIVE`, demux/codec/audio events, and `TRACE_END` with drop counts.
5. Compare first divergence across MPEG-2 format/picture structure, bitrate and packet/read gaps, codec input waits, decoder output cadence, release/render callback timing, AudioTrack queue/underruns, and A/V clock relation.
6. Do not assume a cause before examining comparable traces.

## Exact stopping point

Build and ONN installation succeeded. The next user action is to complete the four channel playback runs. No post-install traces have yet been collected, analyzed, or committed.
