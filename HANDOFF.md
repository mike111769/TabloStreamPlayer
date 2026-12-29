# Current Alpha Media3 development (2026-12-29)

**Worktree:** `/home/mike/Git/TabloStreamPlayer-Media3-Dev`

**Current local branch:** `alpha-media3`

**Base HEAD:** `4310f9de5dd3ed44bf8f53d686ffbca112a6e2e1`
**Source branch:** `dev/media3-playback-baseline`, which remains at the same base commit. `alpha-media3` was created from the current worktree state; all existing modified files and untracked source files were preserved. At branch creation, no commit, push, upstream change, or build was performed. The new branch has no upstream configured. The existing `dev/media3-playback-baseline` upstream mismatch was left unchanged.

## Alpha identity and versioning

- Launcher label: **TabloStream Player – Alpha**
- Application ID: `com.tablostream.player.alpha.mediadev` (unchanged)
- Initial Alpha version: `0.1.0-alpha.1`
- `versionCode`: `2`, the next integer above the ONN-installed version (`0.1.0`, code `1`)
- Debug APK: `app/build/outputs/apk/debug/tablo-stream-player-alpha-debug.apk`
- Increment `versionCode` for every installable build. Never reuse a code, including after a failed or abandoned release.
- Increment the Alpha prerelease identifier for each subsequent Alpha build (`0.1.0-alpha.2`, then `.3`, etc.); do not reset the integer code when the semantic version changes.
- No ONN installation was performed for the Alpha build; see the publication record below.

## Alpha baseline publication (2026-12-29)

- Baseline commit: `f8cb925121a272132adf35d930a2c669a579717a` (`Establish TabloStream Player Alpha baseline`). It contains the ten intended Alpha source, UI, diagnostics, and documentation files.
- Pushed explicitly with `git push origin alpha-media3`; the remote created `alpha-media3`. No other branch was pushed. The existing `dev/media3-playback-baseline` and main/Alpha-Alpha worktrees were not modified.
- Build command: `./gradlew --offline --no-daemon assembleDebug` — **BUILD SUCCESSFUL** (37 actionable tasks).
- Verified APK: `app/build/outputs/apk/debug/tablo-stream-player-alpha-debug.apk`, 78,427,240 bytes. APK metadata and `aapt dump badging` confirm package `com.tablostream.player.alpha.mediadev`, label `TabloStream Player – Alpha`, version `0.1.0-alpha.1`, versionCode `2`.
- No ONN install was performed for the Alpha build.
- `gh` is installed (2.46.0), but `gh auth status` reports the configured GitHub token is invalid. The GitHub prerelease `v0.1.0-alpha.1` and APK release asset were therefore not created. The APK is ready locally; prerelease URL is not available yet.

## Current working features

- Media3/ExoPlayer is the active live-TV path. The native FFmpeg path remains available in source.
- The existing MPEG-2 renderer experiment is preserved: for 480-line video only, set `MediaFormat.KEY_FRAME_RATE` to `29.97f`. No additional codec parameters or renderer changes were introduced in this transition.
- Launch opens the real local Tablo EPG. The ONN returned 47 channels and 14,464 program airings; 14,336 airings matched those channels. The schedule cache is identity-scoped, schema-versioned, atomic, and survived an app restart.
- The compact time grid has one-line channel labels and program/title-time text where space allows, starts at the current local hour, and pages only fully visible rows. Remote CHANNEL UP/DOWN page the guide; LEFT opens the sidebar.
- Settings exposes Tablo sign-in/connection, local guide refresh/cache status, server details, and diagnostics export.
- Watch Recorded Video retrieved one actual Tablo recording (`The Rundown`) in the ONN test. The local recording watch path and playback are implemented but not yet hardware-tested.
- Live playback overlay includes a local clock. Persistent diagnostic logging records session IDs, Tablo/HTTP activity with secrets redacted, Media3 format/decoder/surface/state/errors/load retries, first frame, and dropped frames. Redaction masks named credential/session fields and UUID-shaped values in generic HTTP `details` fields while preserving error codes and descriptions.

## Known issues and verification boundaries

- Tablo guide and recording routes are based on an unofficial reverse-engineered local protocol, not an official public API contract.
- Recording-list retrieval is device-verified for one item. Starting and watching a recording has not been verified.
- The recent UI builds compiled and were installed before this Alpha identity transition. No build was run after changing the label/version/APK filename. The current Alpha APK artifact does not exist yet.
- Public Media3 callbacks used here do not expose MPEG-2 sequence-header frame rate, parser frame duration, or reliable interlace state; logs mark these unavailable.
- Live channel playback, playback controls, repeated entry/recovery, and longer-term everyday use remain the next device tests. The existing 480-line frame-rate hint still needs validation against the actual MPEG-2 sequence-header rate.

## Diagnostics

- ONN persistent file: `/data/user/0/com.tablostream.player.alpha.mediadev/files/diagnostics/diagnostics.log`
- Rotation: 2 MiB per file; current log plus three backups.
- Settings has Export Diagnostics to ZIP.
- Retrieve current log: `adb -s 192.168.0.137:5555 exec-out run-as com.tablostream.player.alpha.mediadev cat files/diagnostics/diagnostics.log > diagnostics.log`
- Do not upload logs without checking for secrets and private recording metadata.

## Next development priorities

1. Build the Alpha identity and verify package, label, version code/name, APK filename, and install on the ONN without clearing its data.
2. Test everyday EPG use, including page-by-page CHANNEL UP/DOWN and horizontal time movement.
3. Test live Media3 playback on FOX 26.1, then KPRC 2.1 and 2.3; capture first/second-entry diagnostics and recovery behavior.
4. Start one existing recording and verify Media3 playback, pause/resume, seek, and return to the library without changing the recording schedule.
5. Review the 480-line `29.97f` hint against stream-reported MPEG-2 rate before changing it.

## Historical Media3 development state

The `dev/media3-playback-baseline` branch remains the source baseline at `4310f9de5dd3ed44bf8f53d686ffbca112a6e2e1`. `alpha-media3` is a local development successor created at that same HEAD and carries the existing uncommitted guide, recordings, diagnostics, and renderer work. The working changes are intentionally uncommitted and unstaged for review. Do not commit or push until the user reviews the exact diff and staged-file list.

# TV Guide, Settings, and Diagnostics usability work (2026-12-29; Media3 Dev baseline)

This section records the tested `dev/media3-playback-baseline` build state before Alpha branding/versioning. The current Alpha identity and outstanding work are described above.

**Worktree:** `/home/mike/Git/TabloStreamPlayer-Media3-Dev`

**Branch:** `dev/media3-playback-baseline` (tracking remains the pre-existing mismatched `origin/alpha-alpha-mpeg2-inspection`; do not change it here).
**Git policy:** local review only. Do not commit or push this work. Existing uncommitted Media3 playback, APK identity, and MPEG-2 480-line `KEY_FRAME_RATE=29.97f` experiment are preserved.

This work adds a launch-to-guide Canvas EPG using only local Tablo channel and airing data, current-time positioning and NOW marker, remote channel-up/down page moves, a LEFT sidebar, Settings, a local recording-library screen, a live-playback clock, and expanded persistent playback/network diagnostics. Schedule rendering is virtualized by visible channel rows; it is not a fabricated channel/program list. Settings and recordings remain reachable without guide data.

**Verified local data path:** the app signs requests to the Tablo server URL already selected for the account, using the existing local request-signing/session mechanism. On the ONN, `GET /guide/channels` returned 47 path references and `/batch` resolved the channel records. `GET /guide/airings` returned 14,464 references (290 batches of 50); the first batch returned full airing records with `airing_details` (`channel_path`, `datetime`, `duration`, `show_title`) and nested `episode` metadata. After timestamp parsing was hardened, the ONN log recorded `LOCAL_AIRINGS_FETCH_COMPLETE | paths=14464 resolved=14464 failedBatches=0`. The resulting 4,585,349-byte app-private cache survived a force-stop/relaunch; startup logged `SCHEDULE_CACHE_LOADED | programs=14464` and `SCHEDULE_CACHE_CURRENT | programs=14464`. The schedule-data path is therefore verified on this Tablo/account, while visual readability and remote navigation still need user review. This is an unofficial reverse-engineered local protocol, not an official Tablo API contract. No cloud guide provider is used.

**Recordings:** the ONN returned one existing recording through `/recordings/airings` and `/batch` (`paths=1 resolved=1`); the user confirmed the recording “The Rundown” appeared in the app. Recording watch/playback was not started or verified. The route is still unofficial reverse-engineered local protocol, not an official Tablo API contract. No recording is scheduled by this app.

**Cache and stale fallback:** actual schedule data is saved in an identity-scoped, schema-versioned JSON envelope using Android `AtomicFile`, with a 16 MiB bound. The guide displays cached entries immediately; a background refresh starts when the cache is absent or at least six hours old. A failed refresh leaves existing data on screen. No schedule cache exists yet for this new development package; the previous ONN run showed the parser failure and therefore did not write fake/empty guide data.

**Diagnostics:** persistent file `/data/user/0/com.tablostream.player.alpha.mediadev/files/diagnostics/diagnostics.log`; rotates at 2 MiB, retaining current plus three backups. Settings has an Export Diagnostics action that copies the available logs into a ZIP through Android document picker. Retrieve the current file with:

```sh
adb -s 192.168.0.137:5555 exec-out run-as com.tablostream.player.alpha.mediadev cat files/diagnostics/diagnostics.log > diagnostics.log
```

Request/response logging excludes credentials, tokens, auth-header values, and full playlist URLs. It records app/playback session IDs, safe endpoint paths, batch progress/failure, Media3 format and decoder events, source/load retries, surface, buffering, dropped frames, and playback errors. MPEG-2 sequence-header frame rate and parser frame duration are not exposed by the current public Media3 listener; they are reported as unavailable. No stream URL or credential is added for this UI task.

**Build/device:** final `./gradlew --offline --no-daemon assembleDebug` after guide-view sizing, typography, timeline-start, and compact-row fixes completed **BUILD SUCCESSFUL**. APK: `app/build/outputs/apk/debug/tablo-stream-player-media3-dev-debug.apk`, 78,504,778 bytes; package `com.tablostream.player.alpha.mediadev`; label `TabloStream Player – Media3 Dev`; version `0.1.0`. ONN `192.168.0.137:5555` reported `device`; replacement install returned `Success`; package code path and version were verified. The app was relaunched and startup-cache loading was verified. The corrected view logged a 1920×1080 viewport and `channels=47 airings=14464 channelMatchedAirings=14336`. Build and data-path checks do not establish user-perceived guide usability or live-stream/recording playback.

**Current observed ONN behavior:** the first two schedule attempts exposed the timestamp parsing mismatch and left the UI without data; after the focused fix, all 14,464 airings resolved and the cache loaded on a later app start. The user initially saw the Settings text “no program schedule cached” before that background fetch completed; it was stale rendered UI text, not a failed cache write. One recording appeared and was confirmed by the user. No recording or live-TV playback was started in this task. No playback hardware success is claimed.

**Rendering correction:** the first ONN run showed an empty-looking guide. `EpgGuideView.onMeasure` passed a resolved pixel size where Android expected a packed measure-spec, so it could measure the Canvas incorrectly. It now delegates both incoming specs to `View.onMeasure`. Diagnostic events confirm a 1920×1080 viewport, 47 channel rows, and 14,336 airing-to-channel matches. After the user reported oversized text and a blank 1 PM column at 2:15 PM, typography was reduced and the initial timeline moved to the current local hour. After the user reported two channels cut off below the screen, rows were compacted to one line: `2.3 <call sign>` and, when space allows, `<program> 2:00pm-3:00pm`. Row paging now counts only fully visible rows; channel network subtitles were removed from the channel column. The latest APK is installed and launched for testing.

**Remaining work:** user should review the populated guide's room-distance readability and remote page/time navigation. Recording playback remains untested; verify it later without scheduling anything. Keep the existing decoder experiment unchanged. All source/docs remain uncommitted and unpushed; the branch's existing upstream tracking mismatch is unchanged.

# Current Active Investigation — ONN Capabilities and Media3 (2026-12-29)

## Separate Media3 playback baseline — active local worktree (2026-12-29)

**Worktree:** /home/mike/Git/TabloStreamPlayer-Media3-Dev
**Branch:** dev/media3-playback-baseline
**Starting HEAD/base:** 7737769e89b4839acbd48df1a8b946609d7c6eda, fetched from origin/alpha-alpha-mpeg2-inspection. The original Alpha-Alpha worktree remains at f16db1c (0 commits ahead, 27 behind origin), with no tracked changes and the same two preserved untracked items; it was not fast-forwarded or modified. Only the approved remote-tracking fetch advanced its origin reference.

All three Media3 dependencies were already present in app/build.gradle.kts (ExoPlayer, HLS, and UI 1.7.1); dependency declarations were not changed. The debug build has only applicationIdSuffix = .mediadev, yielding com.tablostream.player.alpha.mediadev. The manifest now fully qualifies com.tablostream.player.MainActivity, because the first launch with a relative activity name failed under the suffix.

tuneChannel() now creates the Tablo watch session and directly calls showPlayer(); it no longer runs NativeFfmpeg.decodeTest(). showNativePlayer() and the native FFmpeg code remain in the tree. Media3 diagnostics are recorded through DiagnosticLogger for watch session start/end, ExoPlayer initialization, video decoder, first rendered frame, video size/pixel aspect ratio, loading/playback states, playback errors, dropped frames, and 15-second sustained playback snapshots. Playlist URLs and session tokens are not included in these new event details. The prior Media3 view sizing/aspect behavior is unchanged.

**Build/install:** ./gradlew --offline --no-daemon assembleDebug succeeded after the new worktree received an ignored local.properties pointing to /home/mike/android-sdk. The first build attempt had no SDK path; the first launch attempt resolved .MainActivity to the suffixed package and failed. After the manifest correction, the final build succeeded (37 tasks), the APK at app/build/outputs/apk/debug/app-debug.apk verified as com.tablostream.player.alpha.mediadev, install returned Success, and launch returned Status: ok. The original com.tablostream.player.alpha package path remains installed. No credentials or app data were copied; the new package is open for normal sign-in.

Build output files, outside this repository:
- /tmp/TabloStreamPlayer-Media3-Dev-assembleDebug-20261229.log — initial SDK-location failure.
- /tmp/TabloStreamPlayer-Media3-Dev-assembleDebug-20261229-sdk-configured.log — successful build before manifest correction.
- /tmp/TabloStreamPlayer-Media3-Dev-assembleDebug-20261229-manifest-fix.log — final successful build.

**Playback not yet tested:** the new package has no copied sign-in state. The user must sign in normally and try FOX 26.1 first. Once basic playback works, test KPRC 2.1; then capture the app-private files/diagnostics/diagnostics.log from the Media3 package. No playback log or hardware success is claimed yet.

**Current order:** (1) basic Media3 playback on FOX 26.1 720p/59.94; (2) KPRC 2.1 1080i/29.97; (3) playback controls; (4) multiple simultaneous streams. No changes have been committed or pushed; the local changes are for review.

---

## ONN MediaCodec API inventory completed

The isolated Java diagnostic app was built and run on the verified ONN 4K Streaming Box using only ADB serial `192.168.0.137:5555`. App-reported identity: Android 14/API 34, Amlogic S4, SoC `AMLS905Y4`, fingerprint `onn/onn_4k_gtv/YOC:14/URO4.260304.092/16202347:user/release-keys`. Package was uniquely named `local.diagnostics.onncodec`; no TabloStreamPlayer package was installed, replaced, or modified.

- `MediaCodecList.ALL_CODECS` returned 75 entries, with no query exceptions.
- One non-encoder advertised `video/mpeg2`: `c2.amlogic.mpeg2.decoder` (canonical name same, not alias; hardware-accelerated=true, software-only=false, vendor=true).
- `getMaxSupportedInstances()` returned **9**. This is a framework-advertised upper-bound capability, not a tested sustainable concurrency result.
- The secure MPEG-2 component named in prior vendor XML was **not exposed** in this app's ALL_CODECS enumeration. The regular component reports secure playback unsupported/not required.
- Profile/level integer pairs: `(0,4), (1,4), (3,4), (4,4), (5,4)`; color formats: `2130708361, 2135033992, 19, 21, 20, 39`.
- Widths 96–1920, heights 96–1088, both alignments 2; frame rates 12–60; bitrate 1–300000000; performance point `1920x1088@60`.
- Both framework size/rate queries returned true: 1280×720@59.94 and 1920×1080@29.97. The latter is not an interlace-specific playback test.
- No media playback or concurrent-instance test was performed.

**Build:** final offline Gradle command completed **BUILD SUCCESSFUL**: `/home/mike/.local/share/tablo-gradle-wrapper/gradlew --offline --no-daemon --project-dir /tmp/onn-codec-inspector assembleDebug`. The first offline build lacked cached transitive artifacts; the first online build found invalid calls to non-existent feature-array methods in the temporary source. Those were corrected to per-feature queries; final offline build passed. No production Gradle files were changed.

**Install/run:** `aapt dump badging` verified `local.diagnostics.onncodec` (minSdk 24, targetSdk 34). The explicit ONN-targeted install returned **Success**; `am start -W` returned `Status: ok`; the complete app report was captured from app-private storage.

Artifacts:
- Complete raw framework report, 723 lines / 18,689 bytes: `diagnostics/onn/ONN-MEDIACODEC-INVENTORY-2026-12-29.txt`, commit `84260a1f378321f379b834cbc62ff93b18c52370`.
- Concise report with exact commands, results, and limitations: `diagnostics/onn/ONN-MEDIACODEC-INVENTORY-2026-12-29-REPORT.md`, commit `c14265b64954b87f1e8c3ff05781d758de6356a9`.
- Investigation document results update: commit `78ac202b065c8af89fc95d40a5a13fe364bd4578`.
- Scratch source/APK are only under `/tmp/onn-codec-inspector`; source was not uploaded.

The local Alpha-Alpha worktree was **not fast-forwarded, merged, rebased, or reset**. Its two untracked items remain preserved. No production source, playback behavior, UI, or production build configuration was changed.

**Next action:** review the API vs vendor-XML secure-decoder exposure difference, then start the Media3 single-stream control investigation. Secure MPEG-2 runtime usability and sustained/concurrent decoder performance remain unknown.

---

## Latest Codex Git synchronization inspection — 2026-12-29

**Task:** Read-only inspection after the user approved `git fetch origin alpha-alpha-mpeg2-inspection`.

**User-reported Codex results:**
- Current local branch: `alpha-alpha-mpeg2-inspection`.
- Tracked working tree: no modifications reported.
- Local commits ahead of `origin/alpha-alpha-mpeg2-inspection`: `0`.
- Remote commits ahead of local: `21`.
- Fast-forward: reported possible.
- Two untracked user items remain and must be preserved:
  - `alpha-experiments/ffmpegkit-armv7-neon-build/ffbuild/config.sh.pre-path-fix`
  - `tmp/diagnostics/channel-comparison-20261213-193830/`

**Commands Codex reports running:**
```bash
git fetch origin alpha-alpha-mpeg2-inspection
git status --short --branch
git branch --show-current
git rev-list --left-right --count HEAD...origin/alpha-alpha-mpeg2-inspection
```

**Interpretation and boundary:**
- The fetch was approved and completed.
- No merge, rebase, reset, or fast-forward was performed.
- The local branch is reported to be 21 commits behind and has no unique local commits; the untracked items are separate user data and must remain untouched.
- Fast-forward readiness is only an observation, **not approval** to move the branch.
- Await the user's explicit instruction before fast-forwarding. Do not delete, stage, overwrite, or otherwise alter the two untracked items as part of synchronization.

**Source of evidence:** Results were reported by Codex and supplied by the user in chat; ChatGPT has not independently inspected the local Ubuntu worktree. The GitHub branch can be inspected remotely, but that does not reveal the local untracked files or local HEAD.

**Next task after synchronization is explicitly authorized and completed:** Resume the isolated Android MediaCodec API inventory in `ONN-MEDIA3-CAPABILITY-INVESTIGATION.md`. Keep the scratch harness outside the project repository and target the ONN with `adb -s 192.168.0.137:5555`.


## Next action — isolated Android MediaCodec API inventory

Use the task-specific section in `ONN-MEDIA3-CAPABILITY-INVESTIGATION.md` titled “Next implementation unit — isolated Android API diagnostic harness.” Build a temporary diagnostic app outside the project repository, query Android `MediaCodecList` / `MediaCodecInfo` on the verified ONN (`adb -s 192.168.0.137:5555`), and record complete results. No production source/build/UI/playback changes. The official API describes max instances as an upper-bound hint, not a guarantee of sustainable concurrency. After obtaining the API inventory, review it before proceeding to Media3 single-stream controls.


## Current task and next action — 2026-12-29

The correctly targeted ONN diagnostic capture is archived at `diagnostics/onn/ONN-HARDWARE-CODEC-CAPTURE-2026-12-29.txt`. The device identifies as ONN 4K Streaming Box / YOC, Amlogic S4, SoC `AMLS905Y4`, Android 14/API 34. Vendor XML advertises regular and secure MPEG-2 decoder performance points of 1920×1080 @ 60; no MPEG-2 `concurrent-instances` limit is declared in the shown entries.

**Next:** execute the isolated Android API diagnostic harness defined in `ONN-MEDIA3-CAPABILITY-INVESTIGATION.md` under “Next implementation unit — isolated Android API diagnostic harness.” Use scratch path `/tmp/onn-codec-inspector`, unique temporary application ID, and explicit target `adb -s 192.168.0.137:5555`. Query `MediaCodecList`, MPEG-2 codec identity/classification, profiles, video capabilities, supported performance points, secure variants, and `getMaxSupportedInstances()`. Preserve and archive all output over 100 lines under `diagnostics/onn/`. Do not modify production source/build/UI/playback or install over TabloStreamPlayer.


## Confirmed ONN ADB target — 2026-12-29

Fresh `adb devices -l` output identifies:
- ONN: `192.168.0.137:5555`, product `onn_4k_gtv`, model `onn__4K_Streaming_Box`, device `YOC`, transport_id `2`.
- Motorola phone: `ZY22JRC76G`, product `boston_g`, model `moto_g_stylus_5G___2024`, transport_id `1`.

Use `adb -s 192.168.0.137:5555` for all ONN commands while that exact entry remains connected. The initial capture targeted the Motorola phone; its output must not be used as ONN evidence.


## Critical correction — initial ADB target was the phone, not ONN (2026-12-29)

The serial `ZY22JRC76G` used for the first capture is the user's Motorola moto g stylus 5G (2024), not the ONN. Evidence: model `moto g stylus 5G - 2024`, board platform `parrot`, SoC `SM6450`, manufacturer `QTI`, hardware `qcom`. The files `/tmp/onn-getprop.txt`, `/tmp/onn-media-codec.txt`, and `/tmp/onn-codec-config.txt` are therefore phone-side output and must not be used for ONN conclusions. The media-codecs excerpt and its commented Lahaina table are phone data.

The current ONN ADB serial is **not yet identified**. Before further device diagnostics, obtain `adb devices -l`, identify the ONN by model/product information and user confirmation, then use only `adb -s <confirmed_ONN_SERIAL>`. Do not use `ZY22JRC76G` or assume the historical `192.168.0.137:5555` address.


## Latest investigation note — 2026-12-29

The user's first shell capture used the explicit ONN ADB serial `ZY22JRC76G`. `dumpsys media.codec` is not registered on this Android build (`Can't find service: media.codec`), so its redirected file is empty; this is not evidence that MPEG-2 decoding is unavailable. The codec configuration excerpt includes a vendor MPEG-2 limits row (1920×1088; frame-rate columns 30/40; trailing value 244800), but its table heading/source and applicability to the active component still need verification. See `ONN-MEDIA3-CAPABILITY-INVESTIGATION.md`. Next: inspect the XML table context and exact decoder component declaration, then query Android `MediaCodecList` / `getMaxSupportedInstances()` through an Android-side diagnostic harness. No source changes or playback tests have been made.


**Repository:** `mike111769/TabloStreamPlayer`  
**Branch:** `alpha-alpha-mpeg2-inspection`  
**Package:** `com.tablostream.player.alpha`  
**Task details:** `ONN-MEDIA3-CAPABILITY-INVESTIGATION.md`  
**Cross-project reference:** `mike111769/AI-Development-Logs/DEVELOPMENT-REFERENCE.md`  
**Status:** Investigation only. No production source changes authorized by this handoff.

This active investigation supersedes the older December 13 BWDIF comparison as the immediate next task. Historical findings below remain available as context; do not treat their old next-step instructions as current.

## Confirmed current priorities

1. Inspect Android/ONN codec capabilities first, including MPEG-2 decoder identity, hardware/software/vendor classification, profiles, supported dimensions/rates, and `getMaxSupportedInstances()` declarations. Distinguish advertised capability from proven concurrent performance.
2. Establish Media3 single-stream playback and verify pause/resume, seek, rewind, fast-forward, sync, and stability.
3. Determine whether the Tablo source/session/time-shift buffer actually supports pause and seek; do not assume player UI controls create upstream seekability.
4. Only after single-stream controls work, test two independent OTA streams (first FOX 26.1 720p59.94 plus a second channel, then two 1080i channels).
5. Compare LibVLC only after Media3 baseline testing.

Controls are more important than dual-picture support. Do not begin dual-stream or LibVLC implementation now.

## Device targeting — critical

The ONN was confirmed connected and authorized on 2026-12-29. The user's phone may also be connected to ADB. **Always use `adb -s <ONN_SERIAL>` for every ONN command. Never use unqualified `adb shell`.** The current serial is recorded in the private cross-project development reference. Do not use the old IP-based ADB target recorded in historical notes.

The user runs commands locally. Start user-run terminal blocks with `clear`; do not use `exit`, `exit 1`, or `|| exit`.

---

## Historical handoff: Guide Cache Hardening (3)

**Updated:** 2026-12-25 (Central Time)  
**Repository:** `mike111769/TabloStreamPlayer`  
**Active branch:** `alpha-alpha-mpeg2-inspection`  
**Latest handoff update:** Guide Cache Hardening (3) — versioned cache envelope, account fingerprint isolation, corruption and timestamp validation, and duplicate-refresh guard are implemented. Production Kotlin cache logic passed the standalone JVM regression harness and the debug build. No additional ONN cache lifecycle testing was performed in this hardening task.
**Original guide-cache implementation commit:** fc6a78a7b4d9dd129663b06867df5fd70f2917cd — Implement persistent local OTA channel-guide caching and update handoff
**Previous source commit:** `bd2fbc79ade3cfbbf9c310c3575d68949a85644c` — Trace MPEG-2 sequence aspect-ratio signalling
**Latest trace-upload commit:** `e88bddf` — Add four-channel MPEG-2 playback diagnostic traces

## Guide-cache hardening status (2026-12-25)

- Production cache serialization, schema handling, freshness, and account/profile/server fingerprinting live in GuideCacheStore.kt. MainActivity uses a SharedPreferences adapter that stores one complete envelope in one key with a synchronous commit.
- Cached channels still display before startup refresh. Entries at least 24 hours old remain usable while refresh runs; entries older than seven days, with an unsupported schema, malformed data, incomplete identity, a fingerprint mismatch, or future timestamps are cleared.
- The previous unversioned cache format is intentionally invalidated rather than migrated because it did not contain an account fingerprint.
- A refresh guard covers startup validation/refresh, sign-in refresh, and manual guide loads.
- GuideCacheStoreHarness.java executes the production Kotlin store and passed six JVM regression groups. The normal debug build passed. The harness does not exercise Android SharedPreferences or Activity lifecycle.
- Cache cold-start, offline, refresh success/failure, and cross-account behavior have not been independently verified on ONN in this hardening task. Do not describe those as hardware-tested.
- Engineering report: GUIDE-CACHE-HARDENING-2026-12-25-REPORT.md. Execution log: GUIDE-CACHE-HARDENING-2026-12-25-EXECUTION-LOG.md.

## Confirmed objective

FOX 26.1 plays substantially better than the other three test channels. Determine why their playback behavior differs by comparing channel-specific traces and identifying the first subsystem divergence. Do not assume a particular pause interval, symptom frequency, or cause. The inherited “10–15-second pause” is not a currently verified symptom and must not be used as a premise.

## Project safeguards and environment

- Continue on `alpha-alpha-mpeg2-inspection`; never create or switch branches without explicit permission.
- Keep TabloView Player, TabloView Player Alpha, TabloStream Player Alpha, and other TabloStream variants distinct.
- Current target package: `com.tablostream.player.alpha`. Verify package identity before any APK installation.
- ONN ADB target: `adb -s <ONN_SERIAL>`.
- Ubuntu clone: `~/Downloads/TabloStreamPlayer-Alpha-GitSync`.
- Gradle wrapper: `~/.local/share/tablo-gradle-wrapper/gradlew assembleDebug`.
- Android SDK: `/home/mike/android-sdk`.
- User runs local commands; assistant cannot access the user's Ubuntu clone or ONN directly. The phone may also be attached, so every ONN command must select the explicit ONN serial.
- Group related terminal commands in one block, start routine blocks with `clear`, and do not use `exit`, `exit 1`, or `|| exit`.
- Avoid unnecessary log uploads; user prefers roughly two uploads per 24 hours.
- Handoff cadence: update this file every **4 user messages** (not assistant turns), using the `<TOPIC> (x)` naming format. This update resets the count.

## Current source, build, and device state

- Source fix commit: `e606800e935e75f42488d831a2877b4adcab3b3a` — Fix duplicated native function opening that blocks C++ compilation.
- User successfully built the diagnostic APK: **BUILD SUCCESSFUL**.
- APK package verified as `com.tablostream.player.alpha`, version `0.1.0`.
- User installed it on ONN using the explicit ADB target; ADB returned **Success**.
- Latest trace-upload commit `e88bddf` was pushed successfully to the same active branch. Local branch was reported synchronized with origin.
- One untracked local folder remains untouched: `tmp/diagnostics/channel-comparison-20261213-193830/`. Do not delete or alter it; its contents have not been inspected.

## Diagnostic logger and decoder context

- Each playback session writes a CSV under app-private path:
  `/data/user/0/com.tablostream.player.alpha/files/diagnostics/`
- Filename pattern: `native-trace-YYYYMMDD-HHMMSS-mmm-<channel>.csv`.
- Retains newest four traces; each CSV cap was increased from 32 MiB to 64 MiB in commit `b2d79e915c3a6dca28798d2e1aedc4abd4f84a96`; bounded 8,192-event queue and dedicated writer thread. This doubles the per-session ceiling while preserving bounded storage (up to roughly 256 MiB for four full traces). The change is committed but still needs a user-side build and runtime verification.
- The CSV cap applies **only to the per-session CSV trace**, not to the separate `native-debug.txt` app log. The 64 MiB cap and aspect-ratio instrumentation are now confirmed in the user's built and installed diagnostic APK.
- Trace includes wall-clock timestamp with UTC offset, monotonic time, sequence, stream metadata, MPEG-2 headers, per-packet demux timing, codec lifecycle/output/release timing, rendered-frame callbacks, audio/AudioTrack state, and trace drop counts.
- `onFrameRendered` is a MediaCodec render callback, not proof of physical panel scanout.
- Target hardware video decoder is `c2.amlogic.mpeg2.decoder`; code attempts explicit creation then MIME fallback. Check `CODEC_CREATE_RESULT` / `CODEC_ACTIVE`; do not assume explicit component succeeded.
- FFmpeg handles demuxing and audio decode; Android MediaCodec remains the hardware MPEG-2 video decoder.
- Do not change decoder selection, buffering, timing, or synchronization policy during this diagnostic comparison.

## Four-channel trace upload (2026-12-13 evening, Central)

The user successfully committed and pushed four CSV traces plus `native-debug.txt` in commit `e88bddf` (five files, 526,089 inserted lines; approximately 92 MB of local file content, compressed push 18.22 MiB). The upload completed successfully on `alpha-alpha-mpeg2-inspection`.

Uploaded trace files:
- `native-trace-20261213-192342-997-26_1__KRIVDT1.csv` — FOX 26.1, 33,554,355 bytes; reached the 32 MiB CSV cap, so its tail is incomplete.
- `native-trace-20261213-192949-851-2_1__KPRCDT1.csv` — KPRC 2.1, 21,375,796 bytes.
- `native-trace-20261213-193425-155-11_1__KHOUDT1.csv` — KHOU 11.1, 9,919,324 bytes.
- `native-trace-20261213-194330-482-2_3__KPRCDT3.csv` — KPRC 2.3, 27,750,558 bytes.
- `native-debug.txt` — separate app log, 932 lines / about 369 KB. The CSV cap does not limit this file.

Test-content differences must be retained when interpreting:
- FOX 26.1: football game through transition into commercials; user intentionally left this channel running longest to accumulate data.
- KPRC 2.1 and KHOU 11.1: tests began while already showing commercials.
- KPRC 2.3: original Star Trek episode; user observed a slow-motion/“Matrix”-like effect around 7:46 PM Central during an action scene, and later step → pause → repeat motion during an Enterprise-in-orbit scene. These are qualitative observations, not diagnoses. Correlate them with trace wall-clock and monotonic timestamps.

## Initial format and instrumentation findings

| Channel | Encoded format | MPEG-2 scan characteristics |
|---|---|---|
| FOX 26.1 | 1280×720, 59.94 fps | Progressive |
| KPRC 2.1 | 1920×1080, 29.97 fps | Interlaced |
| KHOU 11.1 | 1920×1080, 29.97 fps | Interlaced |
| KPRC 2.3 | 704×480, 29.97 fps | Interlaced |

- KPRC 2.3 bitstream reports `progressive_sequence=0`, `top_field_first=1`, and `progressive_frame=0`. The original trace did not preserve MPEG-2 sequence-header aspect-ratio code; the current source now logs `aspect_ratio_code` in each `MPEG2_BITSTREAM_HEADER` detail so the next capture can confirm or reject the user's 4:3 impression.
- 704×480 alone does not prove 4:3. The new build records `aspect_ratio_code`; a current KPRC 2.3 observation confirms the displayed picture remains 4:3 during *Star Trek: The Next Generation*, but the bitstream's signalled aspect code still needs confirmation from a new trace.
- Preliminary `CODEC_CREATE_RESULT` observations indicate all four channels created the same Amlogic decoder; no evidence so far that one channel fell back to software video decoding.
- FOX trace hit the 32 MiB cap and reports dropped events at the tail. The other three traces were reported to have no cap issue and zero dropped events.
- Around the user's reported 7:46 PM scene, the KPRC 2.3 trace shows a video input queue gap of about 175 ms at approximately 19:46:00.148 Central; the associated demux read itself was only about 1.25 ms. A cluster of five `CODEC_FRAME_RENDERED_CB` records was delivered around 19:46:00.098, with callback dispatch delays roughly 76–160 ms, while the callback's recorded render-system timestamps are spaced at approximately 16.7 ms. These are different clocks: delayed callback delivery is not proof that physical presentation was late. AudioTrack underruns remained zero. This is a useful timing correlation, not a root-cause finding.
- KPRC 2.3 end-of-session cumulative figures: 19,890 decoder output frames; 18,812 classified late; 17,304 classified >20 ms late; 1,372 video packet gaps >100 ms; zero AudioTrack underruns. These cumulative metrics are clues, not proof that every late frame was visibly bad or that any single subsystem caused the effect.

## Older FOX capture context

Older capture: `tmp/diagnostics/native-debug-program-commercial-20261213.txt`. It predates the new event logger and cannot provide the same per-event comparison. It showed 720p59.94 progressive MPEG-2, 14 AudioTrack underruns, and rising late-frame rates near the end, but cumulative metrics do not establish cause. Do not conflate it with the new four-channel trace set.

## Current controlled playback experiment (2026-12-13 evening, Central)

- User built and installed the updated diagnostic APK containing the 64 MiB CSV cap and MPEG-2 sequence-header `aspect_ratio_code` logging.
- User is testing KPRC 2.3 with **FFmpeg software video decoding** and **Automatic deinterlacing**. This intentionally changes both variables relative to the prior baseline (hardware-only decoder mode 2 and deinterlacing Off mode 1); it is a combined intervention, not an isolated test of either variable.
- At the latest user observation, the program had advanced from the original *Star Trek* episode to *Star Trek: The Next Generation*. The picture was still 4:3, and the channel had just gone to commercial at **8:14 PM Central**.
- Do not ask the user to change settings or capture/upload another log immediately. First obtain the user's qualitative result: whether the earlier slow-motion/“Matrix” effect and step→pause→repeat motion improved, whether motion is consistently smooth, whether audio remains synchronized, and whether CPU load/performance is acceptable.
- If playback improves, this supports a problem associated with the prior hardware-only + deinterlacing-Off combination, but does not identify which setting was responsible. Follow with one carefully chosen isolated test only after reviewing the result.
- The displayed 4:3 format is a content/format observation, not evidence of a playback fault. Use the new `aspect_ratio_code` trace field to confirm the stream's signalling when a new trace is eventually collected.

## Latest software-decoder test observation (2026-12-13, approximately 8:14–8:19 PM Central)

- User reports the earlier stop/catch-up behavior is no longer occurring, but motion still follows a repeating timed **play → pause → play → pause** rhythm. Do not describe this as smooth playback, a slideshow, or simply slow motion; user's clarification is explicit.
- The test was run on KPRC 2.3 with FFmpeg software decoding and Automatic deinterlacing. The result indicates a behavioral change but not a fix. Since both settings changed together, their individual contributions remain unknown.
- User agreed to stop playback and collect diagnostics. Playback should be stopped without changing either setting. Do not clear `native-debug.txt` or delete any existing traces. First list `files/diagnostics` and identify the current session CSV and debug log, then retrieve both. ADB target remains the explicit ONN serial recorded in the private cross-project development reference; package remains `com.tablostream.player.alpha`.
- First local command given: `adb -s <ONN_SERIAL> shell run-as com.tablostream.player.alpha ls -lht files/diagnostics`. Await its output before giving exact export commands so the current trace filename is selected and preserved.

## Exact next steps

1. Retrieve the current session CSV and `native-debug.txt` without clearing or overwriting any existing diagnostic files.
2. Continue analysis of the four uploaded traces, correlating user observations with both wall-clock and monotonic timestamps.
2. Identify the earliest meaningful divergence across demux packet arrival/read timing, codec input waits, decoder output cadence, output release/render callbacks, and audio/AudioTrack timing.
3. Investigate whether stream scan mode, resolution, frame rate, bitrate, and field/picture cadence explain differences; explicitly verify aspect-ratio signalling before asserting 4:3.
4. User-side build/runtime verification is needed for the 64 MiB CSV cap and new MPEG-2 `aspect_ratio_code` field. The cap remains bounded; four full captures could occupy roughly 256 MiB. The aspect-ratio instrumentation is diagnostic-only. Do not change playback policy.
5. If another capture is needed, keep the number of uploads low and gather a targeted set that answers a specific unresolved question.
6. Do not change decoder selection, buffering, timing, or synchronization policy until trace evidence identifies the cause.

## Exact stopping point

Four channel traces and the separate debug log are safely committed and pushed in `e88bddf`. FOX's longer run hit the old 32 MiB CSV trace cap; the separate `native-debug.txt` is unaffected. The user built and installed the updated APK with a 64 MiB per-session CSV cap and MPEG-2 `aspect_ratio_code` logging. The controlled KPRC 2.3 test used FFmpeg software decoding plus Automatic deinterlacing. The picture remained 4:3; the channel went to commercial at 8:14 PM Central. User reports the stop/catch-up symptom disappeared, but a repeating timed play→pause→play→pause rhythm remained. Playback is now to be stopped, and the current CSV plus `native-debug.txt` retrieved without clearing or deleting anything. No root cause has been established.

## New KPRC 2.3 software + Automatic trace (2026-12-13, 8:13–8:20 PM Central)

- User successfully merged and pushed local diagnostic commit `e18e343` plus merge commit `ec36bb7`; active branch is synchronized with origin. The untracked folder `tmp/diagnostics/channel-comparison-20261213-193830/` remains untouched.
- New trace and app log are committed in `e18e343`:
  - `tmp/diagnostics/software-auto-20261213/native-trace-20261213-201313-554-2_3__KPRCDT3.csv` (~12 MiB; 71,274 events; complete through 20:20:11.955 Central)
  - `tmp/diagnostics/software-auto-20261213/native-debug.txt` (~2.5 KiB)
- Trace footer reports `queue_drops=0` and `file_cap_drops=0`; this capture is complete and did not hit the 64 MiB cap.
- First CSV event records `PLAYBACK_MODES` with decoder mode `0`, deinterlace mode `0`, Android API `34`. These correspond to the user's requested FFmpeg software video decoder + Automatic deinterlacing test. Do not infer hardware decoding from the generic debug-log label `HW STREAM`; the mode record is authoritative for the selected playback mode, while actual decoder path still needs event-level verification.
- MPEG-2 sequence headers repeatedly report `aspect_ratio_code=3`, which signals 16:9 under MPEG-2 aspect-ratio coding. The user perceived the displayed picture as 4:3. Preserve this as a mismatch between stream signalling and visual observation; do not assert the television's actual displayed aspect or assume a rendering fault without further evidence.
- Trace ends with cumulative `AudioTrack underruns=63`; initial audio writes report zero. This is a significant difference from the earlier KPRC 2.3 hardware-only + deinterlace-Off capture, which ended with zero underruns. The cumulative count alone does not establish when underruns occurred or whether they caused the repeated play→pause rhythm. Correlate each counter change with audio writes/decoded frames, video demux/decode/output cadence, and timestamps.
- User's observed result remains: prior stop/catch-up behavior disappeared, but a timed repeated play→pause→play→pause rhythm remained. Do not call this smooth playback or a fix.
- The debug log confirms AC-3 audio at 48 kHz stereo, MPEG-2 704×480 at 29.970 fps, interlaced sequence, top-field-first. Its generic `HW STREAM` label is not sufficient to establish the selected video decoder. The session-end debug summary says zero input packets/output frames, so prefer the complete CSV for actual event analysis.
- Next analysis: inspect full trace event distribution and timestamps, determine actual software decoder/deinterlacer activity, map AudioTrack underrun counter increments over the session, and compare them with audio decode/write cadence and video output timing. No settings changes or new capture requests until this analysis is complete.


## New direction: compare TabloView Smooth motion with TabloStream (2026-12-13, evening Central)

- User explicitly confirms antenna reception is **100% signal** while watching KPRC 2.3 in TabloView. Treat RF reception/antenna as ruled out for the current playback investigation unless new contrary evidence appears.
- User states other APKs can play the same content on the same ONN 4K box. Treat the ONN hardware as capable; investigate application pipeline/configuration differences rather than assuming a hardware limitation.
- User previously placed Amlogic vendor hardware deinterlacing on the back burner because toggling it produced no visible picture difference. Do not resume that path unless later evidence warrants it.
- The user forked TabloView for comparison. The relevant TabloView setting is **Smooth motion (60 fps)**:
  - OFF: `bwdif=mode=send_frame:deint=interlaced,fps=30000/1001` — one deinterlaced output frame per input frame, approximately 29.97 fps.
  - ON: `bwdif=mode=send_field:deint=interlaced,fps=60000/1001` — one output frame per field, approximately 59.94 fps.
- This is a concrete lead for the repeated “picture-book” / timed play-pause motion. The investigation should compare deinterlacing cadence, output frame timestamps, frame scheduling, and display presentation—not just decoder throughput.
- Next setup direction: add or configure a controlled **60-fps field-rate deinterlacing path** in TabloStream that is comparable to TabloView's `bwdif send_field` behavior, while preserving the current baseline and selectable decoder modes. Do not silently change the existing default or combine unrelated decoder/buffering/sync changes. First inspect the current Alpha pipeline and determine where a frame-rate doubling/filter stage can be inserted without breaking audio synchronization; instrument input field/frame cadence, generated output PTS, render scheduling, and audio clock relationship.
- Compare in a controlled sequence on KPRC 2.3: existing baseline, then 59.94-field/s deinterlacing path. Keep decoder choice constant between those two tests wherever technically possible. Record visual motion, audio sync, pause rhythm, CPU use, and dropped/late output frames.
- Do not infer that the 60-fps setting alone will fix the issue. The TabloView filter expression is a known comparison target; equivalent behavior in TabloStream still needs implementation and device-side verification.
- Public Android TV compatibility requirements also establish that TV implementations must decode MPEG-2 and deinterlace supported interlaced MPEG-2 streams for third-party apps. This reinforces that the task is to correctly use the device's supported playback path, not to blame reception. See Android 14 CDD MPEG-2 requirements: https://source.android.com/docs/compatibility/14/android-14-cdd.
- User requested that this handoff be saved to GitHub as a precaution. Preserve branch `alpha-alpha-mpeg2-inspection`; do not create or switch branches.


## BWDIF field-rate comparison implementation (2026-12-13, evening Central)

- Added optional deinterlacing mode **BWDIF (60 fps)** to the existing Alpha settings without changing the default or existing mode indexes:
  - Mode 0: Automatic, existing YADIF send_frame for interlaced frames.
  - Mode 1: Off.
  - Mode 2: YADIF send_frame for all frames.
  - Mode 3: Decoder output / no FFmpeg deinterlacing.
  - Mode 4: BWDIF `mode=send_field:parity=auto:deint=interlaced`, matching the essential TabloView Smooth motion (60 fps) filter behavior and producing approximately 59.94 output frames/s from 29.97 interlaced input.
- Native implementation commit: `efb7603111c67da2235033fe9f4d618ae0acfd19` — adds BWDIF filter selection and descriptive playback status/logging.
- UI implementation commit: `25616d12d58415ff02fb2a8f8c7bcccad8657e21` — adds the BWDIF option to Playback Settings.
- Both commits were made directly on `alpha-alpha-mpeg2-inspection`; no branch was created or switched.
- **Not yet built, installed, or runtime-tested.** Do not claim this works until user-side Gradle build and ONN verification.
- Important: BWDIF is in the FFmpeg software-decoder/filter path. For a valid comparison, set **Video decoder: FFmpeg software** (decoder mode 0) and **Deinterlacing: BWDIF (60 fps)**. If the hardware decoder is active, the FFmpeg filter graph is bypassed; the new code logs that BWDIF is unavailable on the hardware-decoder path. This is intentional so the user can compare FFmpeg BWDIF against the prior FFmpeg software + Automatic/YADIF test.
- Keep the comparison controlled: use KPRC 2.3, preserve the same software decoder mode, and compare the existing Automatic mode against BWDIF mode 4. Observe whether the repeating timed play→pause rhythm changes, motion cadence, audio sync, CPU load, and any AudioTrack underrun growth. The earlier software + Automatic run had 63 cumulative AudioTrack underruns; compare the new trace rather than assuming those caused the symptom.
- User is currently watching KPRC 2.3 in TabloView with confirmed 100% signal. Let that reference playback continue; do not ask for an immediate new capture or disrupt it. User should report how TabloView's current playback looks, including whether its Smooth motion (60 fps) setting is enabled, before drawing a direct comparison.
- Do not resume Amlogic vendor hardware-deinterlacing work yet; user previously reported no visible difference when toggling it.
