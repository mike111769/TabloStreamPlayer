# ONN MediaCodec API Inventory — 2026-12-29

**Repository branch:** `alpha-alpha-mpeg2-inspection`  
**Target:** ONN 4K Streaming Box, `192.168.0.137:5555`  
**Diagnostic package:** `local.diagnostics.onncodec`  
**Harness source/build:** `/tmp/onn-codec-inspector` (not included in GitHub)  
**Complete raw inventory:** `diagnostics/onn/ONN-MEDIACODEC-INVENTORY-2026-12-29.txt` (723 lines, 18,689 bytes; artifact commit `84260a1f378321f379b834cbc62ff93b18c52370`)

## Device identity verified by the app and ADB

- `Build.MODEL=onn. 4K Streaming Box`, `Build.DEVICE=YOC`, `Build.PRODUCT=onn_4k_gtv`.
- Android 14 / API 34; Amlogic SoC `AMLS905Y4`; full fingerprint:
  `onn/onn_4k_gtv/YOC:14/URO4.260304.092/16202347:user/release-keys`.
- Selected ADB property `ro.board.platform=s4`; app `Build.BOARD=onn_4k_gtv`. The activity report itself contains the same ONN model/device/product/fingerprint, which verifies the queried inventory came from the ONN target, not the attached Motorola phone.

## Framework findings

`MediaCodecList.ALL_CODECS` returned 75 codec entries. Exactly one non-encoder entry advertises `video/mpeg2`:

| Property | Framework result |
|---|---|
| Component / canonical name | `c2.amlogic.mpeg2.decoder` / same |
| Alias / encoder | false / false |
| Hardware accelerated / software only / vendor | true / false / true |
| Secure MPEG-2 variant exposed in ALL_CODECS | No. No `video/mpeg2` secure component was enumerated. The regular component reports secure-playback supported=false and required=false. Vendor XML previously captured on this ONN separately names `c2.amlogic.mpeg2.decoder.secure`; Android API enumeration did not expose that entry to this app. |
| Maximum supported instances | **9** (framework-advertised capability; not a measured sustainable concurrency count) |
| Profile/level integer pairs | (0,4), (1,4), (3,4), (4,4), (5,4); preserved as framework numeric values |
| Color format integers | 2130708361, 2135033992, 19, 21, 20, 39 |
| Supported width / height ranges | 96–1920 / 96–1088 |
| Width / height alignment | 2 / 2 |
| Supported frame-rate range | 12–60 fps |
| Bitrate range | 1–300000000 bit/s |
| Supported performance points | `PerformancePoint(1920x1088@60)` |
| `areSizeAndRateSupported(1280,720,59.94)` | true |
| `areSizeAndRateSupported(1920,1080,29.97)` | true |

The two size/rate results are framework capability answers only. The 1080i query uses the 1920×1080 size and 29.97 rate; it is not an interlace-specific playback test. The advertised max-instance value and performance point do not establish real-time or concurrent playback performance. No actual concurrent playback test was performed.

No per-codec or per-property exceptions were emitted in the complete report.

## Build, installation, and run

The temporary Java Activity uses Android framework APIs only, with AGP 8.9.2, Gradle 8.11.1, compileSdk 35, targetSdk 34, and minSdk 24. No production source, production Gradle files, UI, or playback behavior changed.

Commands and actual outcomes:

1. Offline build initially failed because AGP transitive artifacts were absent from cache (`kotlin-reflect:2.1.0`, `org.jetbrains:annotations:23.0.0`, and three other dependencies). The requested build required those dependencies; the subsequent normal build resolved them.
2. `/home/mike/.local/share/tablo-gradle-wrapper/gradlew --no-daemon --project-dir /tmp/onn-codec-inspector assembleDebug` — first attempt failed at Java compile because `CodecCapabilities.getSupportedFeatures()` and `getRequiredFeatures()` do not exist. The harness was corrected to query named features with `isFeatureSupported` / `isFeatureRequired`.
3. `/home/mike/.local/share/tablo-gradle-wrapper/gradlew --offline --no-daemon --project-dir /tmp/onn-codec-inspector assembleDebug` — **BUILD SUCCESSFUL**, 32 actionable tasks (8 executed, 24 up-to-date). Gradle emitted an SDK XML compatibility warning (installed tooling understands XML through version 3; SDK file was version 4).
4. `/home/mike/android-sdk/build-tools/35.0.0/aapt dump badging /tmp/onn-codec-inspector/app/build/outputs/apk/debug/app-debug.apk` — verified package `local.diagnostics.onncodec`, min SDK 24, target SDK 34.
5. `adb -s 192.168.0.137:5555 shell 'for p in ro.product.model ro.product.device ro.product.name ro.board.platform ro.soc.model ro.soc.manufacturer ro.hardware ro.build.version.release ro.build.version.sdk ro.build.fingerprint; do printf "%s=" "$p"; getprop "$p"; done'` — confirmed the expected ONN identity and fingerprint.
6. `adb -s 192.168.0.137:5555 install /tmp/onn-codec-inspector/app/build/outputs/apk/debug/app-debug.apk` — **Success**.
7. `adb -s 192.168.0.137:5555 shell am start -W -n local.diagnostics.onncodec/.DiagnosticActivity` — `Status: ok`, activity completed.
8. `adb -s 192.168.0.137:5555 exec-out run-as local.diagnostics.onncodec cat files/codec-inventory.txt` — captured the complete 723-line app report archived above.

APK path: `/tmp/onn-codec-inspector/app/build/outputs/apk/debug/app-debug.apk`; size 14,777 bytes; SHA-256 `27b921f31b0a3f624b7c42b5c23723a526ed67efc8e173db863ab0e243e95cca`.

## Scope and next step

Only capability enumeration was performed; no media playback or concurrent decoder sessions were started. Review the regular/secure API exposure difference and then proceed to the planned Media3 single-stream control investigation. Secure MPEG-2 runtime availability and sustainable concurrency remain unknown.
