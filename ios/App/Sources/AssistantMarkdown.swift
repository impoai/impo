import SwiftUI
import ImpoMarkdown

/// One native text document keeps selection continuous across all rendered blocks.
struct AssistantMarkdown: View {
    let text: String
    var actions: MarkdownMessageActions? = nil
    @State private var selecting = false
    @State private var layoutID = UUID().uuidString
    @ScaledMetric(relativeTo: .body) private var bodySize: CGFloat = 16

    var body: some View {
        RenderedResponse(text)
            .markdownMessageActions(actions)
            .markdownTheme(ResponseTypography.theme(bodySize: bodySize))
            .markdownSelectionColor(InstantStyle.forest)
            .markdownTaskListItemToggleEnabled(false)
            .onMarkdownSelectionChanged { selecting = $0 }
            .preference(key: ResponseSelectionActiveKey.self, value: selecting)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background {
                GeometryReader { geometry in
                    Color.clear.preference(key: ConversationLayoutRevisionKey.self,
                        value: [layoutID: Int(geometry.size.height.rounded(.up))])
                }
            }
    }
}

/// Chat and tasks share a reading column and quiet, right-aligned user messages.
enum ConversationStyle {
    static let pageInset: CGFloat = AppLayout.pageInset
    static let readingWidth: CGFloat = 768
    static let rowGap: CGFloat = AppSpace.s2
    static let replyGap: CGFloat = AppLayout.replyGap
    static let turnGap: CGFloat = AppLayout.turnGap
}

/// The agent's mark and name at the start of each reply run.
struct ConversationAssistantLabel: View {
    @Environment(AppModel.self) private var model
    var body: some View {
        HStack(spacing: AppSpace.s2) {
            AssistantAvatar(index: model.avatarIndex, size: 22)
            Text(model.assistantName).font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.ink).lineLimit(1)
        }.accessibilityHidden(true)
    }
}

struct ConversationUserMessage: View {
    let text: String
    var body: some View {
        HStack(spacing: 0) {
            Spacer(minLength: 40)
            Text(text).font(AppFont.bodySmall)
                .fixedSize(horizontal: false, vertical: true)
                .padding(.horizontal, 17).padding(.vertical, 13)
                .background(InstantStyle.secondary, in: UnevenRoundedRectangle(topLeadingRadius: 21, bottomLeadingRadius: 21,
                                                                                bottomTrailingRadius: 5, topTrailingRadius: 21, style: .continuous))
                .textSelection(.enabled)
        }.frame(maxWidth: .infinity, alignment: .trailing)
    }
}

/// Shared with renderer tests so acceptance checks exercise the production theme.
enum ResponseTypography {
    static func theme(bodySize: CGFloat) -> MarkdownTheme {
        let scale = bodySize / 16
        let leading = ceil(bodySize * 1.65)
        return MarkdownTheme {
            Paragraph().fontSize(bodySize).lineHeight(leading).marginBottom(16 * scale).foregroundStyle(InstantStyle.ink)
            Heading(1).fontSize(21 * scale, weight: .medium).lineHeight(28 * scale).marginTop(8 * scale).marginBottom(12 * scale).foregroundStyle(InstantStyle.ink)
            Heading(2).fontSize(19 * scale, weight: .medium).lineHeight(26 * scale).marginTop(8 * scale).marginBottom(12 * scale).foregroundStyle(InstantStyle.ink)
            Heading(3).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.ink)
            Heading(4).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.ink)
            Heading(5).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.ink)
            Heading(6).fontSize(17 * scale, weight: .medium).lineHeight(23 * scale).marginTop(8 * scale).marginBottom(10 * scale).foregroundStyle(InstantStyle.muted)
            ImpoMarkdown.Link().foregroundStyle(InstantStyle.link)
            ImpoMarkdown.List().fontSize(bodySize).foregroundStyle(InstantStyle.ink)
                .bulletColor(InstantStyle.muted).markerColor(InstantStyle.muted)
                .lineHeight(leading).itemSpacing(8 * scale).marginBottom(16 * scale)
                .marginLeft(22 * scale).gapWidth(8 * scale).markerMinWidth(18 * scale)
            Blockquote().fontSize(bodySize).foregroundStyle(InstantStyle.muted).borderColor(InstantStyle.borderStrong)
                .gapWidth(12 * scale).background(.clear).lineHeight(leading).marginBottom(16 * scale)
            Code().foregroundStyle(InstantStyle.ink).background(InstantStyle.secondary)
            CodeBlock().fontSize(14 * scale).lineHeight(21 * scale).marginBottom(16 * scale).foregroundStyle(InstantStyle.ink)
                .background(InstantStyle.paperElevated).borderColor(InstantStyle.border).borderWidth(1).padding(12).cornerRadius(10)
            ImpoMarkdown.Table().fontSize(14 * scale).lineHeight(21 * scale).foregroundStyle(InstantStyle.ink).headerTextColor(InstantStyle.ink)
                .headerBackground(InstantStyle.secondary).rowOddBackground(InstantStyle.secondary.opacity(0.35))
                .borderColor(InstantStyle.border).borderWidth(0.7).cornerRadius(8).cellPaddingVertical(8 * scale).marginBottom(16 * scale)
            MathBlock().fontSize(bodySize).foregroundStyle(InstantStyle.ink).background(.clear).padding(8).textAlignment(.leading)
            ThematicBreak().color(InstantStyle.border)
        }
    }
}

extension AttributedString {
    /// A link to a Sandbox path or another non-web destination cannot open on the device
    /// (delivered files appear as cards instead), so it keeps only its text.
    func webLinksOnly() -> AttributedString {
        var copy = self
        let local = copy.runs.compactMap { run -> Range<AttributedString.Index>? in
            guard let url = run.link else { return nil }
            return ["http", "https", "mailto", "tel"].contains(url.scheme?.lowercased() ?? "") ? nil : run.range
        }
        for range in local { copy[range].link = nil }
        return copy
    }
}
