# Notes for Claude (gabecamp fork of LeanBitLab/LeanType)

This repo is a fork of https://github.com/LeanBitLab/LeanType. Fork-only work: hex QWERTY layout and
hex border settings, in-app updater that reads this fork's releases, "Enter as key press" app profile
option (Termius).

**Before starting any work, check that the fork is up to date with upstream, then work from there.**

1. `git remote add upstream https://github.com/LeanBitLab/LeanType` (if missing), then fetch upstream
   `main` and its tags (use a generous `--depth`, history is long).
2. Compare `versionName` in `app/build.gradle.kts` with upstream's latest stable tag (`v*`, not `beta-*`).
   Fork versions are upstream's version plus a fourth number (upstream 4.4.3 -> fork 4.4.3.1).
3. If upstream has a newer stable release, merge that tag into the working branch first, resolve
   conflicts (re-apply the fork changes on top of upstream's layout, do not drop upstream's changes),
   build, and only then start the requested work. Tell the user what changed upstream.
4. Do not push to `main` without asking.

Build: standard flavor is `./gradlew assembleStandardDebug` (needs the Android SDK and NDK 28.0.13004108).
Maven Central may answer 429, retry with a pause.
