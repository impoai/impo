import SwiftUI
#if canImport(UIKit)
import UIKit
import WidgetKit
#endif

enum ImpoFeature: String {
    case impo = "ImpoMark"
    case rewind = "RewindMark"

    var image: Image { Image(rawValue).renderingMode(.original) }

    #if canImport(UIKit)
    @MainActor private static var rewindBitmaps: [Int: CGImage] = [:]

    /// WidgetKit archives the bitmap's pixel dimensions, even when a SwiftUI frame is smaller, and
    /// draws a gray placeholder for the full 1254 px artwork in a Live Activity or watch complication.
    @MainActor func image(size: CGFloat, scale: CGFloat) -> Image {
        guard self == .rewind else { return image }
        let pixels = max(1, Int(ceil(size * scale)))
        if let bitmap = Self.rewindBitmaps[pixels] {
            return Image(decorative: bitmap, scale: scale).renderingMode(.original)
        }
        guard let source = UIImage(named: rawValue)?.cgImage,
              let colorSpace = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(data: nil, width: pixels, height: pixels, bitsPerComponent: 8,
                                      bytesPerRow: 0, space: colorSpace,
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return image }
        context.interpolationQuality = .high
        context.draw(source, in: CGRect(x: 0, y: 0, width: pixels, height: pixels))
        guard let bitmap = context.makeImage() else { return image }
        Self.rewindBitmaps[pixels] = bitmap
        return Image(decorative: bitmap, scale: scale).renderingMode(.original)
    }
    #endif
}

/// Shared full-color artwork for the app, Live Activity and watch-face shortcuts.
struct FeatureMark: View {
    @Environment(\.displayScale) private var displayScale
    let feature: ImpoFeature
    var size: CGFloat = 32
    var showsBackground = true

    var body: some View {
        artwork
            .scaledToFit()
            .padding(feature == .impo ? size * 0.13 : 0)
            .frame(width: size, height: size)
            .background {
                if showsBackground && feature == .impo {
                    Circle().fill(Color(red: 0.98, green: 0.96, blue: 0.91))
                }
            }
            .accessibilityHidden(true)
    }

    @ViewBuilder private var artwork: some View {
        #if canImport(UIKit)
        if #available(iOS 18.0, watchOS 11.0, *) {
            feature.image(size: size, scale: displayScale).resizable()
                .widgetAccentedRenderingMode(.fullColor)
        } else {
            feature.image(size: size, scale: displayScale).resizable()
        }
        #else
        feature.image.resizable()
        #endif
    }
}
