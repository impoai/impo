import SwiftUI

/// "Add your phone number": shown once after sign-in (Not now saves the skip) or from Settings (Cancel saves nothing).
struct AddPhoneView: View {
    enum Origin { case prompt, settings }
    let origin: Origin
    var onClose: () -> Void = {}
    @Environment(\.dismiss) private var dismiss
    @State private var flow = AddPhoneFlow()
    @State private var region = PhoneNumbers.defaultRegion()
    @State private var national = ""
    @State private var code = ""

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    Text("Add your phone number").font(AppFont.h1).foregroundStyle(InstantStyle.ink)
                    switch flow.step {
                    case .phone:
                        Text("Sign in with it next time. We'll text you a code to confirm it.").foregroundStyle(InstantStyle.muted)
                        PhoneNumberField(region: $region, national: $national, identifier: "addPhone.number") {
                            if let number { Task { await flow.sendCode(to: number) } }
                        }
                        action(String(localized: "Send code"), enabled: number != nil) { await flow.sendCode(to: number ?? "") }
                    case .code:
                        Text("Enter the code sent to \(String(describing: PhoneNumbers.display(flow.pendingNumber))).")
                            .foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        PhoneCodeField(code: $code, identifier: "addPhone.code") { entered in Task { await verify(entered) } }
                        action(String(localized: "Confirm"), enabled: code.count == 6) { await verify(code) }
                        HStack {
                            Button("Resend code") { Task { await flow.resend() } }
                            Spacer()
                            Button("Change number") { code = ""; flow.changeNumber() }
                        }.font(AppFont.bodySmall).frame(minHeight: 44)
                    case .done:
                        ProgressView()
                    }
                    // The prompt's way out sits under the main button, where a skip is expected.
                    if origin == .prompt && flow.step != .done {
                        Button("Not now") { Task { await close(skipping: true) } }
                            .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                            .frame(maxWidth: .infinity, minHeight: 44)
                            .accessibilityIdentifier("addPhone.close")
                    }
                    if let error = flow.error {
                        Text(error).foregroundStyle(InstantStyle.destructive).font(AppFont.bodySmall)
                            .fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("addPhone.error")
                    }
                }
                .padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s6)
                .disabled(flow.busy)
            }
            .scrollDismissesKeyboard(.interactively)
            .background(InstantStyle.paper)
            .toolbar {
                if origin == .settings {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("Cancel") { Task { await close(skipping: false) } }
                            .disabled(flow.busy)
                            .accessibilityIdentifier("addPhone.close")
                    }
                }
            }
            .tint(InstantStyle.forest)
        }
        .interactiveDismissDisabled()
        .onChange(of: flow.step) { _, step in if step == .done { Task { await close(skipping: false) } } }
    }

    private var number: String? { PhoneNumberField.e164(region: region, national: national) }

    private func verify(_ entered: String) async {
        guard flow.step == .code, !flow.busy else { return }
        await flow.verify(code: entered)
        if flow.error != nil { code = "" }
    }

    private func close(skipping: Bool) async {
        if skipping { await flow.skip() }
        onClose()
        dismiss()
    }

    private func action(_ title: String, enabled: Bool, operation: @escaping @MainActor () async -> Void) -> some View {
        Button { Task { await operation() } } label: {
            HStack { if flow.busy { ProgressView().progressViewStyle(ImpoProgressStyle()) }; Text(title) }
        }
        .buttonStyle(PrimaryButtonStyle()).disabled(!enabled || flow.busy)
        .accessibilityIdentifier("addPhone.submit")
    }
}
