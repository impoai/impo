import SwiftUI
import InstantClient

struct OnboardingView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.openURL) private var openURL
    @State private var copiedInviteHint = CopiedInviteLinkHint()
    @State private var showingConsent = false
    @State private var authError: String?
    @State private var isAuthenticating = false
    @State private var showingPasswordSignIn = false
    @State private var setupError = false
    @State private var retry = 0
    @Environment(\.closeSetup) private var closeSetup

    private var startingPersonal: Bool {
        let needsSetup = model.accountAccess.phase == .needsSetup || (model.familyOnly && model.family.loaded && model.familyOnlyOwner == nil)
        return (closeSetup != nil || needsSetup) && !model.isFamilyContext && model.familyJoin == nil && model.pendingJoin == nil
    }

    var body: some View {
        ZStack {
            InstantBackground().ignoresSafeArea()
            if startingPersonal, model.aiConsent == true {
                VStack(spacing: AppSpace.s3) {
                    if setupError {
                        Text("Couldn't open your chat. Check your connection and try again.")
                        Button("Try again") { retry += 1 }.buttonStyle(PrimaryButtonStyle())
                    } else {
                        ProgressView("Opening your chat…")
                    }
                }
                .padding(AppLayout.pageInset)
                .task(id: retry) {
                    setupError = false
                    do { try await model.completeOnboarding() }
                    catch is CancellationError {}
                    catch { setupError = true }
                }
            } else if startingPersonal, showingConsent {
                AIDisclosurePrompt(onNotNow: {
                    showingConsent = false
                    closeSetup?()
                }, allowAction: { try await model.completeOnboarding(allowAI: true) })
            } else {
                Group {
                    if model.onboardingStep == 0 { welcome } else { login }
                }
                if let closeSetup {
                    CircleButton(symbol: "x", label: "Close") { closeSetup() }
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                        .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2)
                        .accessibilityIdentifier("setup.close")
                }
            }
        }
        .foregroundStyle(InstantStyle.ink)
        .sheet(isPresented: $showingPasswordSignIn) {
            PasswordSignInView {
                try model.finishCodeSignIn()
                await model.syncRealAuthFromClerkSession()
            }
        }
        .onChange(of: startingPersonal, initial: true) { _, starting in
            if starting {
                model.onboardingStep = 1
                showingPasswordSignIn = false
                showingConsent = true
            }
        }
    }

    private func advance(to step: Int) {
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
                Text("agent around you")
                    .font(.system(size: 31)).tracking(-0.035 * 31).lineSpacing(5)
                    .foregroundStyle(LaunchCoverStyle.onWater)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityLabel("agent around you")
                Capsule().fill(LaunchCoverStyle.rule).frame(width: 36, height: 2).accessibilityHidden(true)
                if closeSetup == nil, copiedInviteHint.hasLink {
                    Text("Join the group you were invited to")
                        .font(AppFont.h2).foregroundStyle(LaunchCoverStyle.onWater)
                        .accessibilityIdentifier("onboarding.inviteHint")
                    Text("Paste the invite copied to this iPhone.")
                        .font(AppFont.body).foregroundStyle(LaunchCoverStyle.onWater)
                    PasteButton(payloadType: String.self) { strings in
                        let flow = FamilyJoinFlow()
                        model.familyJoin = flow
                        flow.paste(strings.first ?? "", using: model)
                    }
                    .tint(InstantStyle.accent)
                    .accessibilityIdentifier("onboarding.pasteInvite")
                }
                Button("Let's begin") { advance(to: 1) }
                    .buttonStyle(LaunchCoverButtonStyle())
                    .padding(.top, 28)
                    .accessibilityIdentifier("onboarding.begin")
                // Someone invited to a Family starts from their code; they need no setup of their own.
                // Not while someone already in a Family sets up their own Impo.
                if closeSetup == nil {
                    Button("I have an invite code") { model.familyJoin = FamilyJoinFlow() }
                        .font(AppFont.button).foregroundStyle(LaunchCoverStyle.onWater)
                        .frame(minHeight: 44)
                        .accessibilityIdentifier("onboarding.joinCode")
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomLeading)
            .padding(.leading, 30).padding(.trailing, 24).padding(.bottom, 16)
        }
        .task { await detectCopiedInviteLink() }
        .onReceive(NotificationCenter.default.publisher(for: UIPasteboard.changedNotification)) { _ in
            Task { await detectCopiedInviteLink() }
        }
        .onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in
            Task { await detectCopiedInviteLink() }
        }
    }

    @MainActor private func detectCopiedInviteLink() async {
        guard closeSetup == nil, copiedInviteHint.begin(change: UIPasteboard.general.changeCount) else { return }
        let result = await CopiedInvite.detectLink()
        copiedInviteHint.detected(change: result.change, hasLink: result.hasLink)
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
                // Came here from an invite code: say what the sign-in is for.
                if let family = model.pendingJoin?.invite?.family.name, !model.usesRealAuth {
                    Text("Sign in to join \(family). Any way below works.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                        .padding(.top, AppSpace.s2).accessibilityIdentifier("onboarding.login.join")
                }
                Spacer(minLength: 42)
                VStack(spacing: 12) {
                    if model.usesRealAuth {
                        Text(model.accountContact ?? "You're signed in").font(AppFont.body)
                        Button("Continue") { showingConsent = true }
                            .buttonStyle(PrimaryButtonStyle())
                        Button("Use another account") {
                            Task {
                                do { try await model.signOut() }
                                catch { authError = "Couldn't sign out. Check your connection and try again." }
                            }
                        }.buttonStyle(TextButtonStyle())
                    } else {
                        PhoneSignInView {
                            try model.finishCodeSignIn()
                            await model.syncRealAuthFromClerkSession()
                        }
                        Text("or").font(AppFont.meta).foregroundStyle(InstantStyle.muted).padding(.vertical, 4)
                        loginButton("Continue with Apple", brand: .apple, identifier: "onboarding.login.apple")
                        loginButton("Continue with Google", brand: .google, identifier: "onboarding.login")
                        Button { authError = nil; showingPasswordSignIn = true } label: {
                            ImpoLabel("Sign in with email", icon: "envelope")
                        }
                        .buttonStyle(TextButtonStyle()).disabled(isAuthenticating)
                        .accessibilityIdentifier("onboarding.login.email")
                        if closeSetup == nil {
                            Button { model.familyJoin = FamilyJoinFlow() } label: { ImpoLabel("Join a group with a code", icon: "users") }
                                .buttonStyle(TextButtonStyle()).disabled(isAuthenticating)
                                .accessibilityIdentifier("onboarding.login.joinCode")
                        }
                    }
                }
                if let authError {
                    Text(authError)
                        .font(AppFont.bodySmall)
                        .foregroundStyle(InstantStyle.destructive)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.top, 8)
                        .accessibilityIdentifier("onboarding.login.error")
                }
                Text("By proceeding to use Impo, you agree to our **[terms of use](https://impo.ai/terms/)** and acknowledge that you have read our **[privacy policy](https://impo.ai/privacy/)**.")
                    .font(AppFont.meta)
                    .foregroundStyle(InstantStyle.muted)
                    .tint(InstantStyle.ink)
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
            isAuthenticating = true
            Task {
                do {
                    try await model.signIn(with: brand)
                    await model.syncRealAuthFromClerkSession()
                    isAuthenticating = false
                } catch is CancellationError {
                    isAuthenticating = false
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
                        Text(ProductName.current).font(.system(size: 58)).tracking(ProductName.wordmarkTracking(size: 58))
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
