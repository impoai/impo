import SwiftUI
import InstantClient

/// The AI data disclosure (contracts/client-protocol.md, AI data consent; App Review Guidelines
/// 5.1.1(i) and 5.1.2(i)). The copy is the contract's `aiDisclosure`, word for word, except that iOS
/// has no Health connection and so leaves "Health records" out of the connections line, and records no
/// Rewind places (since 1.0 (273)) and so leaves "places" out of the Rewind line.
enum AIDisclosure {
    static let title = String(localized: "Allow AI processing?")
    static let intro = String(localized: "Impo is an AI agent. To answer you and to write your Moments posts, Rewind notes and memories, Impo sends your data to the AI services below. Nothing is sent until you allow it.")
    static let sent = [
        String(localized: "Your messages, voice messages, photos and files"),
        String(localized: "Rewind text and times if you enable automatic notes, earlier summary requests and earlier cloud Rewind recordings"),
        String(localized: "Your location, when a question depends on where you are"),
        String(localized: "Data you ask about from your connections, such as calendar events, reminders, contacts and email"),
        String(localized: "For Moments, about every four hours during the day: new email, events and other changes in the online apps you connect, such as Gmail and Google Calendar"),
        String(localized: "Your profile: name, languages, city, time zone, links and memories"),
        String(localized: "If you turn on Photo Recap: a text summary of what your photos show (counts, dates, cities, kinds of place, labels), never the photos"),
        String(localized: "In a group: your shared location and trail, and copies of the photos you share there, when someone in the group asks the group's agent"),
    ]
    static func recipients(language: String = InterfaceLanguage.current, bundle: Bundle = .main) -> [(name: String, role: String)] {
        let rebyte = ("Rebyte", String(localized: "runs Impo's agent and passes each request to the model that answers it.", bundle: bundle))
        let deepSeek = ("DeepSeek", String(localized: "answers your messages and writes your Moments posts and memories in Balanced mode. It also creates animated stickers in all modes.", bundle: bundle))
        let muse = ("Meta (Muse Video)", String(localized: "uses your prompt and any reference images you choose to make a video through Rebyte, only when you ask. Videos may include sound.", bundle: bundle))
        let google = String(localized: "Google (Gemini)", bundle: bundle)
        let anthropic = String(localized: "Anthropic (Claude)", bundle: bundle)
        let seedream = (String(localized: "ByteDance (Seedream)", bundle: bundle), String(localized: "makes images on the Free plan, through Rebyte.", bundle: bundle))
        let doubao = String(localized: "ByteDance (Doubao)", bundle: bundle)
        let openAI = ("OpenAI", String(localized: "tidies the text of voice input, writes and organizes memories, researches your profile, writes Rewind notes and prepares Photo Recap from text summaries.", bundle: bundle))
        if InterfaceLanguage.isChinese(language) {
            return [
                rebyte,
                deepSeek,
                muse,
                (google, String(localized: "transcribes voice messages and earlier cloud Rewinds, can turn dictation into text, powers Calls and Gadget Live, makes images on Impo Pro, reads replies aloud, indexes memories for search and summarizes chat branches.", bundle: bundle)),
                seedream,
                (doubao, String(localized: "turns dictation into text when selected or when used as a fallback.", bundle: bundle)),
                ("OpenAI", String(localized: "handles Pro requests, tidies the text of voice input, writes and organizes memories, researches your profile, writes Rewind notes and prepares Photo Recap from text summaries.", bundle: bundle)),
                (anthropic, String(localized: "can answer text requests passed to the agent from Calls or Gadget Live.", bundle: bundle)),
            ]
        }
        return [
            rebyte,
            deepSeek,
            muse,
            (anthropic, String(localized: "answers your messages and writes your Moments posts and memories by default in Power mode.", bundle: bundle)),
            (google, String(localized: "turns voice and earlier cloud Rewinds into text, talks with you in Calls and Gadget Live, makes images on Impo Pro, reads replies aloud and indexes memories for search.", bundle: bundle)),
            seedream,
            (doubao, String(localized: "turns voice into text when it is your voice input service (the default for Chinese).", bundle: bundle)),
            openAI,
            (String(localized: "Other models", bundle: bundle), String(localized: "only when an Impo Pro owner picks one in Power mode: OpenAI (GPT), Google (Gemini) or xAI (Grok), through Rebyte.", bundle: bundle)),
        ]
    }
    static let closing = String(localized: "Impo shares your data with them only to provide these features. You can withdraw in Settings > Privacy & AI data at any time; Impo then stops sending data.")
    static let privacyURL = URL(string: "https://impo.ai/privacy/#ai")!
}

/// The same consent, summed up for a person joining a Family; the full `AIDisclosure` stays one tap away.
enum FamilyConsentText {
    static let title = String(localized: "Impo uses AI")
    static func summary(_ family: String) -> String {
        String(localized: "When you allow AI, what you write, record and set up in \(family), your shared location and the photos you share there are sent to AI services, so the group's agent can answer and help.")
    }
    static func recipients(language: String = InterfaceLanguage.current, bundle: Bundle = .main) -> String {
        if InterfaceLanguage.isChinese(language) {
            return String(localized: "Rebyte runs the group's agent. DeepSeek handles Balanced mode. Impo selects the model for Pro. See the full disclosure for the services that receive your data.", bundle: bundle)
        }
        return String(localized: "Rebyte runs the group's agent with DeepSeek in Balanced mode and Anthropic (Claude) by default in Power mode. The full disclosure lists the other models and services.", bundle: bundle)
    }
    static let withdraw = String(localized: "This applies to your Impo account. You can withdraw in Settings at any time; Impo then stops sending data.")
}

/// The disclosure text, without actions.
struct AIDisclosureText: View {
    @Environment(\.openURL) private var openURL
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            ImpoIcon("shield-check", size: 24).foregroundStyle(InstantStyle.iconStrong)
            Text(AIDisclosure.title).font(AppFont.h2).accessibilityAddTraits(.isHeader)
            Text(AIDisclosure.intro).font(AppFont.body).fixedSize(horizontal: false, vertical: true)
            section(String(localized: "What is sent")) {
                ForEach(AIDisclosure.sent, id: \.self) { item in bullet(Text(item)) }
            }
            section(String(localized: "Who receives it")) {
                ForEach(AIDisclosure.recipients(), id: \.name) { item in bullet(Text("**\(item.name)** \(item.role)")) }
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
                Button(saving ? String(localized: "Saving…") : String(localized: "Allow")) { allow() }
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
            catch { saving = false; self.error = String(localized: "Couldn't save your choice. Check your connection and try again.") }
        }
    }
}

/// In place of the app while the account has not agreed: the disclosure first, then what is off and why.
struct AIConsentGate: View {
    @Environment(AppModel.self) private var model
    @State private var reviewing: Bool
    @State private var showSettings = false
    @State private var localRewind = false
    let allowAction: (() async throws -> Void)?

    init(initiallyReviewing: Bool = true, allowAction: (() async throws -> Void)? = nil) {
        _reviewing = State(initialValue: initiallyReviewing)
        self.allowAction = allowAction
    }

    var body: some View {
        Group {
            if reviewing {
                AIDisclosurePrompt(onNotNow: { reviewing = false }, allowAction: allowAction)
            } else {
                ZStack {
                    InstantBackground()
                    VStack(alignment: .leading, spacing: AppSpace.s4) {
                        Spacer()
                        DotMark(size: 15)
                        Text("AI is off").font(AppFont.h1).accessibilityAddTraits(.isHeader)
                        Text("Chat, Moments, memories and cloud summaries are off. You can use Rewind on this device.")
                            .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        Spacer()
                        if !model.familyOnly {
                            Button("Rewind") {
                                model.switchContext(to: nil)
                                localRewind = true
                            }.buttonStyle(SecondaryButtonStyle())
                        }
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
        .fullScreenCover(isPresented: $localRewind) { OfflineRewindPage() }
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
        SettingsPage(title: String(localized: "Privacy & AI data")) {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    Text(model.aiConsent == true ? String(localized: "Allowed. Impo sends your data to the AI services below to provide its features.") : String(localized: "Not allowed. Impo sends nothing to AI services, and its AI features are off."))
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
                        Button(saving ? String(localized: "Saving…") : String(localized: "Allow")) { save(true) }
                            .buttonStyle(PrimaryButtonStyle()).disabled(saving)
                            .accessibilityIdentifier("ai-consent.allow")
                    }
                    if model.rewindAvailable { RewindAudioSetting().padding(.top, AppSpace.s3) }
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Toggle(isOn: Binding(get: { UsageAnalytics.shared.enabled }, set: { UsageAnalytics.shared.setEnabled($0) })) {
                            HStack(spacing: AppSpace.s3) {
                                ImpoIcon("chart-column", size: 20).foregroundStyle(InstantStyle.icon).accessibilityHidden(true)
                                Text("Usage analytics").font(AppFont.rowTitle)
                            }
                        }.frame(minHeight: 44)
                            .accessibilityIdentifier("settings.analytics")
                            .accessibilityHint("Optional. Shares screen visits and basic device information, without chat content, recordings or account details.")
                        Text("Optional. Shares screen visits and basic device information, without chat content, recordings or account details.")
                            .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                            .accessibilityHidden(true)
                    }.padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s3).paperSurface()
                }
                .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8)
            }.scrollIndicators(.hidden)
        }
        .confirmationDialog("Withdraw AI processing?", isPresented: $confirmWithdraw, titleVisibility: .visible) {
            Button("Withdraw", role: .destructive) { save(false) }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Chat, Moments, memories and cloud summaries are off. You can use Rewind on this device.")
        }
    }

    private func save(_ allow: Bool) {
        saving = true; error = nil
        Task {
            do {
                try await model.setAIConsent(allow)
            } catch { self.error = String(localized: "Couldn't save your choice. Check your connection and try again.") }
            saving = false
        }
    }
}
