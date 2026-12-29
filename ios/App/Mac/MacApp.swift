import SwiftUI
import UIKit

struct ImpoMacCommands: Commands {
    let settingsAvailable: Bool

    var body: some Commands {
        CommandGroup(replacing: .newItem) {}
        CommandGroup(replacing: .appSettings) {
            Button("Settings…") { NotificationCenter.default.post(name: .showImpoSettings, object: nil) }
                .keyboardShortcut(",", modifiers: .command)
                .disabled(!settingsAvailable)
        }
        CommandGroup(replacing: .help) {
            Button("Contact support") { MacLinks.open(MacLinks.supportMail) }
            Button("Discord support") { MacLinks.open(HelpAboutView.discordURL) }
            Divider()
            Button("Privacy Policy") { MacLinks.open(HelpAboutView.privacyURL) }
            Button("Terms of Service") { MacLinks.open(HelpAboutView.termsURL) }
        }
    }
}

@MainActor enum MacLinks {
    static var supportMail: URL? {
        var parts = URLComponents()
        parts.scheme = "mailto"
        parts.path = HelpAboutView.supportEmail
        parts.queryItems = [URLQueryItem(name: "subject", value: String(localized: "Impo support"))]
        return parts.url
    }

    static func open(_ url: URL?) {
        guard let url else { return }
        UIApplication.shared.open(url)
    }

    static func systemSettings(for url: URL) -> URL? {
        switch url.absoluteString {
        case UIApplication.openNotificationSettingsURLString:
            URL(string: "x-apple.systempreferences:com.apple.Notifications-Settings.extension?id=\(Bundle.main.bundleIdentifier ?? "ai.impo")")
        case UIApplication.openSettingsURLString:
            URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy")
        default:
            nil
        }
    }
}

enum MacWindow {
    static let defaultOnScreen = CGSize(width: 1080, height: 750)
    static let minimumOnScreen = CGSize(width: 440, height: 600)
    static let iPadIdiomScale: CGFloat = 0.77

    @MainActor static func sceneSize(onScreen size: CGSize) -> CGSize {
        let scale = UIDevice.current.userInterfaceIdiom == .mac ? 1 : iPadIdiomScale
        return CGSize(width: (size.width / scale).rounded(), height: (size.height / scale).rounded())
    }
}

@MainActor enum MacShare {
    static func present(_ items: [Any]) {
        guard let root = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first?.rootViewController else { return }
        var top = root
        while let next = top.presentedViewController { top = next }
        let controller = UIActivityViewController(activityItems: items, applicationActivities: nil)
        if let popover = controller.popoverPresentationController {
            popover.sourceView = top.view
            popover.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.midY, width: 0, height: 0)
            popover.permittedArrowDirections = []
        }
        top.present(controller, animated: true)
    }
}

struct MacWindowContent: ViewModifier {
    func body(content: Content) -> some View {
        content
            .background(MacSceneReader().frame(width: 0, height: 0).accessibilityHidden(true))
            .environment(\.openURL, OpenURLAction { url in
                MacLinks.systemSettings(for: url).map { .systemAction($0) } ?? .systemAction
            })
    }
}

private struct MacSceneReader: UIViewRepresentable {
    func makeUIView(context: Context) -> SceneView { SceneView() }
    func updateUIView(_ view: SceneView, context: Context) {}

    final class SceneView: UIView {
        override func didMoveToWindow() {
            super.didMoveToWindow()
            window?.windowScene?.sizeRestrictions?.minimumSize = MacWindow.sceneSize(onScreen: MacWindow.minimumOnScreen)
        }
    }
}

struct MacPhotoSearchUnavailable: View {
    var body: some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            ImpoIcon("image", size: 22).foregroundStyle(InstantStyle.iconStrong).accessibilityHidden(true)
            Text("Photo search isn't available on Mac yet. You can turn it on in Impo on your iPhone or iPad.", tableName: "Mac")
                .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
        .accessibilityIdentifier("mine.mac-unavailable")
    }
}
