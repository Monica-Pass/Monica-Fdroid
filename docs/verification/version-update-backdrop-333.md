# Version and update dialog backdrop (Android 1.0.333)

Both dialogs are separate secure-policy-inheriting Compose windows. On hardware-accelerated Android 12+ the activity blurs its own live content while either dialog is present; this path neither reads back the screen nor requires platform cross-window blur. On older Android or without hardware acceleration, the dialog dims the page. No account, database, updater network or screenshot-protection settings are changed by opening the dialogs.

On MuMu Android 15 / API 35 (x86_64), with system cross-window blur explicitly disabled, the ten update and version-dialog tests passed. The blur regression reads a synthetic stripe pattern from the activity window (before window compositing). It checks sharp → version dialog → overlapping update dialog → last dismissal → update alone → dismissal. This also verifies that removing one dialog while the other is present leaves the backdrop blurred. Other cases cover link and button actions, download/cancel, large type and short windows, revoked updates on lock/background and the F-Droid update source. The emulator setting was restored to its prior value after each run.

These are simulator results with synthetic data, not a measurement of the reporting phone. The specific hardware/OS setting behind the original screenshot is unknown.
