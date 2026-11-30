import SwiftUI
import InstantClient

/// Account response preferences (contracts/custom-instructions.md), as one section of a Form:
/// Settings → Agent → Custom instructions.
struct CustomInstructionsSection: View {
    @Environment(AppModel.self) private var model
    var title = "Custom instructions"
    @State private var draft = ""
    @State private var baseline: String?
    @State private var loading = true
    @State private var saving = false
    @State private var error: String?
    @State private var saved = false

    private var clean: String { draft.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var valid: Bool { clean.utf16.count <= 4000 && !clean.contains("\0") }

    var body: some View {
        Section {
            Text("Tell your agent how you like responses to be written. These preferences sync across your devices and apply to new replies, Moments posts and Rewind summaries.")
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                // One row carries the loading, so it runs once (a Section's modifiers reach every row).
                .task(id: model.listeningScope) { await load() }
                .onChange(of: draft) { _, _ in if draft != baseline { saved = false } }
            if loading {
                ProgressView("Loading instructions…")
            } else if baseline != nil {
                TextEditor(text: $draft)
                    .font(AppFont.body).scrollContentBackground(.hidden)
                    .frame(minHeight: 160)
                    .overlay(alignment: .topLeading) {
                        if draft.isEmpty {
                            Text("Lead with the conclusion. Distinguish facts from assumptions. State uncertainty clearly.")
                                .font(AppFont.body).foregroundStyle(InstantStyle.tertiary).padding(.top, 8).padding(.leading, 5).allowsHitTesting(false)
                        }
                    }
                    .accessibilityLabel("Custom instructions")
                    .accessibilityIdentifier("custom-instructions.text")
                    .disabled(saving)
                VStack(alignment: .leading, spacing: AppSpace.s1) {
                    Text("\(clean.utf16.count) / 4,000 characters").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    if !valid { Text("Use at most 4,000 characters and remove null characters.").font(AppFont.meta).foregroundStyle(InstantStyle.accent) }
                    Text("Your current request takes priority. Changes apply when the next reply starts. Clear the text and save to use the default style.")
                        .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
                Button(saving ? "Saving…" : "Save") { Task { await save() } }
                    .disabled(saving || !valid || clean == baseline)
                    .accessibilityIdentifier("custom-instructions.save")
                Button("Clear") { draft = ""; saved = false }
                    .disabled(saving || draft.isEmpty)
                if saved { Text("Saved").font(AppFont.meta).accessibilityIdentifier("custom-instructions.saved") }
            }
            if let error {
                Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.accent)
                if baseline == nil { Button("Retry") { Task { await load() } } }
            }
        } header: { SectionEyebrow(text: title) }
        .listRowBackground(InstantStyle.paperElevated)
    }

    @MainActor private func load() async {
        loading = true; baseline = nil; draft = ""; error = nil; saved = false
        let scope = model.listeningScope
        defer { if model.listeningScope == scope { loading = false } }
        guard let client = model.liveClient() else { error = "Connect to your account to edit custom instructions."; return }
        do {
            let profile = try await client.profile()
            guard !Task.isCancelled, model.listeningScope == scope else { return }
            guard let value = profile.customInstructions else { error = "Custom instructions are not available on this server yet."; return }
            baseline = value; draft = value
        } catch {
            if !Task.isCancelled, model.listeningScope == scope { self.error = error.localizedDescription }
        }
    }

    @MainActor private func save() async {
        guard valid, let client = model.liveClient() else { return }
        let scope = model.listeningScope, value = clean
        saving = true; error = nil; saved = false
        defer { saving = false }
        do {
            let profile = try await client.updateProfile(customInstructions: value)
            guard !Task.isCancelled, model.listeningScope == scope else { return }
            guard profile.customInstructions == value else { error = "Your instructions were not saved. Please try again."; return }
            baseline = value; draft = value; saved = true
        } catch {
            if !Task.isCancelled, model.listeningScope == scope { self.error = error.localizedDescription }
        }
    }
}

#if DEBUG
/// `--custom-instructions-fixture`: the section on its own, for a hand check.
struct CustomInstructionsView: View {
    var body: some View {
        NavigationStack {
            Form { CustomInstructionsSection() }
                .scrollContentBackground(.hidden).background(InstantStyle.paper).tint(InstantStyle.forest)
                .foregroundStyle(InstantStyle.ink)
        }
    }
}
#endif
