# Playback Pause Investigation (1)

**Updated:** 2026-12-13 (Central Time)  
**Repository:** `mike111769/TabloStreamPlayer`  
**Active branch:** `alpha-alpha-mpeg2-inspection`  
**Branch HEAD before this handoff update:** `2f72fe462fb8233e4e0fa6da9f059e7c2278166f`  
**Most recent commit before this update:** `2f72fe4` — Add project handoff for playback pause investigation

## Purpose and current state

The current Alpha Alpha playback symptom is a brief hesitation/pause approximately every **10–15 seconds**. Obvious stuttering has stopped; on FOX 26.1 the remaining pause is subtle but still noticeable.

**Important status:** This handoff update documents the work and next steps. The new event-level / real-time diagnostic instrumentation has **not yet been implemented or committed**. The current branch still contains the existing cumulative diagnostics only.

## Working rules and project identity

- Continue on `alpha-alpha-mpeg2-inspection`. Do not create or switch branches without explicit permission.
- Keep these apps distinct: TabloView Player, TabloView Player Alpha, TabloStream Player Alpha, and TabloStream Player Alpha Alpha.
- Main Alpha Alpha package: `com.tablostream.player.alpha`. Verify applicationId/package before installing any APK.
- ONN ADB target: `adb -s 192.168.0.137:5555`.
- Ubuntu clone: `~/Downloads/TabloStreamPlayer-Alpha-GitSync`.
- Gradle wrapper: `~/.local/share/tablo-gradle-wrapper/gradlew assembleDebug`.
- User runs commands locally; assistant cannot directly change the local clone. Group related terminal commands into one block and start with `clear` when providing routine commands.
- Avoid `exit`, `exit 1`, and `|| exit` in commands.
- Avoid unnecessary log uploads; user prefers roughly two uploads per 24 hours.
- Do not ask for another playback capture until the new instrumentation build is ready and the current uploaded log has been analyzed.
- Handoff cadence: update `HANDOFF.md` every **10 user messages**. The user explicitly requested the naming format `<TOPIC> (x)`. Current topic/sequence is **Playback Pause Investigation (1)**. Count subsequent user messages from this handoff and update at the next tenth user message.

## Current Git state

- Active branch: `alpha-alpha-mpeg2-inspection`
- Previous HEAD: `2f72fe462fb8233e4e0fa6da9f059e7c2278166f`
- Previous short SHA: `2f72fe4`
- Previous commit message: `Add project handoff for playback pause investigation`
- This update should be committed to the same branch; do not create or switch branches.

## Recent diagnostic work already present

The branch contains prior MPEG-2, decoder, timing, audio clock, AudioTrack, and live-program/commercial diagnostics. Recent commit chain includes:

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
- `2f72fe4` Add project handoff for playback pause investigation

Existing uploaded capture:
`tmp/diagnostics/native-debug-program-commercial-20261213.txt`

## Existing capture: context and findings

- Channel: FOX 26.1 KRIVDT1.
- Stream: MPEG-2, 1280×720, 59.94 fps, progressive.
- User clarified that commercials played almost fine around **6:08–6:09 p.m. Central Time**, then the football game returned. The end of the log is after commercials, during the football portion. Work backward from the end when comparing football and commercial behavior.
- Log timestamps are monotonic, not wall-clock time-of-day. There is no exact anchor mapping the commercial wall-clock interval to log elapsed time. Do not claim an exact correlation.
- Input packets: 32,175; output frames: 32,169.
- Output PTS deltas average about 16.68 ms; no output PTS gaps over 100 ms.
- Final HW summary: 971 late frames, 630 very late (>20 ms), 0 PTS gaps >100 ms, 0 backward output PTS, 0 reanchors, 0 missing PTS.
- Packet gaps >100 ms: 535 total; packet-gap rates do not show a comparable dramatic increase in the final segment.
- Release-call delta average about 16.69 ms, maximum 259.72 ms.
- AudioTrack underruns reach 14; several occur late in the capture.
- Late/very-late frame rates rise in the final ~30–60 seconds, while output timestamp cadence remains regular.

These are cumulative measurements. They do not identify the exact moment-by-moment cause of the pause. Do not treat the existing late counters as proof of physical display presentation timing. The cause could still be input delivery, MediaCodec output, Surface scheduling, AudioTrack starvation, or A/V synchronization.

## Target hardware decoder context (important to the live investigation)

The ONN 4K box exposes the Amlogic MPEG-2 hardware decoder as **`c2.amlogic.mpeg2.decoder`**. This is a key part of the active real-time investigation, not merely historical background.

- Preserve the exact codec component name in diagnostic planning and event logs.
- During source inspection and runtime diagnostics, verify which MediaCodec component is actually selected and configured; do not assume the requested codec name guarantees that the platform instantiated it.
- Record the selected codec name and relevant MediaFormat/configuration details at decoder initialization.
- Correlate input queue/dequeue activity, output-buffer availability, output PTS, release-to-Surface calls, and rendered-frame callbacks while this component is active.
- The goal is to distinguish upstream packet/input starvation from delays or stalls in the Amlogic decoder, output release/presentation scheduling, and downstream audio/video synchronization.
- Keep the current diagnostic-only constraint: do not change codec selection, decoder configuration, buffering, or playback timing while instrumenting.

## Next engineering task: implement event-level real-time diagnostics

First inspect the actual source and existing logging architecture behind:
- `HW SUMMARY` and `TIMING SUMMARY`
- `onHardwareFrameRendered()`
- MediaCodec dequeue/output/release operations
- Surface frame callbacks
- AudioTrack writes, timestamps, playback-head position, and underrun tracking
- Input packet reads and queue waits

Then add a low-overhead event trace, retaining the existing cumulative summaries.

### Required event data

1. **Session time anchors:** wall-clock session start plus monotonic start timestamp. Use monotonic time for intervals and event ordering.
2. **MediaCodec:** output availability/dequeue, output PTS, buffer/index, release-to-surface call and timing, and render flags.
3. **Rendered-frame callbacks:** each `onHardwareFrameRendered()` event with frame PTS and system/render timestamp.
4. **Surface callbacks:** each callback arrival and interval. A callback is not proof of physical panel scanout.
5. **AudioTrack:** write result and duration, queued frames, playback-head position/timestamp, clock age, and individual underrun events.
6. **Input and queues:** packet read/arrival timing, long gaps, queue wait/starvation, and bursts.
7. **A/V relationship:** audio clock compared with video PTS/target timing at relevant events.
8. **Trace integrity:** monotonically increasing event sequence number and a dropped-event count.

### Implementation constraints

- Diagnostic-only change: do not alter playback timing, decoder configuration, buffering policy, or synchronization behavior.
- Do not perform synchronous file I/O from decoder, audio, or Surface callbacks.
- Use a bounded in-memory event queue and a dedicated writer thread; count dropped events if the queue fills.
- Keep logs bounded and minimize runtime overhead.
- Inspect source before editing; do not guess at method behavior or counter semantics.

## Build and test plan

1. Implement the event trace on this existing branch.
2. Build with the established Gradle wrapper.
3. Verify the APK applicationId is exactly `com.tablestream.player.alpha` before installing, to avoid overwriting either TabloView app or another TabloStream identity.
4. Install/test on ONN using the explicit ADB target.
5. Reproduce the subtle 10–15-second pause on FOX 26.1.
6. Only after the instrumentation build is ready, ask for one targeted diagnostic capture.
7. Analyze the event sequence around a pause to establish which subsystem stalls first.

## Exact stopping point

The previous commit `2f72fe4` added/updated the handoff documentation only. No real-time event logger has been added yet. The immediate next action is **source inspection**, followed by implementation of the bounded asynchronous event trace. Do not ask the user to capture another log before that work is complete.
