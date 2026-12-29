import InstantClient
import SwiftUI
import UIKit

struct FullMessageView: View {
    let text: String
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var contact: MessageContact?
    @State private var copied = false

    var body: some View {
        NavigationStack {
            FullMessageText(text: text) { link in
                if link.kind == .url, let url = URL(string: link.href) { openURL(url) } else { contact = MessageContact(link) }
            }
            .ignoresSafeArea(edges: .bottom)
            .background(InstantStyle.paper)
            .navigationTitle("Message")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Close") { dismiss() }.accessibilityIdentifier("message.full.close")
                }
                ToolbarItem(placement: .primaryAction) {
                    Button(copied ? "Copied" : "Copy") {
                        UIPasteboard.general.string = text
                        copied = true
                    }
                    .accessibilityIdentifier("message.full.copy")
                }
            }
        }
        .modifier(MessageContactDialog(contact: $contact))
    }
}

struct FullMessageText: UIViewRepresentable {
    let text: String
    let open: (MessageLink) -> Void

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> UITextView {
        let view = UITextView()
        view.isEditable = false
        view.backgroundColor = .clear
        view.alwaysBounceVertical = true
        view.adjustsFontForContentSizeCategory = true
        view.textContainerInset = UIEdgeInsets(top: 16, left: 15, bottom: 40, right: 15)
        view.delegate = context.coordinator
        view.accessibilityIdentifier = "message.full.text"
        return view
    }

    func updateUIView(_ view: UITextView, context: Context) {
        context.coordinator.open = open
        guard context.coordinator.text != text else { return }
        context.coordinator.text = text
        context.coordinator.links = MessageLinks.find(text)
        view.linkTextAttributes = [.foregroundColor: UIColor(InstantStyle.link), .underlineStyle: NSUnderlineStyle.single.rawValue]
        view.attributedText = Self.styled(text, links: context.coordinator.links)
    }

    static func styled(_ text: String, links: [MessageLink]) -> NSAttributedString {
        let paragraph = NSMutableParagraphStyle()
        paragraph.lineSpacing = ChatType.text.leading
        let font = UIFontMetrics(forTextStyle: .body).scaledFont(for: .systemFont(ofSize: ChatType.text.size))
        let value = NSMutableAttributedString(string: text, attributes: [
            .font: font, .foregroundColor: UIColor(InstantStyle.ink), .paragraphStyle: paragraph,
        ])
        for link in links {
            guard let url = URL(string: link.href) else { continue }
            value.addAttribute(.link, value: url, range: NSRange(location: link.start, length: link.end - link.start))
        }
        return value
    }

    final class Coordinator: NSObject, UITextViewDelegate {
        var text: String?
        var links: [MessageLink] = []
        var open: (MessageLink) -> Void = { _ in }

        func textView(_ textView: UITextView, primaryActionFor textItem: UITextItem, defaultAction: UIAction) -> UIAction? {
            guard let link = links.first(where: { $0.start == textItem.range.location }) else { return defaultAction }
            return UIAction { [open] _ in open(link) }
        }
    }
}
