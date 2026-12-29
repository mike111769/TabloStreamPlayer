# ONN Android Capabilities and Media3 Investigation

## TV Guide and Media3 Dev usability implementation (2026-12-29)

The separate Media3 development worktree now has a real schedule-grid implementation path and expanded Settings/diagnostics. It starts at the EPG screen, renders channels as rows and actual Tablo airing records as duration-sized blocks, positions around now, and draws a NOW indicator. Remote CHANNEL UP/DOWN page the visible channel rows without tuning; guide LEFT opens Settings / Watch Recorded Video; D-pad vertical navigation and BACK return behavior are implemented. The debug application identity and label remain `com.tablostream.player.alpha.mediadev` and `TabloStream Player – Media3 Dev`.

The app uses the selected Tablo's local server/session request path. Reverse-engineered endpoint references indicate `GET /guide/channels`, `GET /guide/airings`, `POST /batch`, `GET /recordings/airings`, and a recording-specific watch request. ONN observations confirm the channel endpoint returned 47 channel references and the schedule endpoint returned 14,464 airing references in 290 batches. A first batch resolved to objects containing `airing_details.channel_path`, `datetime`, `duration`, `show_title`, and nested episode metadata. The initial parser rejected the Tablo ISO timestamp; the focused parser now handles ISO timestamps with or without an explicit zone and numeric epoch seconds/milliseconds. Final ONN output: `LOCAL_AIRINGS_FETCH_COMPLETE | paths=14464 resolved=14464 failedBatches=0`. The app wrote a 4,585,349-byte cache, and after force-stop/relaunch logged `SCHEDULE_CACHE_LOADED | programs=14464` and `SCHEDULE_CACHE_CURRENT | programs=14464`. Real schedule data and cache reload are verified on this ONN/account. The user's visual/readability and remote-navigation check is pending.

These routes are an unofficial reverse-engineered Tablo local protocol, not an official API guarantee. Do not use an online EPG provider. The ONN returned one existing recording (`paths=1 resolved=1`), and the user confirmed the recording “The Rundown” appeared in the list. Playback of that recording remains untested. This app never schedules new recordings.

Schedule caching is local, identity-scoped, schema-versioned and atomic (`AtomicFile`); stale cached data stays visible while a refresh runs and after a refresh failure. The UI does not fabricate program blocks. Diagnostics persist at `/data/user/0/com.tablostream.player.alpha.mediadev/files/diagnostics/diagnostics.log`, rolling at 2 MiB with the current log plus three backups. Settings offers ZIP export through the document picker. Retrieval command:

```sh
adb -s 192.168.0.137:5555 exec-out run-as com.tablostream.player.alpha.mediadev cat files/diagnostics/diagnostics.log > diagnostics.log
```

The logs include session/stream/decoder state, configuration, Media3 format, buffer/load failures and retry attempts, surfaces, first frame, dropped frames, and playback errors. Authentication values, tokens, and full stream URLs are excluded. Interlace state, raw MPEG-2 sequence-header frame rate, and parser frame duration are not available through the currently used public Media3 callbacks and are explicitly marked unavailable. The existing 480-line 29.97 fps renderer hint is unchanged; no operating-rate or other codec parameter, decoder-selection change, surface change, buffering change, or forced recreation was introduced.

**Final build and install:** `./gradlew --offline --no-daemon assembleDebug` — **BUILD SUCCESSFUL** after guide-view sizing, typography, timeline-start, and compact-row corrections. APK `app/build/outputs/apk/debug/tablo-stream-player-media3-dev-debug.apk`, 78,504,778 bytes; application ID `com.tablostream.player.alpha.mediadev`; label `TabloStream Player – Media3 Dev`; version `0.1.0`. ONN serial `192.168.0.137:5555` returned `device`; `adb -s 192.168.0.137:5555 install -r app/build/outputs/apk/debug/tablo-stream-player-media3-dev-debug.apk` returned `Success`. Package code path/version verified after install. Force-stop/relaunch preserved data and loaded 14,464 cached airings. The user initially saw a Settings string saying no schedule was cached while the long initial fetch was still running; the message was stale when observed, and the subsequent cache load confirms the write completed.

The user then reported that the guide looked like a large gray screen with only the bottom options. Inspection found `EpgGuideView.onMeasure` passed a resolved pixel height as a measure-spec. This was corrected to delegate the original width and height specs to the base View. The ONN log confirms `GRID_VIEWPORT | widthPx=1920 heightPx=1080 density=2.0` and `GRID_DATA_SUBMITTED | channels=47 airings=14464 channelMatchedAirings=14336`. The user next reported oversized text and a blank 1 PM column at 2:15 PM. Typography was reduced and the initial timeline starts at the current hour. The user then reported two bottom channels clipped offscreen. Rows now show a single compact channel-number/station line and single program-title/time line where space permits; the row-page count includes only fully visible rows. The latest compact build is installed and launched. The user said the earlier version was good enough for testing; no visual confirmation of this latest compact-row build has yet been reported.

No live channel was started as part of this UI task. The recording list resolved one existing entry and the user confirmed it appeared, but no recording stream was started. Guide data retrieval/cache and the corrected viewport/data-binding values are device-verified; guide visual usability/remote navigation and recording playback remain user verification items. Work remains local and uncommitted/unpushed.

**Date opened:** 2026-12-29 (America/Chicago)  
**Repository:** `mike111769/TabloStreamPlayer`  
**Branch:** dev/media3-playback-baseline (based on alpha-alpha-mpeg2-inspection)
**Target package:** com.tablostream.player.alpha.mediadev (debug)
**Status:** MediaCodec API inventory complete. Media3 playback-path changes are authorized only in the separate dev/media3-playback-baseline worktree; the Alpha-Alpha worktree remains untouched.

## Objective

Establish the ONN box's actual Android media capabilities, then evaluate Media3 single-stream playback controls before considering dual streams or LibVLC.

Read the general `CHATGPT-CODEX-HANDOFF.md` protocol and the private `mike111769/AI-Development-Logs/DEVELOPMENT-REFERENCE.md` before running commands. The latter holds the current ONN ADB serial and cross-project operating rules.

## Confirmed device context

- ONN 4K Streaming Box, Android 14 / API 34.
- Amlogic S4 platform.
- Previously observed hardware MPEG-2 component: `c2.amlogic.mpeg2.decoder`, hardware-accelerated.
- The ONN was confirmed connected and authorized by the user on 2026-12-29.
- The user's phone may be connected to ADB simultaneously. **Every ADB command must target the ONN explicitly with `adb -s <ONN_SERIAL>`. Never use unqualified `adb shell`.** Do not assume the historical network address remains current.

## Priority and sequence

1. Establish basic single-stream Media3 playback with FOX 26.1 (historically 1280×720 at approximately 59.94 fps, progressive). Capture watch creation, decoder, first rendered frame, reported dimensions/pixel aspect ratio, buffering/ready state, errors, and sustained-playback snapshots. Do not infer success from a build or player UI; require actual stream output.
2. After FOX playback works, test KPRC 2.1 (historically 1920×1080 at approximately 29.97 fps, interlaced) and record the same Media3 diagnostics.
3. Only after those baselines, investigate pause/resume, seek, rewind, and fast-forward with the actual Tablo source/session/time-shift buffer.
4. Only after controls work reliably, investigate multiple simultaneous streams.
5. Keep LibVLC comparison deferred until the Media3 baseline and controls are established.

Controls remain important, but basic stream playback and the second format baseline come first. Media3 controls alone do not create upstream seekability.

## Investigation 1 — Android hardware limits

Use a small diagnostic app or focused Android-side harness to query the platform APIs:
- `MediaCodecList` (all codecs and encoder/decoder distinction).
- `MediaCodecInfo.isHardwareAccelerated()`, `isSoftwareOnly()`, and `isVendor()`.
- Supported MIME types, profiles/levels, color formats, size/rate ranges, and video capabilities.
- `CodecCapabilities.getMaxSupportedInstances()` where available.
- MPEG-2 decoder component identity and advertised constraints.
- Any vendor codec XML declarations relevant to concurrent instances.

Record Android build fingerprint, model/device/SoC identifiers, API level, codec name, supported capabilities, and query exceptions. Keep raw output and a concise interpretation. Distinguish advertised maximum instances from a measured sustainable real-time concurrency limit; do not infer actual simultaneous performance from the declaration alone.

A shell-only inventory may help, but Android API output is the authoritative first deliverable for codec capabilities.

## Investigation 2 — Media3 single stream

After the hardware inventory, establish a one-stream Media3 baseline. Verify each control with the actual Tablo source:
- Play and pause.
- Resume from pause without reconnecting or losing position.
- Seek backward and forward by repeatable intervals.
- Fast-forward and rewind behavior, including boundaries and recovery.
- Audio/video synchronization after seek and resume.
- Buffer window, live edge, and behavior when the requested position is no longer available.
- Stability over a sustained viewing session.

Explicitly identify which layer supplies the time-shift buffer and seekable range. Do not treat a Media3 control bar as proof that the upstream Tablo stream supports the operation.

## Deferred tests

### Dual streams

Only after single-stream controls work reliably:
- FOX 26.1 (previously measured at 720p/59.94 progressive) as primary picture plus a second OTA stream in a smaller picture.
- Then test two 1080i streams.
- Measure independent controls, video/audio behavior, decoder-resource failures, dropped frames, stutter, and sustained stability.

### LibVLC

Do not start this comparison until Media3 single-stream results are documented. Repeat equivalent source, format, control, and duration tests.

## Guardrails

- Keep the original Alpha-Alpha worktree and branch unchanged.
- Approved Media3 playback-path changes belong only in the separate dev/media3-playback-baseline worktree.
- Do not implement playback controls, dual-stream support, or a LibVLC migration as part of the current baseline.
- Do not implement dual-stream support or migrate to LibVLC as part of this task.
- Preserve all user changes and untracked files.
- The user runs local commands; report exact commands and actual output.
- Keep logs free of credentials, tokens, cookies, and other secrets.

## First deliverable / acceptance criteria

A concise, evidence-backed hardware capability report that:
1. Identifies every relevant MPEG-2 decoder and whether Android classifies it as hardware, software, or vendor.
2. Lists the codec's advertised maximum instances and relevant size/rate/profile constraints, including whether any values are absent or unknown.
3. Separates declarations from measured performance claims.
4. Includes raw diagnostic artifact paths and exact device/build identification.
5. Recommends the next Media3 single-stream test without making source changes.

After the report, update this document with the actual results, commands, artifacts, unresolved questions, and next action. Do not claim test completion without the corresponding output.


## 2026-12-29 — Mis-targeted initial shell diagnostics (Motorola phone; NOT ONN)

The first capture used `adb -s ZY22JRC76G`. Later `adb devices -l` and property inspection proved this serial belongs to the Motorola moto g stylus 5G (2024), not the ONN. Therefore the following files and observations are phone-side only and are excluded from ONN conclusions:
- `/tmp/onn-getprop.txt` (53 KiB)
- `/tmp/onn-media-codec.txt` (empty; `dumpsys media.codec` is not a registered service on that phone)
- `/tmp/onn-codec-config.txt` (171 KiB; includes a commented Qualcomm Lahaina capability table)

The grep excerpt showed an MPEG-2 row at 1920×1088, but because it came from the phone's vendor files it is not ONN evidence. Do not use or cite it for the ONN investigation.

## 2026-12-29 correction — initial diagnostic targeted the phone, not ONN

The serial `ZY22JRC76G` was incorrectly assumed to be the ONN. The latest diagnostic output proves it is a **Motorola moto g stylus 5G (2024)**:
- `ro.product.model=moto g stylus 5G - 2024`
- `ro.board.platform=parrot`
- `ro.soc.model=SM6450`
- `ro.soc.manufacturer=QTI`
- `ro.hardware=qcom`

Therefore, all three files from the first capture are phone data, not ONN data:
- `/tmp/onn-getprop.txt`
- `/tmp/onn-media-codec.txt` (empty because `dumpsys media.codec` is not a registered service)
- `/tmp/onn-codec-config.txt`

Do not use these artifacts to draw conclusions about the ONN's codec capabilities. The `media_codecs.xml` excerpt is from the phone's `/vendor/etc/media_codecs.xml`; its Lahaina section is a commented-out Qualcomm performance table and is unrelated to the ONN. The active ONN serial remains unknown until a fresh `adb devices -l` result is reviewed and the ONN entry is confirmed.

**Process correction:** Never infer device identity from a bare ADB serial alone. Check `adb devices -l` and validate model/board/SoC properties before labeling a capture. Keep the phone connected; target the confirmed ONN serial explicitly.



### Confirmed ONN ADB target — 2026-12-29

Fresh `adb devices -l` output identifies the ONN as:
`192.168.0.137:5555 device product:onn_4k_gtv model:onn__4K_Streaming_Box device:YOC transport_id:2`.

The Motorola phone remains connected separately as `ZY22JRC76G`. All ONN commands must use `adb -s 192.168.0.137:5555`. The earlier capture made using `ZY22JRC76G` was phone-side data and is invalid for ONN capability conclusions.



## 2026-12-29 — ONN hardware identity and codec configuration capture

**Raw terminal capture:** `diagnostics/onn/ONN-HARDWARE-CODEC-CAPTURE-2026-12-29.txt` (complete user-supplied output; 291 lines). Commit: `d4c86f90adfe17cf5151c415da83d71bd8e003ca`.

### Verified device identity
- Model: `onn. 4K Streaming Box`
- Device: `YOC`
- Board platform: `s4`
- SoC model: `AMLS905Y4`
- Hardware: `amlogic`
- Android 14 / API 34
- Build fingerprint: `onn/onn_4k_gtv/YOC:14/URO4.260304.092/16202347:user/release-keys`

This confirms the captured device is the ONN box, not the Motorola phone.

### Codec configuration findings
- The vendor performance configuration lists `c2.amlogic.mpeg2.decoder` for MIME `video/mpeg2` with `performance-point-1920x1080 = 60-60`.
- It separately lists `c2.amlogic.mpeg2.decoder.secure` with the same 1920×1080 @ 60 performance point.
- This is an advertised performance point in the vendor configuration. It is **not** a measurement of two concurrent decoder sessions, nor a declaration of maximum concurrent instances.
- The excerpt does not show a `concurrent-instances` limit for either MPEG-2 decoder. Do not infer one.
- The service list does not include `media.codec`; `dumpsys media.codec` is therefore unavailable on this build. The service list does include `media.resource_manager` and `media.resource_observer`.
- The capture is based on the ONN's actual `/vendor/etc/media_codecs*.xml` files. It shows Amlogic decoder declarations, including AV1, AVC, HEVC, MPEG-2, MPEG-4, VP9 and other formats. The raw file is the full captured console output, including the limited grep excerpt.

### Still unresolved
- Android API classification for each MPEG-2 component (`isHardwareAccelerated()`, `isSoftwareOnly()`, `isVendor()`).
- Exact API-reported supported profile/level, size/rate ranges and `getMaxSupportedInstances()`.
- Actual sustainable concurrent decoder count under live OTA conditions.

### Next action
Create/use a small Android-side diagnostic harness to query `MediaCodecList` and `MediaCodecInfo` on the ONN itself. Query regular and secure MPEG-2 components, record all capability fields and exceptions, and distinguish framework-advertised maximum instances from real-world sustained performance. Investigation only; no playback/source changes.

## Next implementation unit — isolated Android API diagnostic harness

The static XML capture is archived. The next task is an on-device Android framework query. Use a scratch Android app outside the production repository; do not change TabloStreamPlayer source, Gradle files, manifest, UI, decoder, buffering, timing, or playback behavior.

### Project setup

- Scratch project location: `/tmp/onn-codec-inspector` (outside all project repositories).
- Build independently using Android Gradle Plugin 8.9.2, Kotlin 2.1.0, Gradle 8.11.1 if a Gradle project is used. Use installed Gradle/SDK locations and already cached dependencies where possible; avoid changing global configuration or installing unrelated tools.
- A small Java Activity is sufficient and avoids a Kotlin plugin dependency. Use compileSdk 35, minSdk 24, targetSdk 34, Java 17.
- Give the diagnostic app a unique temporary application ID such as `local.diagnostics.onncodec`; never use or replace `com.tablostream.player.alpha`.
- Keep every source/build artifact in the scratch directory or a dated local diagnostic folder.

### Device target

Use only `adb -s 192.168.0.137:5555` for the ONN while it remains present as `product:onn_4k_gtv model:onn__4K_Streaming_Box device:YOC`. The phone `ZY22JRC76G` may remain connected. Never use unqualified ADB shell/install/logcat commands.

### Framework query

On the ONN, use `MediaCodecList(MediaCodecList.ALL_CODECS)` and enumerate every codec. For every codec, print:
- name, canonical name, alias status, encoder/decoder status, supported MIME types;
- vendor, hardware-accelerated, and software-only flags (API 29+, available on this API 34 device);
- for each `video/mpeg2` decoder, regular or secure: complete capabilities query result;
- `getMaxSupportedInstances()`;
- all `profileLevels` and `colorFormats`;
- supported feature names and required/supported state, including secure playback if exposed;
- `VideoCapabilities`: width/height range, alignment, supported frame-rate range, bitrate range when available, supported performance points when the API returns them;
- results of `areSizeAndRateSupported(1280, 720, 59.94)` and `areSizeAndRateSupported(1920, 1080, 29.97)`; report these only as framework capability queries, not actual playback tests.

Also print device model, device, product, board, SoC, Android version/API and full build fingerprint. Catch exceptions per component and per query so an exception does not terminate the entire inventory. Print the complete codec list, not just MPEG-2, to expose aliases or alternate decoders.

### Execution and artifact handling

- Build and install only the scratch diagnostic package on the ONN. Do not install/uninstall/replace TabloStreamPlayer.
- Launch it, capture the app report and relevant logcat output, and save all full output to a dated local directory.
- Keep a concise summary and complete raw report/log. Any output over approximately 100 lines must be committed to GitHub under `diagnostics/onn/` on `alpha-alpha-mpeg2-inspection`; the user has explicitly authorized GitHub archival of diagnostic artifacts. This does not authorize production source changes or committing scratch harness source.
- Update this task document and project `HANDOFF.md` with exact paths, actual commands/results, commit SHA, interpretation, and next action.
- Do not ask the user to paste long logs; archive them in GitHub and link the exact artifact.

### Interpretation and acceptance

The report must distinguish:
1. API-advertised maximum codec instances. `getMaxSupportedInstances()` is a capability upper-bound hint, not proof the device can sustain that many real-time sessions.
2. Vendor XML performance-point declaration (1920×1080 @ 60) for both regular and secure MPEG-2 components.
3. Measured sustainable concurrency (not yet tested; do not state a count).

The MediaCodec classification flags are device-manufacturer-provided attributes; report the framework's values as declared and do not present them as independent performance validation.

Official Android references:
- `MediaCodecInfo` flags, names, aliases and supported types: https://developer.android.com/reference/android/media/MediaCodecInfo
- `CodecCapabilities.getMaxSupportedInstances()`, color formats, profiles and video capabilities: https://developer.android.com/reference/android/media/MediaCodecInfo.CodecCapabilities
- Codec performance points and manufacturer-provided acceleration classifications: https://developer.android.com/media/optimize/performance/codec


## 2026-12-29 — Android MediaCodec API inventory completed

**Scratch app:** `/tmp/onn-codec-inspector`  
**Package:** `local.diagnostics.onncodec`  
**Device:** ONN 4K Streaming Box, ADB serial `192.168.0.137:5555`, Android 14 / API 34, Amlogic S4 / `AMLS905Y4`. The app and explicit ADB property query both reported the expected device identity and fingerprint `onn/onn_4k_gtv/YOC:14/URO4.260304.092/16202347:user/release-keys`.

### Framework result

`MediaCodecList.ALL_CODECS` returned **75** codec entries and no per-component/query exceptions. Exactly one non-encoder advertised `video/mpeg2`:

- Component/canonical name: `c2.amlogic.mpeg2.decoder`; alias=false, encoder=false.
- Framework classification: hardware-accelerated=true, software-only=false, vendor=true.
- Advertised maximum supported instances: **9**. This is not a measured sustained or concurrent playback count.
- The framework inventory did **not** expose a secure MPEG-2 decoder. The regular component reports secure playback unsupported and not required. This differs from the prior vendor XML capture, which lists `c2.amlogic.mpeg2.decoder.secure`; API availability to this app remains unresolved.
- Profile/level integer pairs: `(0,4), (1,4), (3,4), (4,4), (5,4)`.
- Color-format integers: `2130708361, 2135033992, 19, 21, 20, 39`.
- Width range 96–1920, height range 96–1088; width and height alignment 2.
- Frame-rate range 12–60; bitrate range 1–300000000.
- Framework performance point: `PerformancePoint(1920x1088@60)`.
- `areSizeAndRateSupported(1280,720,59.94)=true`.
- `areSizeAndRateSupported(1920,1080,29.97)=true`.

Those are advertised framework capabilities. The second query does not verify interlaced playback, and neither the max-instance count nor performance point proves simultaneous real-time performance. No playback or concurrency test was performed.

### Commands and results

- Final build: `/home/mike/.local/share/tablo-gradle-wrapper/gradlew --offline --no-daemon --project-dir /tmp/onn-codec-inspector assembleDebug` — **BUILD SUCCESSFUL**, 32 actionable tasks (8 executed, 24 up-to-date). The first offline attempt lacked cached AGP transitive artifacts; the first online attempt exposed two unsupported API methods in the temporary Java source, which were replaced with individual `isFeatureSupported`/`isFeatureRequired` queries. No production Gradle files changed.
- Package verification: `/home/mike/android-sdk/build-tools/35.0.0/aapt dump badging /tmp/onn-codec-inspector/app/build/outputs/apk/debug/app-debug.apk` — package `local.diagnostics.onncodec`, minSdk 24, targetSdk 34.
- ONN identity query: `adb -s 192.168.0.137:5555 shell 'for p in ro.product.model ro.product.device ro.product.name ro.board.platform ro.soc.model ro.soc.manufacturer ro.hardware ro.build.version.release ro.build.version.sdk ro.build.fingerprint; do printf "%s=" "$p"; getprop "$p"; done'` — expected ONN identity confirmed.
- Install: `adb -s 192.168.0.137:5555 install /tmp/onn-codec-inspector/app/build/outputs/apk/debug/app-debug.apk` — **Success**.
- Launch: `adb -s 192.168.0.137:5555 shell am start -W -n local.diagnostics.onncodec/.DiagnosticActivity` — status ok; activity completed.
- Capture: `adb -s 192.168.0.137:5555 exec-out run-as local.diagnostics.onncodec cat files/codec-inventory.txt` — complete 723-line output captured.

### Artifacts and boundaries

- Complete raw report (723 lines / 18,689 bytes): `diagnostics/onn/ONN-MEDIACODEC-INVENTORY-2026-12-29.txt`; artifact commit `84260a1f378321f379b834cbc62ff93b18c52370`.
- Concise interpretation, exact commands, build/install results, and limitations: `diagnostics/onn/ONN-MEDIACODEC-INVENTORY-2026-12-29-REPORT.md`; report commit `c14265b64954b87f1e8c3ff05781d758de6356a9`.
- Temporary Java source and APK remain under `/tmp/onn-codec-inspector`; harness source was not uploaded.
- No production source, production Gradle configuration, UI, or playback behavior was changed. The local Alpha-Alpha checkout was not fast-forwarded; its two preserved untracked items remain outside this work.

### Next action

Review the API secure-decoder exposure mismatch, then begin the planned Media3 single-stream controls investigation. Secure MPEG-2 runtime usability and sustainable decoder concurrency remain unverified.


## 2026-12-29 — Separate Media3 playback baseline worktree

- New worktree: /home/mike/Git/TabloStreamPlayer-Media3-Dev.
- Branch: dev/media3-playback-baseline, created at base commit 7737769e89b4839acbd48df1a8b946609d7c6eda from the fetched origin/alpha-alpha-mpeg2-inspection.
- The original Alpha-Alpha worktree remains at f16db1c (0 ahead, 27 behind its origin tracking reference), with no tracked changes and the same two preserved untracked items. It was not moved, merged, rebased, reset, or modified; only the remote-tracking reference advanced.
- Existing Media3 ExoPlayer, HLS, and UI 1.7.1 dependencies were already present and left unchanged.
- Debug package ID is com.tablostream.player.alpha.mediadev. The manifest uses the fully qualified Activity class com.tablostream.player.MainActivity so the application ID suffix does not alter Kotlin class resolution.
- The test flow now uses api.startWatch(channel) followed by showPlayer(); NativeFfmpeg.decodeTest() is not called from tuneChannel(). Native playback code remains intact.
- Media3 event logging covers watch session lifecycle, player initialization, decoder name, first rendered frame, dimensions/pixel aspect ratio, buffering/ready/loading/playing states, errors, dropped frames, and 15-second sustained playback snapshots. No playlist URL or watch token is included in new diagnostic details. Existing PlayerView aspect-ratio behavior is unchanged.
- Final project-wrapper build command: ./gradlew --offline --no-daemon assembleDebug; result BUILD SUCCESSFUL, 37 tasks. Output: /tmp/TabloStreamPlayer-Media3-Dev-assembleDebug-20261229-manifest-fix.log.
- APK verified as com.tablostream.player.alpha.mediadev, installed side-by-side on ONN target 192.168.0.137:5555, and launched successfully. The existing com.tablostream.player.alpha package remains installed.
- No credentials or stored app data were copied. The package is waiting for normal user sign-in. FOX 26.1 playback and KPRC 2.1 playback have not yet been tested; no runtime success is claimed.
- No commit or push has been made. Changes remain local for review.

### Current next steps

1. User signs into the separate Media3 package and tests FOX 26.1. When available, retrieve its complete files/diagnostics/diagnostics.log and evaluate actual playback.
2. If FOX playback works, test KPRC 2.1 and capture its diagnostics.
3. Then proceed to playback controls, followed by multiple simultaneous streams.
