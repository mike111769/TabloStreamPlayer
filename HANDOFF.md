# Playback Pause Investigation (2)

**Updated:** 2026-12-13 (Central Time)  
**Repository:** `mike111769/TabloStreamPlayer`  
**Active branch:** `alpha-alpha-mpeg2-inspection`  
**Branch HEAD before this handoff update:** `5ced0d76d16ce1b3a44f1c954c366a9c95ef4959`  
**Latest implementation commit before this handoff update:** `5ced0d7` — Measure release duration for timestamp-less codec output

## Purpose and current state

**Confirmed investigation objective:** FOX 26.1 performs substantially better than the other three test channels. Determine why the channel-dependent performance differs. Do not treat the previously recorded “10–15 seconds” pause interval as a current, verified symptom; it was inherited from an older handoff without fresh confirmation and is not a diagnostic premise.

**The first version of the real-time event logger is now implemented and committed on this branch. It has NOT yet been built or tested on the ONN box.** The next step is local synchronization/build/package verification, then a controlled FOX test followed by equivalent captures from the other three test channels.

## Working rules and project identity

- Continue on `alpha-alpha-mpeg2-inspection`. Do not create or switch branches without explicit permission.
- Keep these apps distinct: TabloView Player, TabloView Player Alpha, TabloStream Player Alpha, and TabloStream Player Alpha Alpha.
- Main Alpha Alpha package: `com.tablostream.player.alpha`. Verify applicationId/package before installing any APK.
- ONN ADB target: `adb -s 192.168.0.137:5555`.
- Ubuntu clone: `~/Downloads/TabloStreamPlayer-Alpha-GitSync`.
- Gradle wrapper: `~/.local/share/tablo-gradle-wrapper/gradlew assembleDebug`.
- User runs commands locally; assistant cannot directly change the local clone. Group related terminal commands into one block and start with `clear` when providing routine commands.
- Avoid `exit`, `exit 1`, and `|| exit` in commands.
- Avoid unnecessary log uploads; user prefers roughly two uploads per 24 hours. Prefer retaining multiple per-channel trace files locally and collecting them together.
- Do not request a new playback capture until the instrumentation build is ready.
- Handoff cadence: update `HANDOFF.md` every **4 user messages** (not assistant turns). The user explicitly requested the naming format `<TOPIC> (x)`. Current topic/sequence is **Playback Pause Investigation (2)**. This handoff resets the user-message count; update again after the next 4 user messages.

## Current Git state

- Active branch: `alpha-alpha-mpeg2-inspection`
- Previous HEAD: `531030ed2f56642c1878f23d184924b853c904cf`
- Previous short SHA: `531030e`
- Previous commit message: `Retain timestamped traces for channel comparisons`
- This handoff update should be committed to the same branch; do not create or switch branches.

## Recent diagnostic and instrumentation commits

The branch contains prior MPEG-2, decoder, timing, audio clock, AudioTrack, and live-program/commercial diagnostics. The event-logger implementation commits added after the previous handoff are:

- `72a2da5` Add asynchronous real-time playback event trace
- `0baeb61` Refine event trace and record decoder starvation windows
- `f9c2375` Fix event trace CSV line endings
- `c9eed9d` Expose native trace events to audio output
- `cddf116` Add native trace event bridge
- `a11e310` Trace AudioTrack writes and clock state
- `d687ecd` Add per-channel stream metadata and trace safety
- `ac7afc7` Add local wall-clock zone and surface/audio anchors
- `8c7fe09` Trace AudioTrack initialization and underruns
- `225d545` Keep periodic audio snapshots off synchronous debug I/O
- `4b342bd` Trace MPEG-2 headers and decoder format changes
- `531030e` Retain timestamped traces for channel comparisons
- `892bbc7` Improve trace ordering and per-packet timing
- `253f3eb` Trace MediaCodec creation and configuration outcomes
- `5ced0d7` Measure release duration for timestamp-less codec output

Earlier relevant commits:
- `9d3497c` Add MPEG-2 elementary stream inspection diagnostics
- `e1619ce` Report MPEG-2 headers independently for each channel
- `291f617` Sync hardware video presentation to AudioTrack clock
- `33cd663` Add four-channel AudioTrack master clock test logs
- `e21c3d3` Add FOX 26.1 actual program playback diagnostics
- `5c7dfaf` Add AudioTrack buffer and timestamp diagnostics
- `ba054c8` Measure audio clock age and AudioTrack buffer timing
- `d7e729e` Add live program and commercial playback diagnostics
- `2f72fe4` Add project handoff for playback pause investigation

## Target hardware decoder context

The ONN 4K box's intended MPEG-2 hardware component is **`c2.amlogic.mpeg2.decoder`**.

- The code explicitly attempts `AMediaCodec_createCodecByName("c2.amlogic.mpeg2.decoder")`.
- If that fails, it falls back to `AMediaCodec_createDecoderByType("video/mpeg2")`.
- The trace records the selected path/component in `CODEC_ACTIVE`; verify that the explicit Amlogic component is active in the actual capture.
- Do not change codec selection, decoder configuration, buffering, or playback timing during this diagnostic phase.

## Current playback behavior

User's latest observation (2026-12-13):
- Obvious stuttering has stopped.
- Do not assume a particular pause interval or symptom frequency. The current goal is to explain FOX's better performance relative to the other three test channels.
- On FOX 26.1 it is barely noticeable, but still present.
- FOX is noticeably smoother than the other three test channels.
- Do not assume why FOX is better. The logger now captures the stream format, MPEG-2 picture structure, packet timing, decoder output cadence, audio behavior, and render callbacks needed for a controlled comparison.

## Existing FOX 26.1 capture and provisional findings

Existing uploaded capture:
`tmp/diagnostics/native-debug-program-commercial-20261213.txt`

- Channel: FOX 26.1 KRIVDT1.
- Stream: MPEG-2, 1280×720, 59.94 fps, progressive.
- User clarified commercials played almost fine around **6:08–6:09 p.m. Central Time**, then the football game returned. The end of the log is after commercials, during the football portion. Work backward from the end when comparing football and commercial behavior.
- The old log has monotonic timestamps but no direct wall-clock time-of-day markers. Do not claim an exact mapping between the commercial wall-clock interval and log elapsed time.
- Input packets: 32,175; output frames: 32,169.
- Output PTS deltas average about 16.68 ms; no output PTS gaps over 100 ms.
- Final HW summary: 971 late frames, 630 very late (>20 ms), 0 PTS gaps >100 ms, 0 backward output PTS, 0 reanchors, 0 missing PTS.
- Packet gaps >100 ms: 535 total; packet-gap rates do not show a comparable dramatic increase in the final segment.
- AudioTrack underrun count reached 14.
- Late/very-late frame rates rose in the final ~30–60 seconds while output timestamp cadence remained regular.

These cumulative measurements do not establish the exact cause. Do not overstate causal conclusions.

## New real-time event logger — implemented, pending ONN build/test

### Output files and real-world timing

- Each playback session writes a separate file under:
  `/data/user/0/com.tablostream.player.alpha/files/diagnostics/`
- Filename pattern:
  `native-trace-YYYYMMDD-HHMMSS-mmm-<channel>.csv`
- The newest **four** trace files are retained for cross-channel comparison.
- Each file is capped at **32 MiB**. The in-memory event queue is bounded at **8,192 records**.
- A dedicated writer thread performs file I/O. Playback and callback threads only timestamp and enqueue fixed-size events.
- Each record contains an event sequence number, elapsed milliseconds, monotonic nanoseconds, local wall-clock timestamp including UTC offset, wall-clock epoch nanoseconds, event type, media PTS, numeric event fields, and detail text. Sequence numbers and timestamps are assigned while holding the queue lock so record order matches enqueue order across callback threads.
- Queue-overflow and file-cap drops are written in the final trace footer.
- The existing cumulative `HW SUMMARY` and `TIMING SUMMARY` remain.
- The old 250-ms synchronous `AUDIO TRACK` file write was removed; the equivalent state is now recorded by the asynchronous `AUDIO_STATE` trace event.

### Event categories

- Session start/end, channel, trace path, playback modes, and ANativeWindow target dimensions/format.
- Video/audio stream configuration, including codec, dimensions, frame rate, field order, bitrate, sample rate, channels, and time base.
- Initial MPEG-2 bitstream headers: progressive-sequence and picture-structure flags, top-field-first, repeat-first-field, progressive-frame, and effective frame rate.
- Every demux packet's stream index, PTS/DTS, flags, duration, size, read duration, and monotonic arrival time; video input queue events additionally include inter-packet gap, keyframe flag, MediaCodec input-buffer wait, and queue duration.
- Audio demux packet timing, decoded audio-frame timing, AudioTrack creation/play, each AudioTrack write result and duration, queue depth, playback head, timestamps, and explicit underrun-count increases.
- MediaCodec create/configure/start outcomes and durations; output-buffer availability, output-empty intervals, output PTS, output index/size, release-to-surface target timestamp, release-call duration (including timestamp-less output), lateness, and A/V clock relationship.
- Individual MediaCodec `onFrameRendered` callback events with media PTS, callback-provided system timestamp, callback arrival timestamp, and delay.
- The frame-rendered callback is evidence of the codec's render callback, **not proof of physical panel scanout**.

### Diagnostic-only constraints

- No intended change to playback timing, decoder configuration, buffer sizes, or synchronization policy.
- The event trace uses a bounded queue and a dedicated writer thread; it does not perform file I/O in the MediaCodec rendered-frame callback or AudioTrack write path.
- Existing low-frequency cumulative diagnostics remain available.

## Exact next actions

1. Synchronize the local Ubuntu clone with the latest `alpha-alpha-mpeg2-inspection` branch.
2. Build with the established Gradle wrapper.
3. Verify the generated APK applicationId is exactly `com.tablostream.player.alpha` before installing. Do not overwrite TabloView Player or TabloView Player Alpha.
4. Install on ONN using the explicit ADB target.
5. Play FOX 26.1 and confirm that a timestamped `native-trace-*.csv` file is created and contains `SESSION_START`, `CODEC_ACTIVE`, per-packet demux events, codec events, audio events, and a `TRACE_END` footer with drop counts.
6. Capture the other three test channels with the same player settings and similar durations. The last four trace files are retained so the channel comparison can be done together.
7. Compare, in order: MPEG-2 format/picture structure; bitrate and packet/read gaps; input-buffer waits; MediaCodec output cadence and empty intervals; release scheduling and rendered callback intervals; AudioTrack writes, queue depth, and underruns; A/V clock relationship.
8. Determine the first subsystem where the other channels diverge from FOX. Do not assume a cause before comparing traces.

## Exact stopping point

The original event logger is committed through `531030e`; subsequent trace improvements are committed through `5ced0d7` on the existing branch. Recent additions improve cross-thread event ordering, per-packet demux timing, MediaCodec creation/configuration/start outcome visibility, and output-buffer release duration. Source changes are present in:
- `app/src/main/cpp/native_ffmpeg.cpp`
- `app/src/main/java/com/tablostream/player/NativeFfmpeg.kt`
- `app/src/main/java/com/tablostream/player/NativeAudioOutput.kt`

**No Android build or ONN runtime validation has been performed after the latest trace improvements.** No GitHub Actions workflow is configured for these commits, and the assistant cannot run a build on the user's Ubuntu machine. The next action is local sync/build/package verification. Do not request a new playback capture until the build succeeds and the trace file is confirmed.
