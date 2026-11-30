# Appearance transitions · Android 1.0.333

The main window interpolates the Material palette over 360 ms at normal animation speed. A new selection starts from the currently displayed frame. The first composition, reduced motion, and separate credential windows take their target palette directly. During an inversion, foregrounds whose contrast falls below 4.5:1 against their paired fill can switch to black or white. The final colors are the original palette, including the black OLED canvas and its separate card surfaces.

Palette navigation uses opposite forward/back transitions and follows layout direction. Ordinary dock switches animate only the incoming page; they keep its saved state and remove the previous page immediately. The authenticator/passkey pair retains its existing directional transition when motion is enabled.

Reference: [ImageToolbox theme](https://github.com/T8RIN/ImageToolbox/blob/64c6dd7c0534032a91dbaff596735fda399ba557/core/ui/src/main/kotlin/com/t8rin/imagetoolbox/core/ui/theme/Theme.kt) and [navigation](https://github.com/T8RIN/ImageToolbox/blob/64c6dd7c0534032a91dbaff596735fda399ba557/core/ui/src/main/kotlin/com/t8rin/imagetoolbox/core/ui/utils/animation/Animations.kt). No new animation dependency.

On MuMu Android 15 / API 35 (x86_64 Debug), three appearance motion tests and two OLED list tests passed. These check a rendered palette frame, interruption, reduced motion, composition identity, contrast throughout a light-to-OLED change, exact final black and card fills, single-page dock composition, and restored tab state. Thirteen related JVM checks passed. A stale source guard was updated to check the current compact passkey detail branch after it failed on the previous variable name; the passkey handler did not change.
Verified with synthetic settings on an emulator, not physical-device frame pacing or every OEM configuration. No database or credential-transfer changes.
