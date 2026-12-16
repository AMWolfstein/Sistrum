# Icon

Sources: `assets/logo-original.png` (foreground), `assets/background-original.png` (background),
`assets/monochrome-original.png` (themed icon). Rendering geometry: `assets/make.py`.

- Background: the zoomed crop (about 14%), as preferred by the user.
- Foreground: same artwork, scaled up 8% (option C in `assets/sistrum-icon-logo-size.png`, chosen by the user).
  In `assets/make.py` terms: logo scale `sc * 1.08`, same center. No redesign or recoloring.
- Monochrome layer uses the supplied image's alpha at the same scale as the foreground.
