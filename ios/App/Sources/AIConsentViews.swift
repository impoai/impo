import SwiftUI

/// The AI data disclosure (contracts/client-protocol.md, AI data consent; App Review Guidelines
/// 5.1.1(i) and 5.1.2(i)). The copy is the contract's `aiDisclosure`, word for word, except that iOS
/// has no Health connection and so leaves "Health records" out of the connections line, and records no
/// Rewind places (since 1.0 (273)) and so leaves "places" out of the Rewind line.
enum AIDisclosure {
    static let title = "Allow AI processing?"
    static let intro = "Impo is an AI agent. To answer you and to write your Moments posts, Rewind notes and memories, Impo sends your data to the AI services below. Nothing is sent until you allow it."
    static let sent = [
        "Your messages, voice messages, photos and files",
        "Rewind recordings and their transcripts",
        "Your location, when a question depends on where you are",
        "Data you ask about from your connections, such as calendar events, reminders, contacts and email",
        "For Moments, about every four hours during the day: new email, events and other changes in the online apps you connect, such as Gmail and Google Calendar",
        "Your profile: name, languages, city, time zone, links and memories",
        "If you turn on Photo Recap: a text summary of what your photos show (counts, dates, cities, kinds of place, labels), never the photos",
        "In a group: your shared location and trail, and copies of the photos you share there, when someone in the group asks the group's agent",
    ]
    static let recipients: [(name: String, role: String)] = [
        ("Rebyte", "runs Impo's agent and passes each request to the model that answers it."),
        ("DeepSeek", "answers and writes your Moments posts and memories in Balanced mode."),
        ("Anthropic (Claude)", "does the same in Power mode."),
        ("Google (Gemini)", "turns voice and Rewinds into text, talks with you in Calls and Gadget Live, writes Rewind notes, makes images on Impo Pro, reads replies aloud and indexes memories for search."),
        ("ByteDance (Seedream)", "makes images on the Free plan, through Rebyte."),
        ("ByteDance (Doubao)", "turns voice into text when it is your voice input service (the default for Chinese)."),
        ("Other models", "only when an Impo Pro owner picks one in Power mode: OpenAI (GPT), Google (Gemini), xAI (Grok), Zhipu (GLM), Alibaba (Qwen) or Moonshot (Kimi), through Rebyte."),
    ]
    static let closing = "Impo shares your data with them only to provide these features. You can withdraw in Settings > Privacy & AI data at any time; Impo then stops sending data."
    static let privacyURL = URL(string: "https://impo.ai/privacy/#ai")!
}

/// The same consent, summed up for a person joining a Family; the full `AIDisclosure` stays one tap away.
enum FamilyConsentText {
    static let title = "Impo uses AI"
    static func summary(_ family: String) -> String {
        "When you allow AI, what you write, record and set up in \(family), your shared location and the photos you share there are sent to AI services, so the group's agent can answer and help."
    }
    static let recipients = "They go to the services that run Impo's agent: Rebyte, with DeepSeek, Anthropic (Claude) and Google (Gemini)."
    static let withdraw = "This applies to your Impo account. You can withdraw in Settings at any time; Impo then stops sending data."
}

/// The disclosure text, without actions.
struct AIDisclosureText: View {
    @Environment(\.openURL) private var openURL
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            ImpoIcon("shield-check", size: 24).foregroundStyle(InstantStyle.iconStrong)
            Text(AIDisclosure.title).font(AppFont.h2).accessibilityAddTraits(.isHeader)
            Text(AIDisclosure.intro).font(AppFont.body).fixedSize(horizontal: false, vertical: true)
            section("What is sent") {
                ForEach(AIDisclosure.sent, id: \.self) { item in bullet(Text(item)) }
            }
            section("Who receives it") {
                ForEach(AIDisclosure.recipients, id: \.name) { item in bullet(Text("**\(item.name)** \(item.role)")) }
            }
            Text(AIDisclosure.closing).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            Button("Read the privacy policy") { openURL(AIDisclosure.privacyURL) }
                .buttonStyle(TextButtonStyle()).fixedSize()
                .accessibilityIdentifier("ai-consent.privacy")
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .foregroundStyle(InstantStyle.ink)
    }

    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text(title).font(AppFont.rowTitle).accessibilityAddTraits(.isHeader)
            content()
        }
    }

    private func bullet(_ text: Text) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
            Text("•").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).accessibilityHidden(true)
            text.font(AppFont.bodySmall).fixedSize(horizontal: false, vertical: true)
        }
    }
}

/// The disclosure with Allow and Not now: onboarding's first step and the gate for an account that has not agreed.
struct AIDisclosurePrompt: View {
    @Environment(AppModel.self) private var model
    var onAllowed: () -> Void = {}
    var onNotNow: () -> Void
    var allowAction: (() async throws -> Void)?
    @State private var saving = false
    @State private var error: String?

    var body: some View {
        ZStack {
            InstantStyle.paper.ignoresSafeArea()
            VStack(spacing: AppSpace.s3) {
                ScrollView {
                    AIDisclosureText()
                        .padding(AppSpace.s5).paperSurface()
                        .padding(.horizontal, 2).padding(.vertical, AppSpace.s2)
                }.scrollIndicators(.visible)
                if let error {
                    Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.destructive)
                        .frame(maxWidth: .infinity, alignment: .leading).accessibilityIdentifier("ai-consent.error")
                }
                Button(saving ? "Saving…" : "Allow") { allow() }
                    .buttonStyle(PrimaryButtonStyle()).disabled(saving)
                    .accessibilityIdentifier("onboarding.agree")
                Button("Not now") { onNotNow() }
                    .buttonStyle(TextButtonStyle()).disabled(saving)
                    .accessibilityIdentifier("ai-consent.not-now")
            }
            .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s5).padding(.bottom, AppSpace.s3)
        }
        .foregroundStyle(InstantStyle.ink)
    }

    private func allow() {
        saving = true; error = nil
        Task {
            do {
                if let allowAction { try await allowAction() } else { try await model.setAIConsent(true) }
                saving = false; onAllowed()
            }
            catch is CancellationError { saving = false }
            catch { saving = false; self.error = "Couldn't save your choice. Check your connection and try again." }
        }
    }
}

/// In place of the app while the account has not agreed: the disclosure first, then what is off and why.
struct AIConsentGate: View {
    @Environment(AppModel.self) private var model
    @State private var reviewing = true
    @State private var showSettings = false

    var body: some View {
        Group {
            if reviewing {
                AIDisclosurePrompt(onNotNow: { reviewing = false })
            } else {
                ZStack {
                    InstantBackground()
                    VStack(alignment: .leading, spacing: AppSpace.s4) {
                        Spacer()
                        DotMark(size: 15)
                        Text("AI is off").font(AppFont.h1).accessibilityAddTraits(.isHeader)
                        Text("Impo's chat, Rewind, Moments and memories need AI services to work, so they stay off until you allow AI processing. Your account and data are kept. In Settings you can manage your account, sign out or delete it.")
                            .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        Spacer()
                        Button("Review") { reviewing = true }
                            .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("ai-consent.review")
                        Button("Settings") { showSettings = true }
                            .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("ai-consent.settings")
                    }
                    .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s5)
                }
                .foregroundStyle(InstantStyle.ink)
            }
        }
        .fullScreenCover(isPresented: $showSettings) { SettingsView { showSettings = false } }
    }
}

/// Settings > Privacy & AI data: the disclosure, the account's choice, and Allow or Withdraw.
struct AIDataSharingView: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.openURL) private var openURL
    @State private var confirmWithdraw = false
    @State private var saving = false
    @State private var error: String?

    var body: some View {
        SettingsPage(title: "Privacy & AI data") {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    Text(model.aiConsent == true ? "Allowed. Impo sends your data to the AI services below to provide its features." : "Not allowed. Impo sends nothing to AI services, and its AI features are off.")
                        .font(AppFont.body).fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("ai-consent.state")
                    Text("AI data sharing").font(AppFont.rowTitle)
                    AIDisclosureText().padding(AppSpace.s5).paperSurface()
                    Link("Privacy Policy", destination: HelpAboutView.privacyURL)
                    if let error { Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.destructive) }
                    if model.aiConsent == true {
                        Button("Withdraw") { confirmWithdraw = true }
                            .buttonStyle(SecondaryButtonStyle()).disabled(saving)
                            .accessibilityIdentifier("ai-consent.withdraw")
                    } else {
                        Button(saving ? "Saving…" : "Allow") { save(true) }
                            .buttonStyle(PrimaryButtonStyle()).disabled(saving)
                            .accessibilityIdentifier("ai-consent.allow")
                    }
                }
                .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8)
            }.scrollIndicators(.hidden)
        }
        .confirmationDialog("Withdraw AI processing?", isPresented: $confirmWithdraw, titleVisibility: .visible) {
            Button("Withdraw", role: .destructive) { save(false) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Impo stops sending your data to AI services. Chat, Rewind, Moments and memories turn off, and an active Rewind stops. Your account and data are kept.")
        }
    }

    private func save(_ allow: Bool) {
        saving = true; error = nil
        Task {
            do {
                if !allow, listening.isRecording { listening.stop(reason: "AI processing withdrawn") }
                try await model.setAIConsent(allow)
            } catch { self.error = "Couldn't save your choice. Check your connection and try again." }
            saving = false
        }
    }
}
