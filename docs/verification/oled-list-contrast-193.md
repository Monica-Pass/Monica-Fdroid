# OLED list contrast (#193)

MuMu, Android 15 (API 35), x86_64, debug builds, synthetic records. The canvas remains pure black. The vault folder row and the authenticator card now render as #242424 and #292929. Normal and selected fills differ; on-surface text and secondary text on both tested cards meet 4.5:1 in the default palette.

The device regression renders the actual vault folder row and authenticator card, samples their bitmaps, then selects them. It also checks the order of container tones, preserves accent roles, and toggles light/dark and OLED with the default, Ocean Blue and custom palettes. Both tests passed in this edition.
