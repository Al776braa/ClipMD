Complete Production Prompt — Android Clipboard-to-Markdown Floating Button App

---

🎯 Objective

Build a complete, production-ready Android APK (no bugs, no crashes, no UI glitches) that runs on Android 9 (API 28) and behaves exactly as specified below. The app must be delivered with verified live testing on a real Android environment before handoff.

---

🧠 Tech Stack Decision (DO THIS FIRST)

Before writing any code, analyze and justify your chosen implementation stack. Compare:

· Kotlin (Native, Android SDK) ← recommended
· Java (Native)
· Rust via JNI
· Flutter
· React Native

Selection criteria: lightest APK, lowest memory/CPU footprint, fastest Clipboard API access, most stable on Android 9, fewest runtime dependencies, no reflection hacks.

Expected recommendation: Native Kotlin targeting minSdk = 28 / targetSdk = 28 — direct access to ClipboardManager.OnPrimaryClipChangedListener, no JNI bridge overhead, official Google support, smallest APK size (< 5 MB), most stable on API 28. Justify your choice in a comment at the top of MainActivity.kt before proceeding.

Use only Android SDK APIs. Do not pull in heavy third-party libraries. Kotlin Coroutines (stdlib) are acceptable if needed.

---

📦 Functional Requirements

1. Background Service (Foreground Service)

· Implement as a Foreground Service (startForeground) with a silent, low-priority persistent notification (channel importance IMPORTANCE_MIN, no sound, no vibration, no LED).
· Do NOT use WakeLocks or polling loops. Register a single ClipboardManager.OnPrimaryClipChangedListener — this is the lightest, event-driven approach.
· CPU usage must be near-zero when no clipboard event occurs.
· Service is started and stopped exclusively from the main UI (toggle switch). No auto-restart after user-initiated stop.
· The service must not run if the user has not granted SYSTEM_ALERT_WINDOW — check at startup, prompt if missing, and refuse to start otherwise.

2. Floating Button — Appearance & Animation (CRITICAL)

Physical behavior:

· Small circular button (~40dp diameter — finger-friendly), semi-transparent, minimal icon (save/pen icon).
· Anchored to the right edge of the screen, vertically centered (optionally draggable later — keep it fixed for v1 to avoid bugs).
· Never overlaps the status bar, navigation bar, or system gesture areas.

Slide-in animation (MUST be buttery-smooth and physically plausible):

· On clipboard change, the button slides in from outside the right screen edge into its resting position.
· Motion uses spring physics (e.g., SpringAnimation from androidx.dynamicanimation — SpringForce with DAMPING_RATIO_MEDIUM_BOUNCY, STIFFNESS_LOW) so it overshoots slightly, then settles back — no clipping, no jitter, no hard stop.
· The button's translation X must be clamped to screen bounds at every frame — it must never visually overshoot past the screen edge or leave a white/blank sliver. Use View.setTranslationX with bounds-checked interpolation, or constrain the spring's final value.
· The button must be tappable during the animation — do not disable it, do not block touch events, do not consume touches during onAnimationUpdate. Handle rapid re-taps safely (idempotent click handler; debounce save-dialog launch).
· Total visible duration: 5 seconds (not 3) — enough for the spring animation to fully settle, plus a comfortable tap window.
· Exit: fade-out + slide-out (alpha 1→0, translationX → edge) over ~200 ms.

No annoyance:

· No sound, no vibration, no toast, no heads-up notification. Ever.
· Ignore empty clips and identical consecutive clips (compare ClipData text content hash).

3. Save Flow (on tap)

· Launch SAF: Intent.ACTION_CREATE_DOCUMENT with:
  · type = "text/markdown"
  · EXTRA_TITLE = "clip_<yyyy-MM-dd_HH-mm-ss>.md" (user-editable)
· User browses to any folder, renames, confirms.
· Write the clipboard text as-is (optionally prepend a 2-line YAML front-matter header with timestamp — make it toggleable in settings, default ON, keep it minimal).
· Handle all edge cases: user cancels picker, permission revoked, write fails, clipboard changed between tap and save (capture text at tap time, not at save time), storage full. Never crash.
· On success/failure, show a non-intrusive Snackbar inside the picker is impossible → so use a short silent Toast only on error (not on success). Success = silent.

4. Main UI (Single Screen)

· Minimal Material 3 screen containing:
  · Toggle switch: Start / Stop the foreground service.
  · Permission card: shows SYSTEM_ALERT_WINDOW status with a button to open Settings.ACTION_MANAGE_OVERLAY_PERMISSION (with package: URI). Auto-refresh on onResume().
  · Service status indicator (Running / Stopped) with color dot.
  · Preferences: auto-start on boot (on by default — see §5), prepend YAML header (on by default).
· If the service is stopped, the floating button must never appear — even if a clipboard event fires.
· Clean Material 3 styling, dark-mode aware, no clutter.

5. Auto-Start on Boot (CRITICAL)

· Register a BroadcastReceiver for Intent.ACTION_BOOT_COMPLETED and Intent.ACTION_LOCKED_BOOT_COMPLETED.
· In AndroidManifest.xml, declare <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED"/> and register the receiver with android:exported="true" and the correct <intent-filter>.
· On boot: only start the service if the user's persisted preference is "enabled" and SYSTEM_ALERT_WINDOW is granted. Never prompt the user at boot. If the permission was revoked, silently skip and mark the service as paused until the user re-enables it from the UI.
· Use ContextCompat.startForegroundService() (not plain startService) to satisfy Android 8+ background execution limits.
· The service must survive device reboot → boot → unlock without any user interaction. Verify this explicitly in testing.
· Zero hardware impact at boot: the receiver must return within milliseconds — no synchronous I/O, no network, no DB reads beyond a single SharedPreferences boolean.

6. Manifest & Permissions

```xml
<uses-permission android:name="android.permission.SYSTEM_ALERT_WINDOW"/>
<uses-permission android:name="android.permission.FOREGROUND_SERVICE"/>
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED"/>
```

· Set android:targetSdk="28" (matches Android 9 target for maximum compatibility and no scoped-storage restrictions).
· Foreground service declared with android:foregroundServiceType omitted (not required for API 28; add it only if you bump targetSdk, and keep it minimal).
· Notification channel created with IMPORTANCE_MIN and no sound/vibration in the channel configuration.

---

🛡️ Quality Bar — Non-Negotiable

· Zero crashes under: rapid clipboard changes, rapid repeated taps, permission denial, overlay revoked mid-service, user cancelling SAF, screen rotation, low memory.
· Zero ANRs — no blocking calls on main thread.
· Zero memory leaks — unregister clipboard listener in onDestroy(), close SAF streams in try-with-resources / Kotlin .use {}.
· Zero battery drain — verify no wakelocks, no polling, no background threads idling.
· No compile errors, no lint errors — run ./gradlew assembleRelease and ./gradlew lint clean.
· Code is clean, commented, and idiomatic Kotlin (KDoc on public APIs).
· APK release build < 5 MB (R8/ProGuard enabled, resource shrinking enabled).

---

🧪 LIVE TESTING REQUIREMENT (MANDATORY — DO NOT SKIP)

You must verify the app end-to-end on a real Android environment before delivering:

1. Boot a real emulator — use an Android 9 (API 28) AVD (system-images;android-28;google_apis;x86_64), or if a physical device / cloud device (Firebase Test Lab / Genymotion) is available, use it. Boot it fully to the home screen.
2. Install the release APK via adb install -r app-release.apk.
3. Grant overlay permission via ADB: adb shell appops set <pkg> SYSTEM_ALERT_WINDOW allow.
4. Enable the service from the UI, confirm the silent notification appears, confirm zero sound/vibration.
5. Trigger clipboard events with adb shell am broadcast or by installing a helper / using ADB cmd clipboard set (or adb shell service call clipboard ...). Verify:
   · Button slides in from the right edge with spring motion.
   · Button can be tapped while animating — tap it mid-slide, verify the SAF picker opens.
   · Button disappears after 5 seconds.
   · No sound, no vibration, no toast on success.
6. Complete a real save: pick folder, rename, confirm — verify the .md file exists on disk with the exact clipboard content (adb shell cat <path>).
7. Rapid-fire test: fire 10 clipboard changes in 1 second; verify no crash, no ANR, no stacked buttons.
8. Edge case tests: empty clipboard, repeated identical clip, revoked overlay permission while running, cancellation of SAF picker, rotation during flow. All must pass without a single logcat E/ entry from your package.
9. REBOOT TEST (mandatory): adb reboot → wait for boot → unlock → wait 10 s → fire a clipboard change → verify the floating button appears automatically, without opening the app. Confirm the foreground notification is present and silent.
10. Battery / CPU check: adb shell dumpsys batterystats <pkg> and adb shell top -n 1 | grep <pkg> — confirm negligible usage (< 1% CPU idle).
11. Report results: paste a short pass/fail table for each of the 10 tests above, with any logcat excerpts for failures (there should be none).

Do not deliver the APK until every test above passes. If a test fails, fix the code and re-run the full suite.

---

📬 Deliverables (in this exact order)

1. Stack comparison (1 short paragraph + verdict) with justification for the chosen language/framework.
2. Full project tree ready to open in Android Studio:
   · build.gradle (project + app), gradle.properties, settings.gradle
   · AndroidManifest.xml
   · Kotlin sources: MainActivity.kt, ClipboardMonitorService.kt, BootReceiver.kt, FloatingButtonController.kt, SaveClipUseCase.kt, Prefs.kt
   · Layouts: activity_main.xml, view_floating_button.xml
   · strings.xml, themes.xml, notification channel config
   · ProGuard rules
3. Build instructions (Gradle commands) to produce app-release.apk.
4. Installation instructions for Android 9 devices, including the one-time manual step to grant SYSTEM_ALERT_WINDOW.
5. Test report — the 10-item pass/fail table from §Testing, with timestamps and any observations.
6. Known limitations (if any) — none should remain.

---

🚀 Execution Order

1. Analyze & pick stack → output justification.
2. Scaffold project → output full file tree with all files.
3. Build APK → run ./gradlew assembleRelease and confirm clean build + lint.
4. Run the 10-item live test suite on Android 9 emulator (or physical device).
5. Deliver the APK, source tree, build/install docs, and test report.

Begin now with Step 1.
