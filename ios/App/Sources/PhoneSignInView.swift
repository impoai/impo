import SwiftUI

/// The login step's primary control: phone number, then the SMS code, in place.
struct PhoneSignInView: View {
    @State private var flow: PhoneSignInFlow
    @State private var region = PhoneNumbers.defaultRegion()
    @State private var national = ""
    @State private var code = ""

    init(baseURL: @escaping @MainActor () throws -> URL, onComplete: @escaping @MainActor () async throws -> Void) {
        _flow = State(initialValue: PhoneSignInFlow(service: ClerkPhoneSignInService(baseURL: baseURL), onComplete: onComplete))
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            switch flow.step {
            case .phone:
                PhoneNumberField(region: $region, national: $national, identifier: "auth.phone") { submitNumber() }
                action(String(localized: "Continue"), enabled: number != nil) { await flow.sendCode(to: number ?? "") }
            case .code, .complete:
                Text("Enter the code sent to \(String(describing: PhoneNumbers.display(flow.phoneNumber))).")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                PhoneCodeField(code: $code, identifier: "auth.phoneCode") { entered in
                    Task { await verify(entered) }
                }
                action(String(localized: "Verify"), enabled: code.count == 6 && flow.step == .code) { await verify(code) }
                HStack {
                    Button("Resend code") { Task { await flow.resend() } }
                        .accessibilityIdentifier("auth.phoneResend")
                    Spacer()
                    Button("Change number") { code = ""; flow.changeNumber() }
                }
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.forest).frame(minHeight: 44)
            }
            if let error = flow.error {
                Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.destructive)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("auth.phoneError")
            }
        }
        .disabled(flow.busy)
    }

    private var number: String? { PhoneNumberField.e164(region: region, national: national) }

    private func submitNumber() {
        guard let number else { return }
        Task { await flow.sendCode(to: number) }
    }

    private func verify(_ entered: String) async {
        guard flow.step == .code, !flow.busy else { return }
        await flow.verify(code: entered)
        if flow.error != nil { code = "" }
    }

    private func action(_ title: String, enabled: Bool, operation: @escaping @MainActor () async -> Void) -> some View {
        Button { Task { await operation() } } label: {
            HStack { if flow.busy { ProgressView().progressViewStyle(ImpoProgressStyle()) }; Text(title) }
        }
        .buttonStyle(PrimaryButtonStyle()).disabled(!enabled || flow.busy)
        .accessibilityIdentifier("auth.phoneSubmit")
    }
}
