# Media3 ONN Playback Test Report — 2026-12-29

**Repository / branch:** mike111769/TabloStreamPlayer, dev/media3-playback-baseline  
**Worktree:** /home/mike/Git/TabloStreamPlayer-Media3-Dev  
**Starting HEAD:** 7737769e89b4839acbd48df1a8b946609d7c6eda  
**App package:** com.tablostream.player.alpha.mediadev  
**Device:** ONN 4K Streaming Box, Android 14/API 34, target adb serial 192.168.0.137:5555  
**Raw app log:** ONN-MEDIA3-PLAYBACK-DIAGNOSTICS-2026-12-29.log (335 lines, 39,080 bytes)

## Source and sanitization

Captured the app-private diagnostic file with:

    adb -s 192.168.0.137:5555 exec-out run-as com.tablostream.player.alpha.mediadev cat files/diagnostics/diagnostics.log

Before saving this artifact, redacted all URL strings and values matching credential, authorization, password, and token field names. The remaining tokenPresent flags are booleans; no token values or authorization-header values are present. A filtered Media3/MediaCodec logcat query returned zero lines and is not included.

## Results

Frame-rate values below are the previously recorded OTA source formats in ONN-MEDIA3-CAPABILITY-INVESTIGATION.md. The Media3 playback logger did not capture input-format frameRate, so these are context, not a frame-rate measurement from this run.

| Test | Source format context | Media3 decoder | Media3-reported video size | Pixel aspect ratio | Playback result |
|---|---|---|---|---:|---|
| FOX 26.1 / KRIVDT1 | 720p, approximately 59.94 fps, progressive (prior source observation) | c2.amlogic.mpeg2.decoder; initialization 76 ms | 1280×720 | 1.0 | BUFFERING → READY; first frame rendered; isPlaying=true. One sustained snapshot about 14 s later remained READY/isPlaying with 0 dropped frames. |
| KPRC 2.1 / KPRCDT1 | 1080i, approximately 29.97 fps, interlaced (prior source observation) | c2.amlogic.mpeg2.decoder; initialization 71 ms | 1920×1080 | 1.0 | BUFFERING → READY; first frame rendered; isPlaying=true. Short run; no dropped-frame callback was logged before release. |
| KPRC 2.3 / KPRCDT3 | 480i, approximately 29.97 fps, interlaced (prior source observation) | c2.amlogic.mpeg2.decoder; initialization 77 ms | 704×480 | 1.2121212 | BUFFERING → READY; first frame rendered; isPlaying=true. The logger reported 739 dropped video frames during roughly 24 s after first render; a snapshot at about 14 s showed 450 dropped. Playback was not smooth by the decoder's dropped-frame metric. |

No MEDIA3 PLAYBACK_ERROR entry appears in the captured 335-line log. The log has no audio-renderer, audio-underrun, audible-output, or A/V-sync observations. Player isPlaying=true and a rendered video frame do not establish that audio was audible or synchronized.

## Interpretation and limits

All three tested formats initialized the same Amlogic MPEG-2 decoder and reached Media3 READY with a first rendered frame. The 720p and 1080i tests establish short-run stream startup only; the 1080i sample is brief and has no sustained snapshot. The 480i run did start and render but accumulated a high dropped-frame count. This log cannot verify frame rate as reported by Media3 or A/V synchronization. No pause, seek, rewind, fast-forward, or simultaneous-stream testing was performed.

The exact per-event evidence is in the adjacent raw log. The project investigation document contains the prior OTA format observations; do not treat them as measurements emitted by Media3 in this run.
