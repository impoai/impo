import SwiftUI

/// One replace-in-place status line. The host owns protocol state, icons and branding.
public struct ManusActivitySummary<Icon: View, Indicator: View>: View {
    private let summary: String
    private let foreground: Color
    private let background: Color
    private let icon: Icon
    private let indicator: Indicator

    public init(summary: String, foreground: Color, background: Color,
                @ViewBuilder icon: () -> Icon, @ViewBuilder indicator: () -> Indicator) {
        self.summary = summary; self.foreground = foreground; self.background = background
        self.icon = icon(); self.indicator = indicator()
    }

    public var body: some View {
        HStack(spacing: ManusSpace.s2) {
            icon.frame(width: 24, height: 24).accessibilityHidden(true)
            Text(summary).manusText(ManusTypography.bodySmall)
                .lineLimit(1).truncationMode(.middle)
                .accessibilityIdentifier("reply.activity.summary")
            Spacer(minLength: ManusSpace.s2)
            indicator.accessibilityHidden(true)
        }
        .foregroundStyle(foreground)
        .padding(.horizontal, ManusSpace.s3).padding(.vertical, ManusSpace.s2)
        .frame(minHeight: ManusLayout.touchTarget)
        .background(background, in: RoundedRectangle(cornerRadius: ManusRadii.lg))
        .accessibilityElement(children: .combine).accessibilityLabel(summary)
    }
}
