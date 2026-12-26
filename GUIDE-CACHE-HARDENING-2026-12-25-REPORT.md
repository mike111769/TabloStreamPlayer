# Guide Cache Hardening Engineering Report

**Date:** December 25, 2026
**Project:** mike111769/TabloStreamPlayer
**Worktree:** /home/mike/Git/TabloStreamPlayer-Alpha-GitSync
**Branch:** alpha-alpha-mpeg2-inspection
**Starting HEAD:** 29b9f5c0b0485e3ffdf6ce0fc6ebde2946d5eb9e
**Upstream state:** origin/alpha-alpha-mpeg2-inspection, 0 ahead and 0 behind

## Starting state and safeguards

The tracked worktree was unchanged at task start. Two existing untracked items were explicitly preserved: the FFmpeg config snapshot at alpha-experiments/ffmpegkit-armv7-neon-build/ffbuild/config.sh.pre-path-fix and the diagnostics directory at tmp/diagnostics/channel-comparison-20261213-193830. Neither was inspected, modified, staged, or committed.

The task followed the existing Cline workflow rules: inspect first, use Python for file writes, preserve user data, avoid clean/reset/cleanup, and record errors. No Gradle file, dependency, wrapper, SDK, or installation was changed. I did not run cache cleanup or direct cache edits; the normal wrapper build used its existing cache. No APK was installed on the ONN device.

The first execution log entries were created after the earliest read-only inspection. The output from those earlier commands was not captured in a persistent file and has not been reconstructed. The dated execution log records this limitation and preserves raw output for subsequent commands, including the initial compile failure, correction, regression harness, builds, and Git work.

## Existing cache architecture

Before hardening, MainActivity serialized OTA channels as JSON and stored the channel list, timestamp, profile ID, and server ID as separate SharedPreferences values. A cached guide was displayed before the startup refresh. A refresh fetched the OTA channel list, rejected an empty response, then saved the new data. The UI had paths to keep a loaded cache on refresh failure.

The existing retention policy refreshed after 24 hours and accepted cache data for up to seven days. These timings are retained. The Activity uses a single-thread worker, but callers could still queue repeated guide requests; there was no explicit in-flight guard.

## Problems found

- The stored cache had no schema marker. The prior loader treated missing identity fields as acceptable, so legacy cache entries could be shown under a different account.
- Account isolation compared profile and server IDs but not account identity.
- Malformed channel JSON returned an empty list without invalidating the persisted payload, causing the same corrupt data to be parsed again.
- A future timestamp produced a negative age and could be treated as current.
- The guide report claimed duplicate refresh prevention, but no guard existed.
- The handoff’s cache summary said behavior had been successfully verified on ONN and described offline fallback and account isolation as demonstrated. The contemporaneous report also listed those cache lifecycle cases as still requiring ONN testing. The handoff claim was therefore stronger than the recorded evidence.

## Changes implemented

The production cache logic is now in GuideCacheStore.kt, a pure Kotlin component with a narrow GuideCacheStorage interface. MainActivity supplies the Android SharedPreferences adapter; the JVM harness supplies an in-memory fake only at that boundary.

The store encodes the complete cache envelope as one length-prefixed string in one SharedPreferences key. It includes a magic signature, explicit schema version, timestamp, account fingerprint, channel count, and channel fields. Length-prefixing preserves delimiters, newlines, and Unicode in channel names. Writes use one synchronous SharedPreferences commit, so channel data and metadata cannot be split across multiple preference entries.

The account fingerprint is SHA-256 over normalized email, profile ID, and server ID. The raw email, account token, lighthouse token, and other credentials are not included in the cache envelope. A missing identity, mismatched fingerprint, malformed/truncated payload, empty or duplicate channel list, unsupported schema, timestamp in the future, or data older than seven days invalidates and clears the cache. The previous unversioned SharedPreferences keys are cleared when the new adapter encounters them; they are not migrated because they lack account identity.

A valid cache remains available immediately on startup. Data at least 24 hours old remains usable while a refresh is requested. A failed refresh does not write over that cache. A successful nonempty refresh replaces the prior envelope. An atomic refresh guard now spans the startup check, sign-in refresh, and manual guide load, rejecting duplicate active requests.

## Regression coverage

The project had no test source set or test framework dependency, and Gradle configuration changes were prohibited. A standalone Java JVM harness was added at app/src/test/java/com/tablostream/player/GuideCacheStoreHarness.java. It invokes the actual production Kotlin GuideCacheStore classes produced by the existing Gradle compile. It does not reimplement the policy.

The harness covers six groups:

1. Serialization and fresh cached-guide loading, including values with colons, newlines, and Unicode.
2. Missing, malformed, and truncated storage.
3. Unsupported schema, future timestamps, and retention expiry.
4. Account, profile, and server fingerprint isolation, plus incomplete session identity.
5. Stale-cache retention after a simulated failed refresh and replacement after refresh success.
6. Duplicate refresh guard behavior.

The harness compiles with the installed javac and runs with java against app/build/tmp/kotlin-classes/debug and the already-cached Kotlin standard library. No tool or dependency was installed. The final result was exit code 0 and “PASS: 6 JVM guide-cache integration groups against production Kotlin.” The task log contains the exact javac/java commands and output.

This JVM run tests the real Kotlin serializer, parser, identity and freshness policy, and refresh guard. It does not execute MainActivity or Android SharedPreferences. The Android adapter was source-reviewed and compiled by Gradle.

## Build and artifact

The final normal debug build command was ./gradlew assembleDebug. It completed successfully. No clean task was run.

APK: app/build/outputs/apk/debug/app-debug.apk
Size: 78,444,706 bytes

The build emitted the existing warning that the app provides only 32-bit armeabi-v7a native libraries. Kotlin also reported the existing deprecated onBackPressed override. No configuration change was made to address either warning.

## Verification boundaries and remaining work

Verified by source review: immediate cached list display before refresh, 24-hour refresh threshold, seven-day usable retention, refresh failure path retaining a valid cache, one-key synchronous preference writes, legacy-cache invalidation, and no cache persistence of tokens.

Verified by JVM harness: production serialization round-trip, missing/corrupt/incompatible/future/expired handling, fingerprint isolation, stale behavior, successful replacement, and duplicate guard state transitions.

Verified by build: Kotlin integration and Android debug APK compilation/package.

Not verified on ONN: cold launch with cached data, offline display, successful background refresh, failed refresh with the Android adapter, actual SharedPreferences durability under interruption, and cross-account behavior on-device. No APK was installed. Those remain user-side hardware checks.
