import SwiftUI

/// Native typography for the materials redesign (docs/design/component-study, October 17, 2026):
/// system type, medium-weight headings with tight tracking, quiet uppercase eyebrows.
public enum ManusTypography {
    public static let display = ManusTextStyle(39, weight: .medium, relativeTo: .largeTitle, leading: 4, tracking: -0.045)
    public static let h1 = ManusTextStyle(30, weight: .medium, relativeTo: .title, leading: 4, tracking: -0.035)
    public static let h2 = ManusTextStyle(23, weight: .medium, relativeTo: .title2, leading: 5, tracking: -0.025)
    public static let h3 = ManusTextStyle(19, weight: .medium, relativeTo: .title3, leading: 5, tracking: -0.015)
    public static let navigationTitle = ManusTextStyle(15, weight: .semibold, relativeTo: .headline, leading: 3)
    public static let tabLabel = ManusTextStyle(9, weight: .regular, relativeTo: .caption2, leading: 2)
    public static let body = ManusTextStyle(16, leading: 8)
    public static let bodySmall = ManusTextStyle(14, relativeTo: .subheadline, leading: 5)
    public static let ui = ManusTextStyle(15, relativeTo: .subheadline, leading: 4)
    public static let rowTitle = ManusTextStyle(15, weight: .medium, relativeTo: .subheadline, leading: 4)
    public static let label = ManusTextStyle(11, weight: .bold, relativeTo: .caption2, leading: 2)
    /// Section and page kickers; callers uppercase the text.
    public static let eyebrow = ManusTextStyle(10, weight: .semibold, relativeTo: .caption2, leading: 5, tracking: 0.115)
    public static let meta = ManusTextStyle(12, relativeTo: .caption, leading: 6)
    public static let button = ManusTextStyle(16, weight: .medium, relativeTo: .body, leading: 3)

    public static func scaled(_ size: CGFloat, weight: Font.Weight = .regular,
                              design: Font.Design = .default, relativeTo: Font.TextStyle = .body) -> ManusTextStyle {
        ManusTextStyle(size, weight: weight, design: design, relativeTo: relativeTo, leading: size >= 16 ? 7 : 3)
    }
}

public struct ManusTextStyle: Sendable {
    public let size: CGFloat
    public let relativeTo: Font.TextStyle
    public let leading: CGFloat
    public var weight: Font.Weight
    public var design: Font.Design
    public var isItalic = false
    /// Letter spacing as a fraction of the point size, like CSS `em`.
    public var tracking: CGFloat

    public init(_ size: CGFloat, weight: Font.Weight = .regular, design: Font.Design = .default,
                relativeTo: Font.TextStyle = .body, leading: CGFloat = 0, tracking: CGFloat = 0) {
        self.size = size; self.weight = weight; self.design = design
        self.relativeTo = relativeTo; self.leading = leading; self.tracking = tracking
    }
    public func weight(_ weight: Font.Weight) -> Self { var copy = self; copy.weight = weight; return copy }
    public func italic() -> Self { var copy = self; copy.isItalic = true; return copy }
    public func monospaced() -> Self { var copy = self; copy.design = .monospaced; return copy }
}

public struct ManusTextStyleModifier: ViewModifier {
    @ScaledMetric private var size: CGFloat
    @ScaledMetric private var leading: CGFloat
    private let style: ManusTextStyle
    public init(_ style: ManusTextStyle) {
        self.style = style
        _size = ScaledMetric(wrappedValue: style.size, relativeTo: style.relativeTo)
        _leading = ScaledMetric(wrappedValue: style.leading, relativeTo: style.relativeTo)
    }
    public func body(content: Content) -> some View {
        let font = Font.system(size: size, weight: style.weight, design: style.design)
        content.font(style.isItalic ? font.italic() : font).lineSpacing(leading).tracking(style.tracking * size)
    }
}

public extension View {
    func manusText(_ style: ManusTextStyle) -> some View { modifier(ManusTextStyleModifier(style)) }
}
