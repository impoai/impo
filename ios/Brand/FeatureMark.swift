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
    @MainActor private static var bitmaps: [ImpoFeature: [Int: CGImage]] = [:]

    /// WidgetKit archives the bitmap's pixel dimensions, even when a SwiftUI frame is smaller, and
    /// draws a gray placeholder for the full 1254 px artwork in a Live Activity or watch complication.
    @MainActor func image(size: CGFloat, scale: CGFloat) -> Image {
        guard let bitmap = bitmap(size: size, scale: scale) else { return image }
        return Image(decorative: bitmap, scale: scale).renderingMode(.original)
    }

    @MainActor func bitmap(size: CGFloat, scale: CGFloat) -> CGImage? {
        let pixels = max(1, Int(ceil(size * scale)))
        if let bitmap = Self.bitmaps[self]?[pixels] { return bitmap }
        guard let source = UIImage(named: rawValue)?.cgImage else { return nil }
        let ratio = CGFloat(pixels) / CGFloat(max(source.width, source.height))
        let width = max(1, Int((CGFloat(source.width) * ratio).rounded()))
        let height = max(1, Int((CGFloat(source.height) * ratio).rounded()))
        guard let colorSpace = CGColorSpace(name: CGColorSpace.sRGB),
              let context = CGContext(data: nil, width: width, height: height, bitsPerComponent: 8,
                                      bytesPerRow: 0, space: colorSpace,
                                      bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else { return nil }
        context.interpolationQuality = .high
        context.draw(source, in: CGRect(x: 0, y: 0, width: width, height: height))
        guard let bitmap = context.makeImage() else { return nil }
        Self.bitmaps[self, default: [:]][pixels] = bitmap
        return bitmap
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
