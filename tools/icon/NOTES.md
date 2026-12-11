# A相册 icon: Luminous Prism Bloom (光棱花瓣)

## Concept
Inspired by the crystal-clear overlapping translucent petals of iOS Photos and the warm, minimalist geometric glass craft of Xiaomi HyperOS Gallery, **Luminous Prism Bloom** frames 8 sculpted plump capsule-petals around a clean circular camera-aperture core:

- **8-fold radial symmetry (`-90°` to `+225°`, `45°` step)**: Every petal is an exact $G^1$-smooth convex hull of an inner circle (`d1 = 9.7dp`, `r1 = 5.75dp`) and an outer crown circle (`d2 = 20.5dp`, `r2 = 7.05dp`), giving a gentle organic taper toward a crisp `7.9dp`-diameter central aperture.
- **Exact analytical optical intersection lenses**: Android `VectorDrawable` does not support CSS `mix-blend-mode`. Instead of letting naive sequential alpha compositing create muddy overlaps or an asymmetric last-petal seam, `build_icon.py` computes the exact mathematical intersection lens of every adjacent pair of petals (`Petal_i ∩ Petal_{(i+1)%8}`) as cubic Bézier arcs and renders all 8 lenses with optically calibrated gradients:
  - **Light Mode**: Optical subtractive **Multiply** + chroma vibrancy lift (stained-glass jewel overlap on bright porcelain).
  - **Dark Mode**: Optical backlit **Screen/Jewel** lift (glowing neon-crystal prism overlap on obsidian glass).

## Dark Mode & Themed Icon Adaptation
`mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml` reference `@drawable/ic_launcher_background`, `@drawable/ic_launcher_foreground`, and `@drawable/ic_launcher_monochrome`:

1. **Light Mode (`app/src/main/res/drawable/`)**:
   - `ic_launcher_background.xml`: Silky porcelain-white pearlescent canvas (`#FFFFFF` → `#F8FAFD` → `#EAEFF7`) with soft top-left studio highlight.
   - `ic_launcher_foreground.xml`: Soft cool-slate floating elevation shadow + pure-white crystal diffuser + 8 vibrant translucent gradient petals + 8 optically multiplied intersection lenses.
2. **Dark Mode (`app/src/main/res/drawable-night/`)**:
   - `ic_launcher_background.xml`: Deep obsidian sapphire-slate glass (`#232939` → `#151923` → `#0C0F16`) with subtle top-left glass sheen and central ambient depth — zero glaring white, clearly legible even on pitch-black OLED home screens.
   - `ic_launcher_foreground.xml`: Soft multi-hue ambient neon backlight aura behind each petal + 8 luminous translucent neon-glass petals + 8 backlit glowing prism lenses.
3. **Android 13+ Material You Themed Icon (`app/src/main/res/drawable/ic_launcher_monochrome.xml`)**:
   - Separate non-overlapping 8-petal flower silhouette (`m_d1 = 10.3dp`, `m_r1 = 3.45dp`, `m_d2 = 19.6dp`, `m_r2 = 5.75dp`) using clean alpha hierarchy (`100%` cardinal / `72%` diagonal) so system Material You light/dark tinting stays razor-sharp down to 24px.

## Safe Zone Audit (108dp canvas / 72dp visible / 66dp safe circle)
`build_icon.py` samples every curve of every node and asserts strict compliance:
- **Light foreground max radius**: `29.95dp` (`<= 33.0dp`, `3.05dp` margin inside the 66dp safe circle)
- **Dark foreground max radius**: `31.10dp` (`<= 33.0dp`, `1.90dp` margin inside the 66dp safe circle; petals sit at `27.55dp`, soft ambient backlight fades to 0% alpha by `31.10dp`)
- **Monochrome max radius**: `25.35dp` (`<= 30.0dp`, `4.65dp` margin)

## Regenerating
All geometry lives in `tools/icon/build_icon.py` (requires only `Pillow` and `numpy`; optionally uses `resvg-py` if installed):
```bash
python tools/icon/build_icon.py
```
This regenerates and syncs all XML VectorDrawables into `app/src/main/res/drawable/` and `app/src/main/res/drawable-night/`, along with SVG exports and Light/Dark/Monochrome/Safe-Zone PNG previews in `tools/icon/`.
