import SwiftUI
import InstantClient

/// Saved website logins the agent fills in the browser (contracts/vault.md).
/// Passwords are read only by the editor, kept in its state and dropped when it closes.
struct SavedLoginsView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Inside Settings → About you the tab bar already names it: no header and no back action.
    var embedded = false
    @State private var logins: [VaultLogin] = []
    @State private var loading = true
    @State private var error: String?
    @State private var editing: SavedLoginRoute?

    var body: some View {
        Group {
            if embedded { list } else {
                ZStack {
                    InstantBackground()
                    VStack(spacing: 0) {
                        BackHeader(title: "Saved logins", onBack: { dismiss() })
                        list
                    }
                }
            }
        }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .task(id: model.listeningScope) { await load() }
        .syncs([SyncResource.vault]) { await load() }
        .sheet(item: $editing) { route in
            SavedLoginEditor(loginID: route.loginID) { await load() }
        }
    }

    private var list: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s4) {
                if !embedded { PageHeading(title: "Saved logins") }
                Text("Your agent signs in to websites with these. It never sees your passwords.")
                    .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                FamilySpaceNote(text: FamilyText.loginsNote)
                if loading && logins.isEmpty {
                    ProgressView("Loading saved logins…")
                } else if let error {
                    Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.accent)
                    Button("Retry") { Task { await load() } }.buttonStyle(SecondaryButtonStyle())
                } else if logins.isEmpty {
                    Text("No saved logins").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                        .frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, AppSpace.s3)
                        .accessibilityIdentifier("vault.empty")
                } else {
                    VStack(spacing: 0) {
                        ForEach(logins) { login in
                            Button { editing = .edit(login.id) } label: {
                                ListRowLabel(icon: "lock", title: login.name,
                                             detail: [login.username, login.websites.first ?? ""].filter { !$0.isEmpty }.joined(separator: " · "))
                            }.buttonStyle(RowPressStyle(cornerRadius: AppRadii.md)).accessibilityIdentifier("vault.login.\(login.id)")
                        }
                    }
                }
                Button { editing = .new } label: { ImpoLabel("Add login", icon: "plus") }
                    .buttonStyle(PrimaryButtonStyle()).disabled(model.liveClient() == nil)
                    .accessibilityIdentifier("vault.add")
            }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4)
        }.scrollIndicators(.hidden)
    }

    @MainActor private func load() async {
        let scope = model.listeningScope
        guard let client = model.liveClient() else { loading = false; error = "Sign in to manage saved logins."; return }
        loading = true
        defer { if model.listeningScope == scope { loading = false } }
        do {
            let vault = try await client.vault()
            guard !Task.isCancelled, model.listeningScope == scope else { return }
            logins = vault.logins; error = vault.enabled ? nil : "Saved logins are not available yet."
        } catch {
            if !Task.isCancelled, model.listeningScope == scope { self.error = "Couldn't load your saved logins. Check your connection and try again." }
        }
    }
}

private enum SavedLoginRoute: Identifiable {
    case new, edit(String)
    var id: String { loginID ?? "new" }
    var loginID: String? { if case .edit(let id) = self { id } else { nil } }
}

private struct SavedLoginEditor: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let loginID: String?
    let onChange: () async -> Void
    @State private var draft = VaultLoginDraft()
    @State private var savedPassword: String?
    @State private var ready = false
    @State private var saving = false
    @State private var showPassword = false
    @State private var confirmDelete = false
    @State private var error: String?
    /// Reused across retries so a repeated create returns the same login.
    @State private var newID = UUID().uuidString.lowercased()

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    TextField("Name", text: $draft.name).accessibilityIdentifier("vault.name")
                    TextField("Username", text: $draft.username)
                        .textContentType(.username).textInputAutocapitalization(.never).autocorrectionDisabled()
                        .accessibilityIdentifier("vault.username")
                    HStack {
                        Group {
                            if showPassword { TextField("Password", text: $draft.password) } else { SecureField("Password", text: $draft.password) }
                        }.textContentType(.password).textInputAutocapitalization(.never).autocorrectionDisabled()
                            .accessibilityIdentifier("vault.password")
                        Button { showPassword.toggle() } label: {
                            ImpoIcon(showPassword ? "eye-off" : "eye").foregroundStyle(InstantStyle.muted)
                        }.buttonStyle(.plain).accessibilityLabel(showPassword ? "Hide password" : "Show password")
                    }
                }.listRowBackground(InstantStyle.paperElevated)
                Section {
                    ForEach(draft.websites.indices, id: \.self) { index in
                        HStack {
                            TextField("example.com", text: $draft.websites[index])
                                .keyboardType(.URL).textContentType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                                .accessibilityIdentifier("vault.website.\(index)")
                            if draft.websites.count > 1 {
                                Button { draft.websites.remove(at: index) } label: { ImpoIcon("trash-2", size: 16).foregroundStyle(InstantStyle.muted) }
                                    .buttonStyle(.plain).accessibilityLabel("Remove website")
                            }
                        }
                    }
                    if draft.websites.count < 10 {
                        Button { draft.websites.append("") } label: { ImpoLabel("Add a website", icon: "plus") }
                            .accessibilityIdentifier("vault.add-website")
                    }
                } header: { Text("Websites") } footer: {
                    Text("Your agent fills this login only on these websites and their subdomains.")
                }.listRowBackground(InstantStyle.paperElevated)
                if loginID != nil && ready {
                    Section {
                        Button("Delete login", role: .destructive) { confirmDelete = true }.foregroundStyle(.red).accessibilityIdentifier("vault.delete")
                    }.listRowBackground(InstantStyle.paperElevated)
                }
                if let error {
                    Section { Text(error).foregroundStyle(.red).accessibilityIdentifier("vault.error") }.listRowBackground(InstantStyle.paperElevated)
                }
                if !ready && error == nil { ProgressView("Loading login…") }
            }
            .disabled(saving || !ready)
            .scrollContentBackground(.hidden).background(InstantStyle.paper).foregroundStyle(InstantStyle.ink)
            .navigationTitle(loginID == nil ? "Add login" : "Edit login").navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(saving) }
                ToolbarItem(placement: .confirmationAction) {
                    Button(saving ? "Saving…" : "Save") { Task { await save() } }
                        .disabled(!ready || saving || !draft.isValid).accessibilityIdentifier("vault.save")
                }
            }
            .confirmationDialog("Delete this login?", isPresented: $confirmDelete, titleVisibility: .visible) {
                Button("Delete login", role: .destructive) { Task { await remove() } }
            } message: { Text("Your agent will no longer be able to sign in with it.") }
        }
        .tint(InstantStyle.forest).interactiveDismissDisabled(saving)
        .task { await load() }
        // The password lives only while this editor is open.
        .onDisappear { draft = VaultLoginDraft(); savedPassword = nil }
    }

    @MainActor private func load() async {
        guard let loginID else { ready = model.liveClient() != nil; if !ready { error = "Sign in to add logins." }; return }
        guard let client = model.liveClient() else { error = "Sign in to edit logins."; return }
        do {
            let login = try await client.vaultLogin(loginID)
            guard !Task.isCancelled else { return }
            draft = VaultLoginDraft(login); savedPassword = login.password; ready = true
        } catch {
            if !Task.isCancelled { self.error = "Couldn't load this login. Close and try again." }
        }
    }

    @MainActor private func save() async {
        guard draft.isValid, !saving, let client = model.liveClient() else { return }
        saving = true; error = nil
        defer { saving = false }
        do {
            let input = draft.input(savedPassword: savedPassword)
            if let loginID { _ = try await client.updateVaultLogin(loginID, input) } else { _ = try await client.createVaultLogin(id: newID, input) }
            await onChange(); dismiss()
        } catch { self.error = Self.message(error, fallback: "Couldn't save. Check your connection and try again.") }
    }

    @MainActor private func remove() async {
        guard let loginID, let client = model.liveClient() else { return }
        saving = true; error = nil
        defer { saving = false }
        do { try await client.deleteVaultLogin(loginID); await onChange(); dismiss() }
        catch { self.error = Self.message(error, fallback: "Couldn't delete. Check your connection and try again.") }
    }

    private static func message(_ error: Error, fallback: String) -> String {
        if let api = error as? InstantAPIError, api.code == "invalid_vault_login" { return api.message }
        return fallback
    }
}
