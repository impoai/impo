import SwiftUI

/// Product glyphs use the exact 24-point, two-unit Lucide vectors used on Web.
struct ImpoIcon: View {
    let name: String
    var size: CGFloat

    nonisolated init(_ name: String, size: CGFloat = 18) {
        self.name = name
        self.size = size
    }

    var body: some View {
        if name == "rewind" {
            FeatureMark(feature: .rewind, size: size)
        } else {
            Image("ImpoIcon-\(Self.assetName(name))")
                .renderingMode(.template)
                .resizable()
                .scaledToFit()
                .frame(width: size, height: size)
                .accessibilityLabel(Self.label(name))
        }
    }

    private static func assetName(_ name: String) -> String {
        guard let asset = ImpoIconNames.assets[name] else {
            assertionFailure("Unknown product icon: \(name)")
            return "circle-alert"
        }
        return asset
    }

    static func menuImage(named name: String) -> UIImage? {
        image(named: name == "arrowshape.turn.up.left" ? "quote" : name)
    }

    static func image(named name: String) -> UIImage? {
        if name == "rewind" { return UIImage(named: "RewindMark")?.withRenderingMode(.alwaysOriginal) }
        guard let asset = ImpoIconNames.assets[name] else { return nil }
        return UIImage(named: "ImpoIcon-\(asset)")?.withRenderingMode(.alwaysTemplate)
    }

    private static func label(_ name: String) -> String {
        let asset = assetName(name)
        let actions = ["x": String(localized: "Close"), "trash-2": String(localized: "Delete"), "plus": String(localized: "Add"), "square": String(localized: "Stop"), "chevron-left": String(localized: "Back"), "chevron-right": String(localized: "Next"), "refresh-cw": String(localized: "Refresh"), "ellipsis": String(localized: "More"), "arrow-up": String(localized: "Send")]
        return actions[asset] ?? asset.replacingOccurrences(of: "-", with: " ").capitalized
    }
}

struct ImpoLabel: View {
    let title: String
    let icon: String
    @ScaledMetric(relativeTo: .body) private var iconSize = 17.0

    nonisolated init(_ title: String, icon: String) {
        self.title = title
        self.icon = icon
    }

    var body: some View {
        Label { Text(title) } icon: { ImpoIcon(icon, size: iconSize).accessibilityHidden(true) }
    }
}
