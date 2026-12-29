# ONN Android Capabilities and Media3 Investigation

**Date opened:** 2026-12-29 (America/Chicago)  
**Repository:** `mike111769/TabloStreamPlayer`  
**Branch:** `alpha-alpha-mpeg2-inspection`  
**Target package:** `com.tablostream.player.alpha`  
**Status:** Investigation only; no source modifications authorized by this handoff.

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

1. Inventory Android/ONN decoder capabilities.
2. Test Media3 single-stream controls and stability.
3. Verify the actual Tablo stream/session/time-shift support required for pause and seek.
4. Only then test two concurrent streams.
5. Only after Media3 baseline, perform an equivalent LibVLC comparison.

Controls are the priority over dual-picture playback. The required controls are pause/resume, seek, rewind, and fast-forward. Do not assume these operations are supported merely because Media3 exposes UI controls; verify the upstream stream/session and buffer behavior.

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

- Investigation only. Do not modify production playback behavior, decoder policy, buffering, synchronization, or UI without the user's explicit approval.
- Do not implement dual-stream support or migrate to LibVLC as part of this task.
- Stay on `alpha-alpha-mpeg2-inspection`; do not create or switch branches.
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


## 2026-12-29 — Initial shell diagnostics

User ran the initial ONN capture using the explicit ADB serial `ZY22JRC76G`.

**Observed results (user-provided terminal output):**
- `getprop` was captured to `/tmp/onn-getprop.txt` (53 KiB).
- Vendor/system codec configuration was captured to `/tmp/onn-codec-config.txt` (171 KiB).
- `dumpsys media.codec` returned `Can't find service: media.codec`; the redirected `/tmp/onn-media-codec.txt` is empty (0 bytes).
- A codec-configuration excerpt contains a vendor capability-table row for `mpeg2`: maximum dimensions shown as 1920×1088, frame-rate columns shown as 30 and 40, and a final value 244800. The full table header and originating configuration file have not yet been reviewed, so the meaning of the last columns and whether this table applies to the active ONN decoder are **not yet established**.

**Interpretation:**
- The missing `media.codec` dumpsys service means this Android build does not expose a service under that exact dumpsys name. It does not mean MPEG-2 decoding is absent or broken.
- The XML/vendor table is preliminary evidence only. It cannot provide the required per-component Android API classification or `getMaxSupportedInstances()` result.
- The authoritative next step remains a small Android-side query using `MediaCodecList` and each decoder's `MediaCodecInfo` / `CodecCapabilities` APIs.

**Next targeted shell inspection:**
1. List available dumpsys services with media/codec/resource-related names.
2. Show the codec-config filenames and the complete context/header around the MPEG-2 capability table.
3. Locate the exact XML declaration for `c2.amlogic.mpeg2.decoder` and any other MPEG-2 decoder components.

Do not infer sustainable simultaneous playback from XML limits. No playback or source-code changes have been made.


### Correction to earlier interpretation (2026-12-29)

The grep output places the MPEG-2 row at line 58 and the heading `Lahaina Secure decoder capabilities` at line 61. The row therefore appears **before** that heading in the concatenated output. The earlier statement attributing that MPEG-2 row to the Lahaina table was unsupported and is withdrawn. The source-file boundary and full preceding table heading must be inspected before assigning the row to any platform. Do not classify the row as Qualcomm or Amlogic based on the excerpt alone.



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
