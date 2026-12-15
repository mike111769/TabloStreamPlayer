# Repository Sync & Maintenance Summary - December 15, 2026

## Purpose

Record the repository synchronization work performed on December 15, 2026, including the local/GitHub comparisons, diagnostic reports, and items deliberately left untouched. This is a status and maintenance record, not a claim that every local working tree was clean.

## Executive summary

- The TabloStreamPlayer `alpha-alpha-mpeg2-inspection` branch was confirmed identical to its GitHub counterpart at the time of the audit.
- The FFmpegKit-ONN `main` branch was synchronized with GitHub, and the full local/GitHub review was uploaded as `REVIEW-GITHUB-LOCAL-SYNC-20261215.txt` in commit `c18244b`.
- The TabloSignalToolbox `main` branch was reported clean and synchronized at commit `6d792503000bcf2283a66c33ddfd6651d4e6f8a9`.
- Gradle files/configuration were treated as protected and excluded from synchronization changes. No Gradle edits were made as part of this audit.
- No new branches were created and no branch switching was performed during the Alpha Alpha comparison.

## 1. TabloStreamPlayer - Alpha Alpha

**Repository:** `mike111769/TabloStreamPlayer`  
**Local repository:** `/home/mike/Downloads/TabloStreamPlayer-GitSync`  
**Branch checked:** `alpha-alpha-mpeg2-inspection`

Alpha Alpha is the separate development line for the ONN box's Amlogic hardware-decoding investigation. It is intentionally distinct from the original Alpha/main development line.

### Verification results

- `git fetch origin --prune` completed successfully (exit code `0`).
- Local branch tip: `078022123040e6671f2ca541ca197a98d9db1af9`.
- GitHub branch tip: `078022123040e6671f2ca541ca197a98d9db1af9`.
- Local commits ahead: `0`.
- GitHub commits ahead: `0`.
- Committed file differences reported: none (including the separately displayed Gradle-difference section).
- Local working-tree changes reported: none.

The checked-out branch in the parent local repository was `main` during this inspection. The comparison used the local `alpha-alpha-mpeg2-inspection` branch reference directly against `origin/alpha-alpha-mpeg2-inspection`; it did not switch branches.

**Result at audit time:** Alpha Alpha's local branch reference and GitHub branch were identical at `0780221`.

## 2. FFmpegKit-ONN

**Repository:** `mike111769/FFmpegKit-ONN`  
**Local repository:** `/home/mike/Downloads/TabloSignalToolbox/build/ffmpegkit-maintained`  
**Branch checked:** `main`

### Synchronization and report upload

- The local `main` branch was compared with `origin/main`; the audit showed `0` commits ahead and `0` commits behind before the review-report commit.
- The detailed text review was added to the repository as `REVIEW-GITHUB-LOCAL-SYNC-20261215.txt`.
- The report upload was pushed in commit `c18244b` (`Add full local and GitHub sync review`).
- The resulting branch status was reported as `main...origin/main` at `c18244b`.
- The `upstream` remote was configured fetch-only by setting its push URL to `DISABLED`; `origin` remained the user's writable repository.

### Working-tree items intentionally not swept into the commit

The review showed local items still present outside the synchronized commit history:

- A modified `android-8.1-lts/android/ffmpeg-kit-android-lib/build.gradle` file.
- Untracked `android-8.1-lts/.tmp/`, `android-8.1-lts/prebuilt/`, and `android-8.1-lts/src/` directories.
- Several untracked backup/snapshot files under the Android JNI and scripts directories.

These items were not indiscriminately staged or uploaded. In particular, the modified Gradle file was left untouched. The directory sizes discussed during the review were aggregate directory sizes; they should not be mistaken for individual-file sizes.

## 3. TabloSignalToolbox

**Repository:** `/home/mike/Downloads/TabloSignalToolbox`  
**Branch checked:** `main`

The review recorded:

- Local commit: `6d792503000bcf2283a66c33ddfd6651d4e6f8a9` (`Sync current signal toolbox development`).
- Status: `## main...origin/main`.
- Ahead/behind: `0` / `0`.
- Staged, unstaged, and untracked changes: none reported.

**Result at audit time:** TabloSignalToolbox `main` was clean and synchronized with GitHub.

## Protected constraints followed

- No Gradle files or shared Gradle configuration were edited as part of this synchronization audit.
- No branch was created or switched as part of the Alpha Alpha check.
- No broad `git add -A` was used to sweep generated files, build outputs, or backup snapshots into FFmpegKit-ONN.
- The Alpha Alpha branch remains the dedicated Amlogic-decoding development line; it must not be confused with the original Alpha or `main` branch.

## Final status

At the time of the checks, Alpha Alpha and TabloSignalToolbox were confirmed synchronized with their GitHub branches. FFmpegKit-ONN's `main` history was synchronized after the diagnostic report was pushed, while its separate local Gradle modification and untracked working-tree items remained intentionally outside that commit. The report upload to Alpha Alpha itself creates one new GitHub commit; the local Alpha Alpha branch reference must be fast-forwarded to that new remote commit to restore exact local/GitHub parity after publication.
