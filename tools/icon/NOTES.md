# A相册 icon: glass-stack

## Concept
Three photo cards fanned out like a small stack of prints on a dark desk:
- **Back-left card** (rotated -17°): deep teal, #3FB592 to #1B5E4D.
- **Back-right card** (rotated +12.5°): mint, #C8F6E3 to #2F9C7E.
- **Front card**: upright and made of frosted glass. You can see the two cards behind it, but they look offset and softened, the way they would through real frosted glass. The effect is built from:
  - a tinted frost base
  - three offset low-alpha copies of the back cards (these stand in for blur, which VectorDrawable cannot do)
  - a milky white gradient
  - a diagonal sheen band
  - a rim stroke that is bright at the top-left and fades toward the bottom-right
- **Photo motif on the glass**: a warm cream sun (#FFFBEA to #FFE3A6) over two rolling hills in teal and mint. The warm sun is the only warm colour in the icon, so it draws the eye first.
- **Background**: deep ink, #142420 to #0F1113 to #0B0D0F. A teal glow (#7BD8B4 at 30% alpha, radial) comes from the top-left and matches the light falling on the glass. A very faint cool glow sits at the bottom-right to add depth.

The idea behind it: "your photos, stacked locally, seen through the app's frosted-glass theme." The palette is the app's existing teal #7BD8B4 on near-black #0F1113.

## Files
| file | what |
|---|---|
| `ic_launcher_background.xml` | VectorDrawable, 108×108 viewport: ink gradient plus two radial glows |
| `ic_launcher_foreground.xml` | VectorDrawable: cards, soft shadows (stacked low-alpha rects: three per back card, five faded ones under the front card), and a glass group clipped with `<clip-path>` |
| `ic_launcher_monochrome.xml` | VectorDrawable for themed icons. Uses alpha only: back stack at 55%, front tile at 100% |
| `icon.svg` / `icon_monochrome.svg` | the same geometry as SVG, full 108 canvas |
| `preview_square_512.png`, `preview_circle_512.png`, `preview_squircle_512.png` | the visible 72dp area at 512 px |
| `preview_48.png` | 48 px, circle-masked |
| `preview_monochrome_512.png` | themed icon, tinted the way Material You would tint it |
| `preview_canvas_safezone_512.png` | full 108dp canvas. Red circle = 66dp safe zone, white square = 72dp visible area |
| `preview_sheet.png` | all of the above plus 48/36/24 px on light and dark backgrounds |
| `build_icon.py` | single source of geometry. Writes the XML, SVG and PNGs. Run with `python tools/icon/build_icon.py` (needs resvg-py, Pillow, shapely). It also copies the three VectorDrawables into `app/src/main/res/drawable/` |

Gradients use `<aapt:attr name="android:fillColor"><gradient>` with `<item>` stops (API 24+, so fine for adaptive icons on API 26+). There are no raster images, no blur and no group transforms: every coordinate is baked in absolute viewport units, so the SVG and the VD match exactly.

## Safe zone
v2 (2026-11-22): the foreground is scaled **0.91** around (54, 55.5) (was 0.86). The outermost shadow copy was dropped (back cards: 2.2/1.2/0.5dp; front card: five fine copies 2.4..0.4dp), so the farthest painted point of *any* element, shadows and strokes included, is **31.42dp** from the centre, inside the 33dp safe-zone radius. `build_icon.py` measures every node (`max_radius`) and asserts ≤33dp for the foreground and ≤30dp for the monochrome layer.

## v2 refinements (judge round)
1. Foreground scale 0.86 → 0.91; outermost shadow copy removed (max radius 31.42dp).
2. Hills vs frosted base: back hill darker and more saturated (#2BA581 to #16705A, alpha 0.94/0.90); front hill lighter (#EFFFF8 to #AEEBD3). The sun is unchanged.
3. The front card's shadow is now five finer low-alpha steps with a vertical fade (top 30% of bottom alpha). This removes the hard dark strip between the front card's right edge and the back-right card.
4. Diagonal sheen opacity 0.20 → 0.15 (-25%).
5. Monochrome scale 0.80 → 0.84 (max radius 27.76dp, limit 30).
The v1 design is kept outside the repo in `tmp/20261121-icon/glass-stack-v1-backup/`.

## Why it reads at 48 px (and 24 px)
- **One strong silhouette.** The fanned stack makes a wide shape that is easy to tell apart from the single-rectangle "image" glyphs other gallery apps use.
- **Clear value steps.** Dark ink background, mid-teal back cards, then the light glass card with a near-white mint base. The front card stays the brightest large shape even at 24 px.
- **One warm accent.** At 48 px the cream sun is the only warm pixel cluster, so it still reads as a photo.
- **Fine detail stays secondary.** The sheen, the refraction copies and the rim are subtle. At small sizes they merge into a "glassy lighter card" impression without adding noise.
- **Monochrome** is a separate, simplified drawing, not the colour art with its colours removed:
  - The front card is a solid tile, with a 1.8dp ring cut around the sun and a 2.2dp ridge line cut for the hills.
  - The back cards are the union of the two back cards, minus a 2dp gap around the front card, at 55% alpha.
  - Nothing overlaps, so the system tint stays clean, and the whole thing is scaled to 0.84 (v2; was 0.80) to match themed-icon glyph size.

## Integration (done 2026-11-22)
- The three XMLs are copied to `app/src/main/res/drawable/`.
- `mipmap-anydpi-v26/ic_launcher.xml` and `ic_launcher_round.xml` are `<adaptive-icon>` files with background, foreground and monochrome layers. The manifest sets `android:icon` and `android:roundIcon`.
- There are no legacy PNG mipmaps. minSdk is 29, so every device that can install the app supports adaptive icons (API 26+).
