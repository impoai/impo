import InstantClient
import SwiftUI

struct RequiredAccountNameView: View {
    @Environment(AppModel.self) private var app
    var onSaved: @MainActor () async -> Void = {}
    @State private var draft: String?
    @State private var saving = false
    @State private var error: String?
    @FocusState private var focused: Bool

    private var name: Binding<String> {
        Binding(get: { draft ?? app.signInName }, set: { draft = $0; error = nil })
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                Text("What should people call you?").font(AppFont.h1).accessibilityAddTraits(.isHeader)
                Text("Your name shows to the people in your groups and to \(app.assistantName). You can change it later in Settings → Account.")
                    .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                TextField(String(localized: "person.name", defaultValue: "Name"), text: name)
                    .textContentType(.name).textInputAutocapitalization(.words).submitLabel(.continue)
                    .focused($focused).onSubmit { save() }
                    .padding(.horizontal, AppSpace.s3).frame(minHeight: 52).fieldSurface(focused: focused)
                    .disabled(saving).accessibilityIdentifier("account.requiredName")
                if name.wrappedValue.trimmingCharacters(in: .whitespacesAndNewlines).utf16.count > AccountNameRules.limit {
                    Text("Use 100 characters or fewer.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.destructive)
                }
                if let error { StatusLine(text: error, tone: .attention) }
                Button(saving ? String(localized: "Saving…") : error == nil ? String(localized: "Continue") : String(localized: "Try again"), action: save)
                    .buttonStyle(PrimaryButtonStyle())
                    .disabled(saving || AccountNameRules.validName(name.wrappedValue) == nil)
            }
            .fixedSize(horizontal: false, vertical: true)
            .padding(AppLayout.pageInset).padding(.top, AppSpace.s5)
            .frame(maxWidth: 560, alignment: .leading).frame(maxWidth: .infinity)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(InstantStyle.paper.ignoresSafeArea())
    }

    private func save() {
        guard !saving, let value = AccountNameRules.validName(name.wrappedValue) else { return }
        saving = true
        error = nil
        focused = false
        Task {
            defer { saving = false }
            do {
                try await app.saveAccountName(value)
                await onSaved()
            } catch is CancellationError {
            } catch {
                self.error = String(localized: "Couldn't save your name. Please try again.")
            }
        }
    }
}
