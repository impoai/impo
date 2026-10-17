import SwiftUI
import ManusUI

typealias AppFont = ManusTypography
typealias AppSpace = ManusSpace
typealias AppRadii = ManusRadii
typealias AppLayout = ManusLayout

// Materials palette from the October 17, 2026 component study (docs/design/component-study/theme.ts):
// warm paper canvas, opaque reading surfaces, forest accent and floating glass controls.
// Legacy names keep every existing screen in sync.
enum InstantStyle {
    private static func adaptive(_ light: UInt32, _ dark: UInt32, lightAlpha: Double = 1, darkAlpha: Double = 1) -> Color {
        Color(uiColor: UIColor { traits in
            let isDark = traits.userInterfaceStyle == .dark
            let value = isDark ? dark : light
            return UIColor(red: CGFloat((value >> 16) & 255) / 255,
                green: CGFloat((value >> 8) & 255) / 255, blue: CGFloat(value & 255) / 255,
                alpha: isDark ? darkAlpha : lightAlpha)
        })
    }
    static let ink = adaptive(0x21382F, 0xECF0E8)
    static let muted = adaptive(0x606B63, 0xADB9AF)
    static let tertiary = adaptive(0x7B867E, 0x8D998F)
    // Quiet controls stay distinct from body text and selected/primary actions.
    static let icon = adaptive(0x637368, 0xB1BEB3)
    static let iconStrong = adaptive(0x264D3D, 0xD1E0D2)
    static let forest = adaptive(0x264D3D, 0xC3D8C6)
    static let onForest = adaptive(0xF9FBF6, 0x20382C)
    static let accent = forest
    /// Selected rows, choices and the current dock destination.
    static let accentMuted = adaptive(0xE2EAE0, 0x35463A)
    static let link = adaptive(0x2C6A4F, 0x9FD3B4)
    static let success = adaptive(0x1C7548, 0x7CD3A4)
    /// Something that needs the person, such as a waiting device request.
    static let attention = adaptive(0x975424, 0xF0B689)
    static let record = adaptive(0xB44034, 0xF19C8E)
    static let voiceBase = adaptive(0x0568CF, 0x123F78)
    static let voiceGlow = adaptive(0x68C9FF, 0x246DA8)
    static let voiceCancelBase = adaptive(0xAB263A, 0x742537)
    static let voiceCancelGlow = adaptive(0xF2989F, 0xB95168)
    static let voiceForeground = Color.white
    static let destructive = adaptive(0xA13D32, 0xF4ABA0)
    static let onDestructive = adaptive(0xFFF8F6, 0x371A16)
    static let paper = adaptive(0xF3F1EC, 0x191E1C)
    static let paperElevated = adaptive(0xFCFBF8, 0x272E2A)
    static let card = paperElevated
    static let sidebar = adaptive(0xEBE9E2, 0x141816)
    static let secondary = adaptive(0xE8ECE5, 0x303B34)
    static let rewindMarkSurface = adaptive(0xE8ECE5, 0xD4DED3)
    static let border = adaptive(0x263E30, 0xE1EBDD, lightAlpha: 28.0 / 255, darkAlpha: 31.0 / 255)
    static let borderStrong = adaptive(0x526A57, 0xD5E3D1, lightAlpha: 77.0 / 255, darkAlpha: 77.0 / 255)
    static let hover = adaptive(0x264D3D, 0xECF0E8, lightAlpha: 0.07, darkAlpha: 0.07)
    static let edgeShadow = adaptive(0x283D30, 0x000000, lightAlpha: 20.0 / 255, darkAlpha: 38.0 / 255)
    static let farShadow = adaptive(0x283D30, 0x000000, lightAlpha: 8.0 / 255, darkAlpha: 20.0 / 255)
    static let floatShadow = adaptive(0x253C30, 0x000000, lightAlpha: 20.0 / 255, darkAlpha: 51.0 / 255)
    /// Floating controls: header buttons, the dock and sheets that sit above content.
    static let glass = adaptive(0xFDFCF6, 0x364039, lightAlpha: 0.8, darkAlpha: 0.867)
    static let glassEdge = adaptive(0xFFFFFF, 0xC9DCC0, lightAlpha: 0.85, darkAlpha: 0.18)
    /// Inner top highlight of opaque surfaces.
    static let surfaceHighlight = adaptive(0xFFFFFF, 0xFFFFFF, lightAlpha: 1, darkAlpha: 0.05)
    static let sage = secondary
    static let orangePaper = secondary
    static let blue = secondary
    static let peach = secondary
    /// Five tones for Rewind chapters, the same hues as Web and Android; a chapter's tone is its index modulo five.
    private static let tones: [(light: UInt32, dark: UInt32)] = [(0x1E7A4C, 0x7CD3A4), (0xB23A8A, 0xF08AD0), (0xB9601A, 0xF2A867), (0x1F63B8, 0x7FB4F5), (0x6A47B8, 0xB59CF0)]
    static func tone(_ index: Int) -> Color { let tone = tones[((index % tones.count) + tones.count) % tones.count]; return adaptive(tone.light, tone.dark) }
    static func toneTint(_ index: Int) -> Color { let tone = tones[((index % tones.count) + tones.count) % tones.count]; return adaptive(tone.light, tone.dark, lightAlpha: 31.0 / 255, darkAlpha: 41.0 / 255) }

}

extension View {
    func font(_ style: ManusTextStyle) -> some View { manusText(style) }
}

struct InstantBackground: View {
    var body: some View {
        InstantStyle.paper.ignoresSafeArea().accessibilityHidden(true)
    }
}

/// Regular width (iPad, the inner display of iPhone Duo) centres a phone-like column on the paper;
/// compact width is unchanged. Layout follows the size class, never the device or orientation.
private struct ReadableColumn: ViewModifier {
    @Environment(\.horizontalSizeClass) private var sizeClass
    func body(content: Content) -> some View {
        if sizeClass == .regular {
            content.frame(maxWidth: 760).frame(maxWidth: .infinity).background(InstantBackground())
        } else {
            content
        }
    }
}

extension View {
    func readableColumn() -> some View { modifier(ReadableColumn()) }
}

/// The mark replaces the former paired dots without changing its callers.
struct DotMark: View {
    var vertical = false
    var size: CGFloat = 15
    var body: some View {
        ImpoBrandMark(size: size * 3)
            .frame(width: size * 3, height: size * 3)
            .accessibilityHidden(true)
    }
}

/// Raw values preserve saved choices; 3 remains the default Impo mark and 6 is a custom photo.
enum AssistantLook: Int, CaseIterable {
    case fox = 0, robin, cat, impo, owl, otter

    static let choices: [Self] = [.impo, .fox, .robin, .cat, .owl, .otter]

    var name: String {
        switch self {
        case .impo: "Impo"
        case .fox: "Fox"
        case .robin: "Robin"
        case .cat: "Cat"
        case .owl: "Owl"
        case .otter: "Otter"
        }
    }

    var asset: String { self == .impo ? "InstantMark" : "Avatar\(name)" }
}

struct AssistantAvatar: View {
    var index: Int = 3
    var size: CGFloat = 40
    private var look: AssistantLook { AssistantLook(rawValue: index) ?? .impo }
    var body: some View {
        Group {
            if index == 6, let data = UserDefaults.standard.data(forKey: "instant.avatarPhoto"), let image = UIImage(data: data) {
                Image(uiImage: image).resizable().scaledToFill()
            } else {
                ZStack {
                    InstantStyle.paperElevated
                    if look == .impo { ImpoBrandMark(size: size * 0.78) }
                    else { Image(look.asset).resizable().scaledToFit() }
                }
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: size * 0.28, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: size * 0.28, style: .continuous).strokeBorder(InstantStyle.border.opacity(0.7), lineWidth: 0.6))
        .accessibilityHidden(true)
    }
}

/// Two-layer low shadow of reading surfaces (`--shadow-low`).
private struct LowShadow: ViewModifier {
    func body(content: Content) -> some View {
        content.shadow(color: InstantStyle.edgeShadow, radius: 1, y: 1)
            .shadow(color: InstantStyle.farShadow, radius: 7, y: 5)
    }
}

private struct PaperSurface: ViewModifier {
    var cornerRadius: CGFloat
    var shadow: Bool
    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        content
            .background {
                if shadow { shape.fill(InstantStyle.card).modifier(LowShadow()) } else { shape.fill(InstantStyle.card) }
            }
            .overlay(shape.strokeBorder(InstantStyle.border, lineWidth: 1).allowsHitTesting(false))
    }
}

/// Floating controls: translucent paper over a blur, a light edge and a soft drop shadow.
private struct InstantGlassSurface: ViewModifier {
    var cornerRadius: CGFloat
    var tint: Color?
    @Environment(\.accessibilityReduceTransparency) private var reduceTransparency
    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        content
            .background {
                ZStack {
                    if reduceTransparency { shape.fill(InstantStyle.paperElevated) }
                    else { shape.fill(.ultraThinMaterial); shape.fill(InstantStyle.glass) }
                    if let tint { shape.fill(tint) }
                }.shadow(color: InstantStyle.floatShadow, radius: 7, y: 4)
            }
            .overlay(shape.strokeBorder(InstantStyle.glassEdge, lineWidth: 1).allowsHitTesting(false))
    }
}

extension View {
    /// Opaque reading surface; cards use the container radius.
    func paperSurface(cornerRadius: CGFloat = AppRadii.xl, shadow: Bool = true) -> some View {
        modifier(PaperSurface(cornerRadius: cornerRadius, shadow: shadow))
    }
    func instantGlass(cornerRadius: CGFloat = 20, tint: Color? = nil) -> some View {
        modifier(InstantGlassSurface(cornerRadius: cornerRadius, tint: tint))
            .contentShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
    /// Text fields and editors: a surface well with a visible edge.
    func fieldSurface(cornerRadius: CGFloat = AppRadii.md, focused: Bool = false) -> some View {
        background(InstantStyle.paperElevated, in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                .strokeBorder(focused ? InstantStyle.forest.opacity(0.6) : InstantStyle.borderStrong, lineWidth: 1).allowsHitTesting(false))
    }
}

struct PillButton: View {
    var title: String
    var action: () -> Void
    var body: some View {
        Button(action: action) { Text(title) }.buttonStyle(PrimaryButtonStyle())
    }
}

/// The one primary action of a page: a full-width forest capsule.
struct PrimaryButtonStyle: ButtonStyle {
    var role: ButtonRole?
    @Environment(\.isEnabled) private var isEnabled
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    func makeBody(configuration: Configuration) -> some View {
        let destructive = (role ?? configuration.role) == .destructive
        configuration.label
            .font(AppFont.button)
            .foregroundStyle(destructive ? InstantStyle.onDestructive : InstantStyle.onForest)
            .multilineTextAlignment(.center)
            .padding(.horizontal, AppSpace.s5)
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(destructive ? InstantStyle.destructive : InstantStyle.forest, in: Capsule())
            .opacity(isEnabled ? (configuration.isPressed ? 0.82 : 1) : 0.45)
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.98 : 1)
            .animation(.easeOut(duration: 0.16), value: configuration.isPressed)
            .contentShape(Capsule())
    }
}

struct PressStyle: ButtonStyle {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    func makeBody(configuration: Configuration) -> some View {
        configuration.label.opacity(configuration.isPressed ? 0.7 : 1)
            .scaleEffect(configuration.isPressed && !reduceMotion ? 0.98 : 1)
            .animation(.easeOut(duration: 0.16), value: configuration.isPressed)
    }
}

/// Secondary actions keep a visible muted capsule, with native destructive coloring when needed.
struct SecondaryButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(AppFont.button)
            .foregroundStyle(configuration.role == .destructive ? InstantStyle.destructive : InstantStyle.ink)
            .padding(.horizontal, AppSpace.s4)
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(configuration.isPressed ? InstantStyle.accentMuted : InstantStyle.secondary, in: Capsule())
            .contentShape(Capsule())
            .opacity(isEnabled ? 1 : 0.45)
    }
}

/// Quiet actions such as Cancel or Not now: centred text without a surface.
struct TextButtonStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(AppFont.button)
            .foregroundStyle(configuration.role == .destructive ? InstantStyle.destructive : InstantStyle.ink)
            .frame(maxWidth: .infinity, minHeight: 44)
            .background(configuration.isPressed ? InstantStyle.hover : .clear, in: Capsule())
            .contentShape(Capsule())
            .opacity(isEnabled ? 1 : 0.45)
    }
}

/// One option of a small exclusive set (durations, appearance, mode): a capsule chip.
struct ChoiceChipStyle: ButtonStyle {
    var selected: Bool
    @Environment(\.isEnabled) private var isEnabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(AppFont.ui.weight(selected ? .medium : .regular))
            .foregroundStyle(selected ? InstantStyle.onForest : InstantStyle.ink)
            .padding(.horizontal, AppSpace.s3).frame(minHeight: 44)
            .background(selected ? InstantStyle.forest : (configuration.isPressed ? InstantStyle.accentMuted : InstantStyle.secondary), in: Capsule())
            .contentShape(Capsule())
            .opacity(isEnabled ? 1 : 0.45)
    }
}

/// Navigation rows keep their geometry while a subtle surface acknowledges touch.
struct RowPressStyle: ButtonStyle {
    var cornerRadius: CGFloat = AppRadii.md

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(configuration.isPressed ? InstantStyle.hover : .clear,
                        in: RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
    }
}

/// Secondary toolbar controls share color, selection and disabled feedback.
struct ToolbarButtonStyle: ButtonStyle {
    var selected = false
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(selected ? InstantStyle.ink : InstantStyle.icon)
            .background(selected || configuration.isPressed ? InstantStyle.hover : .clear,
                        in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
            .opacity(isEnabled ? 1 : 0.4)
    }
}

/// Floating header control: a 44 pt glass circle.
struct GlassCircleButtonStyle: ButtonStyle {
    var selected = false
    @Environment(\.isEnabled) private var isEnabled
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .foregroundStyle(selected ? InstantStyle.onForest : InstantStyle.iconStrong)
            .background {
                if selected { Circle().fill(InstantStyle.forest) }
            }
            .instantGlass(cornerRadius: 22)
            .clipShape(Circle())
            .opacity(isEnabled ? (configuration.isPressed ? 0.75 : 1) : 0.4)
    }
}

// Content cards use the shared card surface.
struct GlassCard<Content: View>: View {
    @ViewBuilder var content: Content
    var body: some View {
        content.padding(AppSpace.s5).frame(maxWidth: .infinity, alignment: .leading)
            .paperSurface()
    }
}

/// Header controls float as glass circles; `glass: false` keeps an inline icon button.
struct CircleButton: View {
    var symbol: String
    var label: String
    var selected = false
    var glass = true
    var action: () -> Void
    var body: some View {
        Button(action: action) {
            ImpoIcon(symbol, size: glass ? 19 : 20)
                .frame(width: 44, height: 44)
                .contentShape(Circle())
        }
        .modifier(CircleButtonStyling(selected: selected, glass: glass))
        .accessibilityLabel(label)
    }
}

/// Applies each style through `.buttonStyle` so its environment (enabled state) is installed.
private struct CircleButtonStyling: ViewModifier {
    var selected: Bool
    var glass: Bool
    func body(content: Content) -> some View {
        if glass { content.buttonStyle(GlassCircleButtonStyle(selected: selected)) }
        else { content.buttonStyle(ToolbarButtonStyle(selected: selected)) }
    }
}

/// The mockup's 60 pt toolbar: an optional glass back control, a centred title and
/// trailing glass controls. Tab pages pass no back action.
struct TopBar<Trailing: View>: View {
    var title: String
    var onBack: (() -> Void)?
    var backLabel = "Back"
    @ViewBuilder var trailing: Trailing
    var body: some View {
        ZStack {
            Text(title).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(1).truncationMode(.tail)
                .padding(.horizontal, 104)
                .accessibilityAddTraits(.isHeader)
            HStack(spacing: AppSpace.s2) {
                if let onBack { CircleButton(symbol: "arrow-left", label: backLabel, action: onBack) }
                Spacer(minLength: AppSpace.s2)
                trailing
            }
        }.padding(.horizontal, AppSpace.s4 + 2).frame(minHeight: AppLayout.headerHeight)
    }
}

extension TopBar where Trailing == EmptyView {
    init(title: String, onBack: (() -> Void)? = nil, backLabel: String = "Back") {
        self.init(title: title, onBack: onBack, backLabel: backLabel) { EmptyView() }
    }
}

/// Glass back control, centred title and optional trailing controls.
struct BackHeader<Trailing: View>: View {
    var title: String
    var onBack: () -> Void
    @ViewBuilder var trailing: Trailing
    var body: some View {
        TopBar(title: title, onBack: onBack) { trailing }
    }
}

extension BackHeader where Trailing == EmptyView {
    init(title: String, onBack: @escaping () -> Void) {
        self.init(title: title, onBack: onBack) { EmptyView() }
    }
}

/// Uppercase kicker above a group of rows or a page title.
struct SectionEyebrow: View {
    var text: String
    var body: some View {
        Text(text).textCase(.uppercase).font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted)
            .accessibilityLabel(text)
            .frame(maxWidth: .infinity, alignment: .leading)
            .accessibilityAddTraits(.isHeader)
    }
}

/// Page opening: optional eyebrow, a medium-weight title and a muted line.
struct PageHeading: View {
    var eyebrow: String?
    var title: String
    var subtitle: String?
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            if let eyebrow { SectionEyebrow(text: eyebrow).padding(.bottom, 2) }
            Text(title).font(AppFont.h1).foregroundStyle(InstantStyle.ink)
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if let subtitle {
                Text(subtitle).font(AppFont.body).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }.frame(maxWidth: .infinity, alignment: .leading).padding(.top, AppSpace.s1).padding(.bottom, AppSpace.s2)
    }
}

/// A small coloured dot and label for connection, run and device status.
struct StatusLine: View {
    enum Tone { case normal, attention, record, muted }
    var text: String
    var tone: Tone = .normal
    var body: some View {
        HStack(spacing: 7) {
            Circle().frame(width: 6, height: 6).accessibilityHidden(true)
            Text(text).font(AppFont.meta.weight(.medium)).fixedSize(horizontal: false, vertical: true)
        }.foregroundStyle(color)
    }
    private var color: Color {
        switch tone {
        case .normal: InstantStyle.forest
        case .attention: InstantStyle.attention
        case .record: InstantStyle.record
        case .muted: InstantStyle.muted
        }
    }
}

/// Icon, title, optional detail and a chevron; the row used by lists across the app.
struct ListRowLabel: View {
    var icon: String?
    var title: String
    var detail: String?
    var trailing: String? = "chevron.right"
    var destructive = false
    var body: some View {
        HStack(spacing: AppSpace.s3) {
            if let icon {
                ImpoIcon(icon, size: 19).frame(width: 24)
                    .foregroundStyle(destructive ? InstantStyle.destructive : InstantStyle.icon).accessibilityHidden(true)
            }
            VStack(alignment: .leading, spacing: 3) {
                Text(title).font(AppFont.rowTitle).foregroundStyle(destructive ? InstantStyle.destructive : InstantStyle.ink)
                    .fixedSize(horizontal: false, vertical: true)
                if let detail {
                    Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
            if let trailing { ImpoIcon(trailing, size: 14).foregroundStyle(InstantStyle.icon).accessibilityHidden(true) }
        }
        .multilineTextAlignment(.leading)
        .padding(AppSpace.s3).frame(minHeight: 56).contentShape(Rectangle())
    }
}

struct ScenarioIllustration: View {
    var symbol: String
    private var asset: String? {
        switch symbol {
        case "folder": "SceneWork"
        case "calendar.badge.clock": "SceneSchedule"
        case "dumbbell": "SceneHealth"
        case "chart.xyaxis.line": "SceneFinance"
        case "airplane.ticket": "SceneTravel"
        default: nil
        }
    }
    var body: some View {
        Group {
            if let asset { Image(asset).resizable().scaledToFit() }
            else {
                ImpoIcon(symbol, size: 27)

                    .foregroundStyle(InstantStyle.forest, InstantStyle.accent)
            }
        }.accessibilityHidden(true)
    }
}
