# MP-0.1 — Spike project scaffold — Evidence

**Status:** ☑ code complete · device-launch step pending machine reboot (WHPX enabled, awaiting reboot)
**Date:** 24 Sep 2026

## What was built
- `spike/` throwaway Android project:
  - `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `app/` module
  - `MainActivity` (plain Activity, "ReadFlow spike — OK"), manifest (no permissions at all)
  - Gradle wrapper **9.6.0** (with `distributionSha256Sum`, `networkTimeout=120000`, `retries=3`)
  - `local.properties` → `C:\Android\Sdk` (gitignored)
- Fixtures via `scripts/make_fixtures.py` (Python 3.14) → `fixtures/`:
  - `sample.pdf` 16,463 B — 10 chapters, extractable text, `/Outlines` TOC, `%PDF-1.4` magic ✓
  - `sample.epub` 3,002 B — EPUB3, `mimetype` **first, stored uncompressed** ✓, nav + 3 chapters, `zipfile.testzip()` = None ✓
  - `sample.docx` 2,034 B — `[Content_Types].xml` + styles + Heading1/2 + bold + table, `testzip()` = None ✓
- `scripts/push-fixtures.ps1` → `adb push` to `/sdcard/Download/readflow-fixtures/`

## Versions pinned (all verified live 24 Sep 2026, not guessed)
| Component | Version | Source |
|---|---|---|
| AGP | **9.4.1** | Google Maven metadata (latest stable; 9.5.0-* are alpha) |
| Gradle | **9.6.0** | AGP 9.4 release notes: min/default Gradle 9.6.0 |
| JDK | 17.0.20 | AGP 9.4 requires JDK 17 ✓ |
| compileSdk / build-tools | 36 / 36.0.0 | installed SDK |
| minSdk / targetSdk | 28 / 36 | spec D2 |
| AndroidX PDF | 1.0.0-beta01 | Google Maven (latest) — used in MP-0.2 |
| Readium | 3.3.0 pinned (3.4.0 now exists — note for ADR-001) | Maven Central |

## Commands run + results
```
gradle wrapper --gradle-version 9.6.0 ...     → BUILD SUCCESSFUL
.\gradlew.bat assembleDebug --no-daemon       → BUILD SUCCESSFUL (34 tasks)
python scripts\make_fixtures.py               → 3 fixtures, zip structures validated
sdkmanager emulator + system-images;android-28;default;x86_64 → installed
avdmanager create avd -n spike_api28 -d pixel_2 → created (Android 9.0, x86_64)
emulator -avd spike_api28 ...                 → FAILED: "x86_64 emulation currently
                                                requires hardware acceleration!
                                                hypervisor driver is not installed"
dism /enable-feature HypervisorPlatform /all  → The operation completed successfully (exit 0)
```
- APK output: `spike/app/build/outputs/apk/debug/app-debug.apk` (2,537,706 B)

## Environment findings (recorded for later phases)
1. **AGP 9 built-in Kotlin:** `org.jetbrains.kotlin.android` plugin is *rejected* by AGP 9 ("no longer required since AGP 9.0"). Build files must use only `com.android.application`.
2. **No proxy**, but `services.gradle.org` connect is flaky from JVM (10 s wrapper timeout) — wrapper `networkTimeout` raised to 120 s + 3 retries; dist zip pre-seeded into wrapper cache once.
3. **sdkmanager XML warning** ("understands SDK XML up to 3, got 4") is benign — installs work.
4. **Hypervisor:** CPU has VT-x + firmware enabled, but WHPX feature was off → enabled via elevated DISM 24 Sep; **machine reboot still pending**.

## Acceptance criteria
| # | Criterion | Result |
|---|---|---|
| 1 | Spike project compiles/runs on API 28 toolchain | ✅ assembleDebug green |
| 2 | Empty MainActivity launches | ⏸ pending reboot (WHPX enabled, emulator cannot boot until then) |
| 3 | Fixtures under `spike/fixtures/` | ✅ PDF/EPUB/DOCX validated |
| 4 | adb push script | ✅ `push-fixtures.ps1` |

## Next
- Reboot → boot `spike_api28` → install APK → screenshot "ReadFlow spike — OK" → push fixtures → close MP-0.1
- MP-0.2 (PDF spike) scaffold is being built in parallel; device runs also wait for reboot.
