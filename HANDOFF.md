# TabloStream Player — Project Handoff

**Updated:** 2026-12-13 (Central Time)  
**Repository:** `mike111769/TabloStreamPlayer`  
**Active branch:** `alpha-alpha-mpeg2-inspection`  
**Branch HEAD before this handoff:** `d7e729e706f56836da7043c191ecb819cf4ae25e`  
**Last completed diagnostic commit:** `d7e729e` — Add live program and commercial playback diagnostics

## Working rules
- Continue on `alpha-alpha-mpeg2-inspection`. Do not create or switch branches without explicit permission.
- Keep TabloView Player, TabloView Player Alpha, TabloStream Player Alpha, and TabloStream Player Alpha Alpha distinct.
- Main Alpha Alpha package: `com.tablostream.player.alpha`. Verify package/applicationId before installing any APK.
- ONN ADB target: `adb -s 192.168.0.137:5555`.
- Ubuntu clone: `~/Downloads/TabloStreamPlayer-Alpha-GitSync`.
- Gradle wrapper: `~/.local/share/tablo-gradle-wrapper/gradlew assembleDebug`.
- User runs commands locally; assistant cannot directly change the local clone. Group related terminal commands into one block and start with `clear` when providing routine commands.
- Avoid `exit`, `exit 1`, and `|| exit` in commands.
- Do not request another playback capture until the current uploaded log has been fully analyzed.
- Handoff cadence: update this file every 10 conversational turns unless user changes the interval.

## Recent completed work and commit history
The current diagnostic branch includes the following work, in chronological order:
- `9d3497c` Add MPEG-2 elementary stream inspection diagnostics
- `e1619ce` Report MPEG-2 headers independently for each channel
- `291f617` Sync hardware video presentation to AudioTrack clock
- `33cd663` Add four-channel AudioTrack master clock test logs
- `fabde52` Add Alpha Alpha playback diagnostics and test notes
- `78ff9ba` Correct Alpha Alpha ONN diagnostic capture
- `e21c3d3` Add FOX 26.1 actual program playback diagnostics
- `5c7dfaf` Add AudioTrack buffer and timestamp diagnostics
- `ba054c8` Measure audio clock age and AudioTrack buffer timing
- `d7e729e` Add live program and commercial playback diagnostics

The most recent log was successfully uploaded and confirmed in GitHub:
`tmp/diagnostics/native-debug-program-commercial-20261213.txt`

## Current playback behavior
User's latest observation (2026-12-13):
- The player no longer has obvious continuous stuttering.
- The remaining symptom is a brief playback pause/hesitation roughly every **10–15 seconds**.
- On FOX 26.1 it is barely noticeable, but still present.
- Do not describe the current symptom as ordinary stuttering. Investigate a periodic pause/brief freeze.

## Existing diagnostic capture and findings
Log: `tmp/diagnostics/native-debug-program-commercial-20261213.txt`  
Channel: FOX 26.1 KRIVDT1  
Stream: MPEG-2, 1280x720, 59.94 fps, progressive.

The user clarified that commercials played almost fine around **6:08–6:09 p.m. Central Time**, then the football game returned; the end of the log is after commercials, during the football portion. Work backward from the end when comparing the football segment. The log has monotonic timestamps but no direct wall-clock time-of-day markers, so do not claim an exact mapping between the commercial wall-clock interval and log elapsed time.

Important aggregate observations:
- Input packets: 32,175; output frames: 32,169.
- Output PTS deltas are regular at about 16.68 ms; no output PTS gaps over 100 ms.
- Final HW summary: 971 late frames, 630 very late (>20 ms), 0 PTS gaps >100 ms, 0 backward output PTS, 0 reanchors, 0 missing PTS.
- Packet gaps >100 ms: 535 total; packet-gap rate does not show a comparable dramatic spike in the final segment.
- Release-call delta average about 16.69 ms, maximum 259.72 ms.
- AudioTrack underrun count reaches 14. Underruns cluster increasingly toward the latter part of the capture, with the final one around 8:49 elapsed audio time.
- Late/very-late frame rates rise in the final ~30–60 seconds, while output timestamp cadence remains regular.

Interpretation remains provisional. These cumulative metrics do not establish whether the actual pause originates in input delivery, MediaCodec output, Surface presentation, audio starvation, or synchronization logic. Do not overstate causal conclusions.

## Immediate next engineering task: event-level real-time diagnostics
Add event-level trace records while retaining existing cumulative summaries. The purpose is to catch the brief 10–15-second pause and establish which subsystem stalls first.

Required trace categories:
1. **Wall-clock and monotonic anchors:** session start wall-clock timestamp plus monotonic timestamp; use monotonic time for interval calculations.
2. **MediaCodec output:** output buffer/index availability, PTS, dequeue/queue timing, release-to-surface call timing, and relevant render flags.
3. **Frame-rendered callback:** log each callback's media PTS and system/render timestamp. Existing `onHardwareFrameRendered()` hook currently contributes to cumulative counters; inspect and extend it.
4. **Surface callbacks:** individual callback arrival times and inter-callback intervals. Do not treat callbacks as proof of physical panel scanout.
5. **AudioTrack:** writes/results, queued frames, playback-head position, timestamp/clock age, and each underrun as an event.
6. **Input/queues:** packet arrival/read gaps, queue wait/starvation, and burst behavior.
7. **Synchronization:** audio clock versus video PTS/target-time relationship at relevant events.

Implementation constraints:
- Keep playback behavior, decoder configuration, buffering, and timing policy unchanged during this diagnostic-only step.
- Avoid synchronous file I/O in decoder/audio/surface callbacks. Use a bounded in-memory event queue and a dedicated writer thread, with explicit dropped-event accounting if the queue fills.
- Include event sequence numbers and both monotonic and wall-clock anchors so a short pause can be correlated with real viewing time.
- Keep logs bounded and practical; avoid excessive logging overhead.
- Inspect existing source and logging architecture before editing. Do not assume the current `late` counters directly measure physical display presentation.

## Current next action
Inspect the implementation behind `HW SUMMARY`, `TIMING SUMMARY`, `onHardwareFrameRendered()`, AudioTrack logging, and Surface callbacks. Design and implement the lowest-overhead event trace on this same branch, then build and test on the ONN box. The first diagnostic capture should focus on reproducing the barely noticeable 10–15-second pause on FOX 26.1; only request that capture after the instrumentation build is ready.
