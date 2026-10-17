import SwiftUI
import InstantClient
import PhotosUI

struct OnboardingView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.openURL) private var openURL
    @State private var showingConsent = false
    @State private var waitlisted = false
    @State private var selectedService: OnboardingService?
    @State private var selectedApp: OnboardingApp?
    @State private var nameDraft = ""
    @State private var introduction = ""
    @State private var photoSelection: PhotosPickerItem?
    @State private var photoData: Data?
    @State private var styleOffset = 0
    @State private var authError: String?
    @State private var isAuthenticating = false
    @State private var showingPasswordSignIn = false
    @FocusState private var nameFocused: Bool

    private let introText = "Hey, there you are.\n\nWe should probably introduce ourselves."

    var body: some View {
        ZStack {
            InstantBackground().ignoresSafeArea()
            Group {
                switch model.onboardingStep {
                case 0: welcome
                case 1: login
                case 2: connections
                case 3: intro
                case 4: name
                default: avatar
                }
            }
            .foregroundStyle(InstantStyle.ink)
            .accessibilityHidden(showingConsent || selectedService != nil)
            // Steps 2–5 have a Back button to the previous step; the edge swipe does the same.
            .swipeBack(enabled: (2...5).contains(model.onboardingStep) && !showingConsent && selectedService == nil) {
                advance(to: model.onboardingStep - 1)
            }

            if showingConsent { consentOverlay }
        }
        .sheet(item: $selectedService) { service in permissionSheet(service) }
        .sheet(isPresented: $showingPasswordSignIn) {
            PasswordSignInView {
                try model.finishPasswordSignIn()
                if await model.restoreAccountProfile() { return }
                showingConsent = true
            }
        }
        .onChange(of: photoSelection) { _, selection in
            Task {
                guard let data = try? await selection?.loadTransferable(type: Data.self),
                      UIImage(data: data) != nil else { return }
                photoData = data
                UserDefaults.standard.set(data, forKey: "instant.avatarPhoto")
                model.avatarIndex = 6
                model.persistProfile()
            }
        }
    }

    private func advance(to step: Int) {
        nameFocused = false
        withAnimation(reduceMotion ? nil : .easeInOut(duration: 0.22)) {
            model.onboardingStep = step
        }
    }

    /// Keep the reference layout when it fits; allow the same content to scroll
    /// on shorter phones and while the native keyboard reduces the viewport.
    private func fittingPage<Content: View>(@ViewBuilder content: @escaping () -> Content) -> some View {
        GeometryReader { viewport in
            ScrollView {
                content()
                    .frame(maxWidth: .infinity, minHeight: viewport.size.height, alignment: .top)
            }
            .scrollIndicators(.hidden)
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)
        }
    }

    /// The component study's launch cover: warm paper, the original mark, a wordmark and
    /// the slogan over frosted water. "Let's begin" continues to sign-in, as before.
    private var welcome: some View {
        ZStack {
            LaunchCoverArt().ignoresSafeArea()
            VStack(alignment: .leading, spacing: 9) {
                Spacer(minLength: 0)
                Text("A proactive agent,\nalways around you.")
                    .font(.system(size: 31)).tracking(-0.035 * 31).lineSpacing(5)
                    .foregroundStyle(LaunchCoverStyle.onWater)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityLabel("A proactive agent, always around you.")
                Capsule().fill(LaunchCoverStyle.rule).frame(width: 36, height: 2).accessibilityHidden(true)
                Button("Let's begin") { advance(to: 1) }
                    .buttonStyle(LaunchCoverButtonStyle())
                    .padding(.top, 28)
                    .accessibilityIdentifier("onboarding.begin")
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
            .padding(.leading, 30).padding(.trailing, 24).padding(.bottom, 16)
        }
    }

    private var login: some View {
        fittingPage {
            VStack(alignment: .leading, spacing: 0) {
                Spacer(minLength: 24)
                DotMark(vertical: true, size: 14)
                    .frame(width: 64, height: 64)
                    .background(InstantStyle.paperElevated, in: RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
                    .overlay(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous).strokeBorder(InstantStyle.border, lineWidth: 1))
                    .padding(.bottom, 28)
                Text("Let's begin")
                    .font(AppFont.display)
                    .foregroundStyle(InstantStyle.ink)
                Spacer(minLength: 42)
                VStack(spacing: 12) {
                    loginButton("Continue with Apple", brand: .apple, identifier: "onboarding.login.apple")
                    loginButton("Continue with Google", brand: .google, identifier: "onboarding.login")
                    Button { authError = nil; waitlisted = false; showingPasswordSignIn = true } label: {
                        ImpoLabel("Sign in with email", icon: "envelope")
                    }
                    .buttonStyle(TextButtonStyle()).disabled(isAuthenticating)
                    .accessibilityIdentifier("onboarding.login.email")
                }
                if let authError {
                    Text(authError)
                        .font(AppFont.bodySmall)
                        .foregroundStyle(waitlisted ? InstantStyle.forest : InstantStyle.destructive)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.top, 8)
                        .accessibilityIdentifier("onboarding.login.error")
                }
                if waitlisted {
                    Button { openURL(AppModel.waitlistURL) } label: { Text("Join the waitlist") }
                        .buttonStyle(SecondaryButtonStyle())
                        .padding(.top, 8)
                        .accessibilityIdentifier("onboarding.login.waitlist")
                }
                Text("By proceeding to use Impo, you agree to our **terms of use** and acknowledge that you have read our **privacy policy**.")
                    .font(AppFont.meta)
                    .foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.top, 24)
            }
            .padding(.horizontal, AppLayout.pageInset)
            .padding(.bottom, 16)
        }
    }

    private func loginButton(_ title: String, brand: LoginBrand, identifier: String) -> some View {
        Button {
            authError = nil
            waitlisted = false
            isAuthenticating = true
            Task {
                do {
                    try await model.signIn(with: brand)
                    // A returning account already agreed and set up; go straight in.
                    if await model.restoreAccountProfile() { isAuthenticating = false; return }
                    isAuthenticating = false
                    showingConsent = true
                } catch is CancellationError {
                    isAuthenticating = false
                } catch where AppModel.isWaitlisted(error) {
                    isAuthenticating = false
                    waitlisted = true
                    authError = "Impo is in private beta. Join the waitlist and we'll let you know when you're in."
                } catch {
                    isAuthenticating = false
                    authError = "Couldn't sign in. Check your connection and try again."
                }
            }
        } label: {
            HStack(spacing: 10) {
                BrandMark(brand: brand).frame(width: 21, height: 23)
                Text(title).font(AppFont.button)
            }
            .foregroundStyle(brand == .apple ? AppleButtonColors.foreground : InstantStyle.ink)
            .frame(maxWidth: .infinity).frame(minHeight: 48)
            .background(brand == .apple ? AppleButtonColors.background : InstantStyle.secondary, in: Capsule())
            .contentShape(Capsule())
        }
        .buttonStyle(PressStyle())
        .disabled(isAuthenticating)
        .accessibilityIdentifier(identifier)
    }

    private var consentOverlay: some View {
        ZStack {
            InstantStyle.paper.ignoresSafeArea()
            VStack(spacing: 12) {
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        ImpoIcon("shield-check", size: 24).foregroundStyle(InstantStyle.iconStrong)
                        Text("AI Data Processing Notice")
                            .font(AppFont.h2)
                            .foregroundStyle(InstantStyle.ink)
                            .accessibilityAddTraits(.isHeader)
                        noticeSection("What Data We Send", text: "Your messages and selected connected data go to Impo, Rebyte, and its AI model providers, including OpenAI, to answer requests. Google Gemini processes voice audio and creates memory search embeddings.")
                        noticeSection("How Your Data Is Used", text: "Impo stores your conversations. Rebyte and its AI model providers also process saved messages, completed Rewind transcripts and conversation history in background Brief and memory jobs. Include only information you want to share.")
                        noticeSection("Your Connections", text: "Calendar and Health use Apple’s permission screens. Gmail and other apps connect through their own sign-in screens. When you ask about connected data, selected results go to Impo and its AI service. Every connection is optional.")
                        noticeSection("Your Choice", text: "Continue only with information you want to include in the conversation. You can cancel to return to the welcome screen.")
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(AppSpace.s5)
                    .paperSurface()
                    .padding(.horizontal, 2).padding(.vertical, AppSpace.s2)
                }
                .scrollIndicators(.visible)
                Text("By tapping I Agree, you allow this AI processing of the information you choose to share.")
                    .font(AppFont.meta)
                    .foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Button {
                    showingConsent = false
                    advance(to: 2)
                } label: { Text("I Agree") }
                    .buttonStyle(PrimaryButtonStyle())
                    .accessibilityIdentifier("onboarding.agree")
                Button { showingConsent = false } label: { Text("Cancel") }
                    .buttonStyle(TextButtonStyle())
            }
            .padding(.horizontal, AppLayout.pageInset)
            .padding(.top, AppSpace.s5)
            .padding(.bottom, AppSpace.s3)
        }
        .foregroundStyle(InstantStyle.ink)
    }

    private func noticeSection(_ title: String, text: String) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            Text(title).font(AppFont.rowTitle)
            Text(text).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
        }
    }

    private var connections: some View {
        VStack(spacing: 0) {
            progressHeader(fraction: 0.125, back: 1)
            DotMark(size: 15).padding(.top, 19).padding(.bottom, 22)
                .frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, AppLayout.pageInset)
            Text("I need to know you to help you.")
                .font(AppFont.h1)
                .foregroundStyle(InstantStyle.ink)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, AppLayout.pageInset)
                .padding(.bottom, 18)
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    sectionTitle("On this iPhone").padding(.bottom, 4)
                    ForEach(OnboardingService.allCases) { service in connectionCard(service) }
                    sectionTitle("Your apps").padding(.top, 22).padding(.bottom, 4)
                    ForEach(OnboardingApp.all) { app in appCard(app) }
                }
                .padding(.horizontal, AppLayout.pageInset)
                .padding(.bottom, 15)
            }
            .scrollIndicators(.hidden)
            .contentShape(Rectangle())
            .zIndex(0)
            .onAppear { if !model.connectors.loaded { model.connectors.reload() } }
            .sheet(item: $selectedApp) { ConnectorDetailSheet(toolkit: $0.toolkit).swipeToDismiss() }
            VStack(spacing: 10) {
                PillButton(title: "Continue") { advance(to: 3) }
                    .contentShape(Capsule())
                    .accessibilityIdentifier("onboarding.connections.continue")
                HStack(spacing: 8) {
                    Text("Choose what to share · all optional")
                        .font(AppFont.meta)
                    Button("Skip for now") { advance(to: 3) }
                        .font(AppFont.meta.weight(.semibold))
                        .foregroundStyle(InstantStyle.ink)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("onboarding.connections.skip")
                }
                .foregroundStyle(InstantStyle.muted)
            }
            .padding(.horizontal, AppLayout.pageInset)
            .padding(.top, 7)
            .padding(.bottom, 4)
            .zIndex(1)
        }
    }

    private func connectionCard(_ service: OnboardingService) -> some View {
        let connected = switch service {
        case .calendar: model.calendarEnabled
        case .health: model.healthEnabled
        case .reminders: model.remindersEnabled
        case .contacts: model.contactsEnabled
        }
        return HStack(alignment: .top, spacing: 14) {
            ServiceMark(service: service).frame(width: 36, height: 36)
            VStack(alignment: .leading, spacing: 6) {
                Text(service.title).font(AppFont.h3)
                if service == .health {
                    Text("HealthKit · Read-only").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
                Text(service.detail).font(AppFont.scaled(13)).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                Button { selectedService = service } label: {
                    HStack(spacing: 5) {
                        ImpoIcon(connected ? (service == .health ? "sliders-horizontal" : "checkmark") : "plus", size: 15)
                            .accessibilityHidden(true)
                        Text(connected ? (service == .health ? (model.deviceData.healthReviewPending ? "Review access" : "Manage access") : "Connected") : "Connect").font(AppFont.ui)
                    }
                    .foregroundStyle(connected ? InstantStyle.forest : InstantStyle.ink)
                    .padding(.horizontal, 14).frame(minHeight: 44)
                    .background(connected ? InstantStyle.accentMuted : InstantStyle.secondary, in: Capsule())
                    .contentShape(Capsule())
                }
                .buttonStyle(PressStyle())
                .accessibilityIdentifier("onboarding.connect.\(service.rawValue)")
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.vertical, 16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .overlay(alignment: .bottom) { Rectangle().fill(InstantStyle.border).frame(height: 1) }
    }

    private func permissionSheet(_ service: OnboardingService) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Text("Share only what helps you.")
                    .font(AppFont.h1).accessibilityAddTraits(.isHeader)
                Text("When you ask, relevant data is shared with Impo and its AI service to answer your question.")
                    .font(AppFont.ui).foregroundStyle(InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
                DeviceAccessCard(kind: service.rawValue)
            }
            .padding(.horizontal, AppLayout.pageInset).padding(.vertical, 20).padding(.top, 16)
            .frame(maxWidth: 560)
            .frame(maxWidth: .infinity)
        }
        .scrollBounceBehavior(.basedOnSize)
        .accessibilityIdentifier("onboarding.permission.scroll")
        .safeAreaInset(edge: .bottom, spacing: 0) {
            Button("Done") { selectedService = nil }
                .buttonStyle(SecondaryButtonStyle()).frame(maxWidth: 520)
                .accessibilityIdentifier("onboarding.permission.done")
                .padding(.horizontal, 20).padding(.vertical, 12)
                .frame(maxWidth: .infinity).background(InstantStyle.paper)
        }
        .foregroundStyle(InstantStyle.ink).background(InstantStyle.paper)
        .presentationDetents([.large]).presentationDragIndicator(.visible)
    }

    private func sectionTitle(_ text: String) -> some View {
        Text(text).textCase(.uppercase).accessibilityLabel(text).font(AppFont.eyebrow).foregroundStyle(InstantStyle.muted)
    }

    /// A popular app from the connector shelf; connecting opens the same flow as Connections.
    private func appCard(_ app: OnboardingApp) -> some View {
        let summary = model.connectors.connector(app.toolkit) ?? ConnectorSummary(toolkit: app.toolkit, name: app.name, status: .disconnected)
        let connected = summary.status == .connected
        return HStack(alignment: .top, spacing: 15) {
            ConnectorLogo(connector: summary, size: 36)
            VStack(alignment: .leading, spacing: 6) {
                Text(summary.name).font(AppFont.h3)
                Text(app.detail).font(AppFont.scaled(13)).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                Button { selectedApp = app } label: {
                    HStack(spacing: 5) {
                        ImpoIcon(connected ? "checkmark" : "plus", size: 15)
                        Text(connected ? "Connected" : "Connect").font(AppFont.bodySmall)
                    }
                    .foregroundStyle(connected ? InstantStyle.forest : InstantStyle.ink)
                    .padding(.horizontal, 14).frame(minHeight: 36)
                    .background(connected ? InstantStyle.accentMuted : InstantStyle.secondary, in: Capsule())
                    .contentShape(Capsule())
                }
                .buttonStyle(PressStyle())
                .disabled(!model.connectors.isAvailable)
                .accessibilityIdentifier("onboarding.connect.\(app.toolkit)")
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.vertical, 16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .overlay(alignment: .bottom) { Rectangle().fill(InstantStyle.border).frame(height: 1) }
    }

    private var intro: some View {
        VStack(alignment: .leading, spacing: 0) {
            progressHeader(fraction: 0.25, back: 2)
            DotMark(size: 15).padding(.top, 73).padding(.bottom, 32).padding(.leading, 27)
            Text(introduction)
                .font(AppFont.h1)
                .foregroundStyle(InstantStyle.forest)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 27)
                .onTapGesture { advance(to: 4) }
            Image("JournalRobin")
                .resizable().scaledToFit()
                .frame(width: 128, height: 128)
                .rotationEffect(.degrees(-7))
                .frame(maxWidth: .infinity, alignment: .trailing)
                .padding(.trailing, 32)
                .padding(.top, 30)
                .accessibilityHidden(true)
                .allowsHitTesting(false)
            Spacer()
            Button {
                advance(to: 4)
            } label: {
                Text("Tap to continue").font(AppFont.scaled(13)).foregroundStyle(InstantStyle.muted)
                    .frame(maxWidth: .infinity).frame(height: 48)
            }
            .accessibilityIdentifier("onboarding.intro.continue")
            .padding(.bottom, 15)
        }
        .task {
            introduction = ""
            for character in introText {
                guard !Task.isCancelled else { return }
                introduction.append(character)
                if !reduceMotion { try? await Task.sleep(for: .milliseconds(25)) }
            }
        }
    }

    private var name: some View {
        fittingPage {
            VStack(alignment: .leading, spacing: 0) {
                progressHeader(fraction: 0.375, back: 3)
                DotMark(size: 15)
                    .padding(.top, nameFocused ? 16 : 73)
                    .padding(.bottom, nameFocused ? 20 : 30)
                    .padding(.leading, 27)
                VStack(alignment: .leading, spacing: nameFocused ? 14 : 20) {
                    Text(model.displayName.isEmpty ? "Nice to meet you." : "Nice to meet you, \(model.displayName).")
                    Text("I'd like a name too.")
                    Text("What would you call me?")
                }
                .font(AppFont.h1)
                .foregroundStyle(InstantStyle.forest)
                .padding(.horizontal, 27)
                TextField("Name your agent...", text: $nameDraft)
                    .font(AppFont.h1)
                    .multilineTextAlignment(.trailing)
                    .textInputAutocapitalization(.words)
                    .autocorrectionDisabled()
                    .submitLabel(.continue)
                    .focused($nameFocused)
                    .onSubmit { saveName() }
                    .padding(.horizontal, 18)
                    .padding(.vertical, nameFocused ? 14 : 18)
                    .fieldSurface(cornerRadius: AppRadii.lg, focused: nameFocused)
                    .padding(.horizontal, 22)
                    .padding(.top, nameFocused ? 20 : 31)
                    .accessibilityIdentifier("onboarding.name.field")
                Spacer(minLength: nameFocused ? 10 : 18)
                Button {
                    let options = ["Momo", "Luna", "Nova", "Milo", "Sora", "Cleo"]
                    nameDraft = options.filter { $0 != nameDraft }.randomElement() ?? "Momo"
                } label: {
                    ImpoLabel("Surprise me", icon: "dice.fill").font(AppFont.ui)
                        .foregroundStyle(InstantStyle.muted).frame(maxWidth: .infinity).frame(height: 40)
                }
                .accessibilityIdentifier("onboarding.name.surprise")
                PillButton(title: "Continue") { saveName() }
                    .accessibilityIdentifier("onboarding.name.continue")
                    .padding(.horizontal, 22)
                    .padding(.bottom, nameFocused ? 24 : 20)
            }
        }
        .task {
            try? await Task.sleep(for: .milliseconds(300))
            guard !Task.isCancelled else { return }
            nameFocused = true
        }
    }

    private func saveName() {
        let trimmed = nameDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        model.assistantName = trimmed.isEmpty ? "Momo" : String(trimmed.prefix(30))
        model.persistProfile()
        advance(to: 5)
    }

    private var avatar: some View {
        VStack(spacing: 0) {
            progressHeader(fraction: 0.5, back: 4)
            DotMark(size: 15).padding(.top, 18).padding(.bottom, 32)
            Text("Pick a look for \(model.assistantName)!")
                .font(AppFont.h1).lineLimit(1).minimumScaleFactor(0.7)
                .padding(.horizontal, 20)
            GeometryReader { geometry in
                let points: [CGPoint] = [
                    CGPoint(x: 0.54, y: 0.17), CGPoint(x: 0.22, y: 0.36),
                    CGPoint(x: 0.79, y: 0.44), CGPoint(x: 0.5, y: 0.57),
                    CGPoint(x: 0.24, y: 0.80), CGPoint(x: 0.67, y: 0.87)
                ]
                let diameter = min(geometry.size.width * 0.23, 88)
                ForEach(0..<6) { position in
                    let look = AssistantLook.choices[(position + styleOffset) % AssistantLook.choices.count]
                    let index = look.rawValue
                    Button {
                        model.avatarIndex = index
                        model.persistProfile()
                    } label: {
                        AssistantAvatar(index: index, size: diameter)
                            .opacity(model.avatarIndex == index ? 1 : 0.64)
                            .overlay {
                                RoundedRectangle(cornerRadius: diameter * 0.28).strokeBorder(InstantStyle.accent, lineWidth: model.avatarIndex == index ? 3 : 0)
                            }
                    }
                    .buttonStyle(.plain)
                    .position(x: geometry.size.width * points[position].x, y: geometry.size.height * points[position].y)
                    .accessibilityLabel("\(look.name) avatar")
                    .accessibilityAddTraits(model.avatarIndex == index ? .isSelected : [])
                    .accessibilityIdentifier("onboarding.avatar.\(index)")
                }
                if model.avatarIndex == 6, let data = photoData ?? UserDefaults.standard.data(forKey: "instant.avatarPhoto"), let image = UIImage(data: data) {
                    Image(uiImage: image).resizable().scaledToFill().frame(width: diameter, height: diameter).clipShape(RoundedRectangle(cornerRadius: diameter * 0.28))
                        .overlay(RoundedRectangle(cornerRadius: diameter * 0.28).strokeBorder(InstantStyle.accent, lineWidth: 3))
                        .position(x: geometry.size.width * 0.5, y: geometry.size.height * 0.57)
                        .accessibilityLabel("Your uploaded agent photo")
                }
            }
            .frame(maxHeight: 333)
            .padding(.horizontal, 18)
            .padding(.top, 20)
            Spacer(minLength: 24)
            HStack(spacing: 24) {
                Button { withAnimation(.easeInOut(duration: 0.25)) { styleOffset = (styleOffset + 1) % 6 } } label: {
                    ImpoLabel("Try another style", icon: "arrow.triangle.2.circlepath")
                }
                PhotosPicker(selection: $photoSelection, matching: .images) {
                    ImpoLabel("Upload a photo", icon: "photo")
                }
            }
            .font(AppFont.scaled(13))
            .foregroundStyle(InstantStyle.muted)
            .padding(.bottom, 22)
            PillButton(title: "Continue") {
                model.persistProfile()
                model.completeOnboarding()
            }
            .accessibilityIdentifier("onboarding.avatar.continue")
            .padding(.horizontal, 38)
            .padding(.bottom, 20)
        }
    }

    private func progressHeader(fraction: CGFloat, back: Int) -> some View {
        HStack(spacing: 20) {
            CircleButton(symbol: "arrow-left", label: "Back") { advance(to: back) }
            GeometryReader { geometry in
                Capsule().fill(InstantStyle.border.opacity(0.7))
                    .overlay(alignment: .leading) {
                        Capsule().fill(InstantStyle.accent).frame(width: max(6, geometry.size.width * fraction))
                    }
            }
            .frame(height: 5)
            .accessibilityLabel("Onboarding progress")
            .accessibilityValue("\(Int(fraction * 100)) percent")
        }
        .padding(.horizontal, AppSpace.s4 + 2)
        .frame(height: 48)
    }
}

enum LoginBrand { case google, apple }

/// Sign in with Apple keeps Apple's black (light) or white (dark) button colours.
private enum AppleButtonColors {
    static let background = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .white : .black })
    static let foreground = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? .black : .white })
}

/// Full-screen paper, frosted water and the centred mark with its wordmark.
private struct LaunchCoverArt: View {
    var body: some View {
        GeometryReader { geometry in
            let width = geometry.size.width, height = geometry.size.height
            InstantStyle.paper
                .overlay(alignment: .topLeading) {
                    Image("LaunchWater").resizable().scaledToFill()
                        .frame(width: width * 1.9, height: height * 0.78).clipped()
                        .offset(x: -width * 0.45, y: height * 0.28)
                }
                .overlay {
                    LinearGradient(stops: [.init(color: InstantStyle.paper, location: 0), .init(color: InstantStyle.paper, location: 0.36),
                                           .init(color: InstantStyle.paper.opacity(0), location: 0.66)], startPoint: .top, endPoint: .bottom)
                }
                .overlay(alignment: .top) {
                    VStack(spacing: 16) {
                        ImpoBrandMark(size: 84)
                            .frame(width: 108, height: 108)
                            .background(LaunchCoverStyle.markTile, in: RoundedRectangle(cornerRadius: 24, style: .continuous))
                            .accessibilityHidden(true)
                        Text("Impo").font(.system(size: 58)).tracking(-0.065 * 58)
                            .foregroundStyle(InstantStyle.ink)
                            .accessibilityAddTraits(.isHeader)
                    }
                    .padding(.top, max(0, height * 0.29 - 91))
                }
                .clipped()
        }
    }
}

/// Colours that sit on the frosted water, identical in both appearances.
private enum LaunchCoverStyle {
    static let onWater = Color(red: 0xF3 / 255, green: 0xF1 / 255, blue: 0xEC / 255)
    static let rule = Color(red: 0xE0 / 255, green: 0x91 / 255, blue: 0x4D / 255)
    /// The mark keeps its own paper tile in dark mode; in light it sits on the paper.
    static let markTile = Color(uiColor: UIColor { $0.userInterfaceStyle == .dark ? UIColor(red: 0xF3 / 255, green: 0xF1 / 255, blue: 0xEC / 255, alpha: 1) : .clear })
}

private struct LaunchCoverButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(AppFont.button)
            .foregroundStyle(Color(red: 0x26 / 255, green: 0x4D / 255, blue: 0x3D / 255))
            .frame(maxWidth: .infinity, minHeight: 48)
            .background(LaunchCoverStyle.onWater.opacity(configuration.isPressed ? 0.8 : 1), in: Capsule())
            .contentShape(Capsule())
    }
}

private struct BrandMark: View {
    let brand: LoginBrand
    var body: some View {
        switch brand {
        case .google:
            Text("G").font(.system(size: 24, weight: .bold))
                .foregroundStyle(AngularGradient(colors: [.blue, .green, .yellow, .red, .blue], center: .center))
        case .apple:
            Image(systemName: "apple.logo").font(.system(size: 23))
        }
    }
}

/// Popular apps from the connector shelf offered during onboarding. Names come from the
/// shelf when it has loaded; these are fallbacks.
private struct OnboardingApp: Identifiable {
    let toolkit: String
    let name: String
    let detail: String
    var id: String { toolkit }
    static let all: [OnboardingApp] = [
        .init(toolkit: "gmail", name: "Gmail", detail: "Find emails, draft replies and keep up with your inbox."),
        .init(toolkit: "googlecalendar", name: "Google Calendar", detail: "Plan around the meetings you already have."),
        .init(toolkit: "googledrive", name: "Google Drive", detail: "Find and read the documents you keep."),
        .init(toolkit: "notion", name: "Notion", detail: "Your notes and docs, so I can build on your thinking."),
        .init(toolkit: "outlook", name: "Outlook", detail: "Microsoft mail and calendar in one place."),
        .init(toolkit: "github", name: "GitHub", detail: "Issues, pull requests and the repos you work on."),
        .init(toolkit: "googlesheets", name: "Google Sheets", detail: "Read and update the spreadsheets you rely on."),
        .init(toolkit: "microsoft_teams", name: "Microsoft Teams", detail: "Chats and meetings from work."),
        .init(toolkit: "zoom", name: "Zoom", detail: "Meetings and schedules from Zoom."),
        .init(toolkit: "todoist", name: "Todoist", detail: "The tasks and projects you track."),
    ]
}

private enum OnboardingService: String, CaseIterable, Identifiable {
    case health, calendar, reminders, contacts
    var id: String { rawValue }
    var title: String {
        switch self {
        case .health: "Apple Health"
        case .calendar: "Apple Calendar"
        case .reminders: "Apple Reminders"
        case .contacts: "Apple Contacts"
        }
    }
    var detail: String {
        switch self {
        case .health: "Sleep. Recovery. Energy. Mood. I'll track and help you keep healthy."
        case .calendar: "Your time tells me everything. I'll know your rhythm from day one."
        case .reminders: "The things you told yourself not to forget. I'll make sure they actually happen."
        case .contacts: "The people in your life matter. I'll help you stay close to them."
        }
    }
}

private struct ServiceMark: View {
    let service: OnboardingService
    var body: some View {
        GeometryReader { geometry in
            ZStack {
                RoundedRectangle(cornerRadius: geometry.size.width * 0.24)
                    .fill(InstantStyle.paperElevated)
                    .overlay {
                        RoundedRectangle(cornerRadius: geometry.size.width * 0.24)
                            .strokeBorder(InstantStyle.border, lineWidth: 0.8)
                    }
                switch service {
                case .health:
                    ImpoIcon("heart.fill", size: geometry.size.width * 0.53)
                        .foregroundStyle(LinearGradient(colors: [.pink, .red], startPoint: .top, endPoint: .bottom))
                case .calendar:
                    VStack(spacing: 0) {
                        Text("Tue").font(.system(size: geometry.size.width * 0.18, weight: .medium)).foregroundStyle(.red)
                        Text("1").font(.system(size: geometry.size.width * 0.55, weight: .light))
                    }
                case .reminders:
                    VStack(spacing: geometry.size.width * 0.1) {
                        ForEach(0..<3) { index in
                            HStack(spacing: 3) {
                                Circle().fill([Color.blue, .red, .orange][index]).frame(width: geometry.size.width * 0.13)
                                Rectangle().fill(InstantStyle.border).frame(height: 0.5)
                            }
                            .frame(height: geometry.size.width * 0.15)
                        }
                    }.padding(geometry.size.width * 0.15)
                case .contacts:
                    RoundedRectangle(cornerRadius: geometry.size.width * 0.22).fill(InstantStyle.sage)
                    ImpoIcon("person.crop.circle.fill", size: geometry.size.width * 0.68).foregroundStyle(InstantStyle.paperElevated)
                }
            }
        }
        .accessibilityHidden(true)
    }
}
