import SwiftUI

enum ImpoAppearance: String, CaseIterable, Identifiable {
    case system, light, dark
    var id: String { rawValue }
    var title: String {
        switch self {
        case .system: String(localized: "System")
        case .light: String(localized: "Light")
        case .dark: String(localized: "Dark")
        }
    }
    var colorScheme: ColorScheme? {
        switch self { case .system: nil; case .light: .light; case .dark: .dark }
    }
}

/// Original brand colors stay independent of interface and button tints.
struct ImpoBrandMark: View {
    var size: CGFloat = 36
    var lift: CGFloat = 0
    var bodyLift: CGFloat = 0
    var monochrome: Color? = nil

    var body: some View {
        ZStack {
            layer("ImpoMarkBody").offset(y: bodyLift)
            layer("ImpoMarkDot").offset(y: lift)
        }
        .frame(width: size * 0.6, height: size)
        .accessibilityHidden(true)
    }

    private func layer(_ asset: String) -> some View {
        Image(asset).renderingMode(monochrome == nil ? .original : .template).resizable().scaledToFit()
            .foregroundStyle(monochrome ?? .primary)
    }
}

struct ImpoLoadingMark: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    var size: CGFloat = 36

    var body: some View {
        if reduceMotion || scenePhase != .active {
            ImpoBrandMark(size: size)
        } else {
            ImpoBrandMark(size: size)
                .phaseAnimator([false, true]) { _, lifted in
                    ImpoBrandMark(size: size, lift: lifted ? -size * 0.07 : 0,
                        bodyLift: lifted ? size * 0.02 : 0)
                } animation: { _ in .easeInOut(duration: 0.9) }
        }
    }
}

struct ImpoProgressStyle: ProgressViewStyle {
    @Environment(\.controlSize) private var controlSize
    private var size: CGFloat {
        switch controlSize { case .mini: 20; case .small: 24; case .large, .extraLarge: 48; default: 32 }
    }
    @ViewBuilder func makeBody(configuration: Configuration) -> some View {
        if let fraction = configuration.fractionCompleted {
            ProgressView(value: fraction).progressViewStyle(.linear)
        } else if let label = configuration.label {
            HStack(spacing: AppSpace.s3) {
                ImpoLoadingMark(size: size)
                label.foregroundStyle(InstantStyle.muted)
            }.accessibilityElement(children: .combine)
        } else {
            ImpoLoadingMark(size: size)
                .accessibilityElement(children: .ignore)
                .accessibilityLabel("Loading")
                .accessibilityAddTraits(.updatesFrequently)
        }
    }
}

struct AppearancePicker: View {
    @AppStorage("impo.appearance") private var appearance = ImpoAppearance.system
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Picker("Color theme", selection: $appearance) {
                ForEach(ImpoAppearance.allCases) { value in
                    Text(value.title).tag(value)
                }
            }
            .pickerStyle(.segmented)
            .accessibilityIdentifier("settings.appearance")
            Text("Choose a look for this device. System follows your device settings.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        }.padding(.vertical, AppSpace.s1)
    }
}
