# TabloStream Player — Project Handoff

Updated: 2026-12-13  
Repository: `mike111769/TabloStreamPlayer`  
Active branch: `alpha-hwdecode-experiment`  
Branch HEAD at handoff creation: `33cd6632925af6516fe6ee3ea990e8e311c59c6c` — **Add four-channel AudioTrack master clock test logs**  
Local checkout used by the user: `~/Downloads/TabloStreamPlayer-Alpha-GitSync`

## Timeline and confirmed state

### 1. Hardware MPEG-2 decoder investigation
- The ONN 4K test device is reached with `adb -s 192.168.0.137:5555`.
- Installed Alpha package: `com.tablostream.player.alpha`.
- Branch: `alpha-hwdecode-experiment`.
- Build at commit `b26c3e8d8d0a0f677576472226fbf77e88a9f9db` (“Fix MediaCodec output dequeue status type”) completed successfully.
- Initial hardware-decoder runtime test showed `output_frames=0` and fell back to FFmpeg. This was a diagnostic result, not proof of a player crash.
- A prior “app crash” report was corrected: the terminal had closed; a player force-close was not confirmed.

### 2. Agreed live test and logging requirement
- Test channel: the same high-motion downhill-skiing program.
- Initial configuration agreed for that test: **Hardware preferred / software fallback**, **Deinterlacing OFF**.
- The short initial viewing check was 30–60 seconds, assessing picture, audio, freezes, and playback behavior.
- **Important user clarification:** the requested live log was to remain running until the program transitioned to commercials. The purpose was to capture both the program and commercial portions in one continuous log and compare their behavior/diagnostics. Do not stop after only 30–60 seconds if commercials have not yet started.
- Do not claim this program-to-commercial capture has been completed unless a resulting log is actually retrieved and inspected.

### 3. Later change in investigation priority
- Channels discussed/tested: 2.1, 2.3, 11.1, and 26.1; 26.1 was reported to play best.
- The visible problem was described as a “picture-book” / slideshow-like motion effect.
- User later put hardware interlacing/deinterlacing work on the back burner and shifted attention to TabloView/FFmpeg playback settings and smooth-motion behavior.
- Relevant TabloView fork behavior documented in the conversation:
  - Smooth motion OFF: `bwdif=mode=send_frame:deint=interlaced,fps=30000/1001`
  - Smooth motion ON: `bwdif=mode=send_field:deint=interlaced,fps=60000/1001`
  - Smooth motion defaults OFF; it may fall back if live playback cannot keep up.
- Next analysis in that line of work was to compare exact FFmpeg arguments, decoder timestamps, and display presentation rather than assume hardware deinterlacing was the active fix.

### 4. Git history / AudioTrack diagnostics
- The branch later advanced through AudioTrack master-clock and playback diagnostics. Its remote HEAD at handoff creation is `33cd663`.
- Do not confuse this current branch HEAD with the earlier `b26c3e8` build checkpoint.
- Do not confuse this branch with the separate Alpha 2 package/build identity or the separate Alpha Alpha diagnostic branch.

## Current stopping point / next action

The user's correction is that the live-log plan explicitly included **letting the downhill-skiing program run through the start of commercials and capturing that transition in the same log**. The program-vs-commercial comparison is the reason for the longer capture.

Before proposing another test, check the latest user direction: hardware interlacing was subsequently back-burnered in favor of the picture-book motion problem and TabloView/FFmpeg settings. Do not automatically restart the old hardware-decoder test if the user is continuing the later FFmpeg-settings investigation.

No new playback run, log retrieval, APK install, or device-side operation is recorded as completed by this handoff.

## Working rules
- Treat Git as the project source of truth and keep handoffs in the repository.
- Make focused, sequential commits; do not overwrite remote history or force-push as a shortcut.
- Preserve separate app identities. Verify the APK applicationId before installing/updating.
- Use explicit ADB target: `adb -s 192.168.0.137:5555`.
- Group related terminal commands into one block where practical; begin with `clear`.
- Do not ask the user to repeat completed tests or retrieve a log that is already available.
- Clearly distinguish verified results from plans, hypotheses, and uncompleted tests.
