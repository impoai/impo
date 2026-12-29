# Shared feature artwork

Rewind uses a custom green counterclockwise arrow around a green Impo i and
orange dot, generated with the built-in image generator on 2026-10-15. The arrow
was orange until 2026-11-24, when the owner asked for green: on Apple Watch the
orange read as the Alarm and Timer apps' colour, for a similar meaning.
`scripts/frosted-art.py` recolours only the arrow (found by shape, so it can run
again); the i and its dot keep the brand colours.
`Assets.xcassets/RewindMark.imageset/RewindMark.png` is the source of truth.
The iOS app, Live Activity, Watch app and every watch-face complication family
compile this same catalog. `npm run icons:sync` copies the exact PNG to Web/Desktop
and Android; `npm run icons:check` checks that those copies match.

Rewind renders without an extra disc or inset across clients, Live Activities
and Watch complications. Its circular arrow supplies the outer contour. The iOS
recording dock uses the bare 32-point image inside its existing button surface.
Watch renders the Rewind PNG into a bitmap at the requested point size and display
scale before passing it to SwiftUI. A small frame alone leaves the 1254-pixel
source in WidgetKit's archive, exceeding complication image limits. Inline
complications use a 16-point bitmap. On watchOS 11 and later, brand images request
full-color rendering on accented faces. watchOS can still mask artwork on faces
that use vibrant rendering. The source artwork stays unchanged.
The Watch app refreshes widget timelines on launch so existing face
placements receive the renamed configuration and artwork. App Shortcuts require
a system glyph: Start Rewind uses backward.fill, while Ask Impo uses mic.fill.

Ask Impo uses the smiling chat mark. `npm run brand:assets` renders the iPhone and iPad
Icon Composer layers, the opaque Watch tile and the two appearances of the default
agent look (stored value 3). The Watch uses a tall transparent image for Ask Impo
and the original square for Rewind. Cache each mark separately at its display size
so both fit WidgetKit's image limits and keep their proportions.
Brand images must never inherit a button's foreground tint. Android's system
notification small icon uses the Rewind artwork's alpha silhouette.

## Generation source

The [generation prompt](RewindMark.prompt.md) records the final composition and
brand constraints. References were the original `ImpoMark` and the leftmost
`rotate-ccw` symbol in the Lucide comparison. The selected 1254 × 1254 PNG keeps
its generated alpha channel; all platforms consume the same bytes.
