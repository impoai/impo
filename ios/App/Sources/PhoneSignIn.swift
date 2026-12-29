import ClerkKit
import Foundation
import InstantClient
import Observation

/// One SMS code signs in a known phone number or creates the account for a new one.
@MainActor
protocol PhoneSignInService {
    func signIn(phoneNumber: String) async throws -> SignIn
    func resend(_ signIn: SignIn) async throws -> SignIn
    func verify(_ signIn: SignIn, code: String) async throws -> SignIn
    func signUp(phoneNumber: String) async throws -> SignUp
    func resend(_ signUp: SignUp) async throws -> SignUp
    func verify(_ signUp: SignUp, code: String) async throws -> SignUp
    func activate(sessionID: String) async throws
    func sendChinaCode(phoneNumber: String) async throws -> Bool
    func chinaSignIn(phoneNumber: String, code: String) async throws -> SignIn
}

@MainActor
struct ClerkPhoneSignInService: PhoneSignInService {
    var baseURL: @MainActor () throws -> URL = {
        guard let url = URL(string: ClerkConfig.apiBaseURL) else { throw URLError(.badURL) }
        return url
    }

    func sendChinaCode(phoneNumber: String) async throws -> Bool {
        do { try await ChinaSms.sendSignInCode(phone: phoneNumber, baseURL: try baseURL()); return true }
        catch is ChinaSms.Unavailable { return false }
        catch let error as InstantAPIError { throw PasswordSignInError(error.message) }
    }

    func chinaSignIn(phoneNumber: String, code: String) async throws -> SignIn {
        let ticket: String
        do { ticket = try await ChinaSms.signInTicket(phone: phoneNumber, code: code, baseURL: try baseURL()) }
        catch let error as InstantAPIError { throw PasswordSignInError(error.message) }
        try await OfflineSignOut.shared.prepareSignIn()
        return try await Clerk.shared.auth.signInWithTicket(ticket)
    }

    func signIn(phoneNumber: String) async throws -> SignIn {
        guard ClerkConfig.isConfigured else { throw PasswordSignInError(String(localized: "Sign-in is unavailable in this build.")) }
        try await OfflineSignOut.shared.prepareSignIn()
        return try await Clerk.shared.auth.signInWithPhoneCode(phoneNumber: phoneNumber)
    }

    func resend(_ signIn: SignIn) async throws -> SignIn { try await signIn.sendPhoneCode() }
    func verify(_ signIn: SignIn, code: String) async throws -> SignIn { try await signIn.verifyCode(code) }

    func signUp(phoneNumber: String) async throws -> SignUp {
        try await OfflineSignOut.shared.prepareSignIn()
        return try await Clerk.shared.auth.signUp(phoneNumber: phoneNumber).sendPhoneCode()
    }

    func resend(_ signUp: SignUp) async throws -> SignUp { try await signUp.sendPhoneCode() }
    func verify(_ signUp: SignUp, code: String) async throws -> SignUp { try await signUp.verifyPhoneCode(code) }

    func activate(sessionID: String) async throws {
        try await Clerk.shared.auth.setActive(sessionId: sessionID)
        guard Clerk.shared.session?.id == sessionID, Clerk.shared.user != nil else { throw ClerkTokenError.notSignedIn }
    }
}

@MainActor @Observable
final class PhoneSignInFlow {
    enum Step { case phone, code, complete }
    private(set) var step: Step = .phone
    private(set) var busy = false
    private(set) var error: String?
    private(set) var phoneNumber = ""
    private var signIn: SignIn?
    private var signUp: SignUp?
    private var china = false
    private let service: any PhoneSignInService
    private let onComplete: @MainActor () async throws -> Void

    init(service: any PhoneSignInService = ClerkPhoneSignInService(), onComplete: @escaping @MainActor () async throws -> Void) {
        self.service = service
        self.onComplete = onComplete
    }

    func sendCode(to input: String) async {
        await perform {
            guard let number = PhoneNumbers.e164(input, region: "US") else { throw PasswordSignInError(String(localized: "Enter a valid phone number.")) }
            self.phoneNumber = number
            self.signIn = nil; self.signUp = nil; self.china = false
            if ChinaSms.isChinaMobile(number), try await self.service.sendChinaCode(phoneNumber: number) {
                self.china = true
                self.step = .code
                return
            }
            do {
                self.signIn = try await self.service.signIn(phoneNumber: number)
            } catch let error where Self.isUnknownIdentifier(error) {
                self.signUp = try await self.service.signUp(phoneNumber: number)
            }
            self.step = .code
        }
    }

    func resend() async {
        await perform {
            if self.china { _ = try await self.service.sendChinaCode(phoneNumber: self.phoneNumber) }
            else if let signUp = self.signUp { self.signUp = try await self.service.resend(signUp) }
            else if let signIn = self.signIn { self.signIn = try await self.service.resend(signIn) }
        }
    }

    func verify(code: String) async {
        await perform {
            let code = code.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !code.isEmpty else { throw PasswordSignInError(String(localized: "Enter your verification code.")) }
            let sessionID: String?
            if self.china {
                let signedIn = try await self.service.chinaSignIn(phoneNumber: self.phoneNumber, code: code)
                guard signedIn.status == .complete else {
                    throw PasswordSignInError(String(localized: "This account needs another step. Sign in with email instead."))
                }
                sessionID = signedIn.createdSessionId
            } else if let signUp = self.signUp {
                let verified = try await self.service.verify(signUp, code: code)
                self.signUp = verified
                guard verified.status == .complete else {
                    throw PasswordSignInError(String(localized: "Your account needs more details. Continue with Apple or Google instead."))
                }
                sessionID = verified.createdSessionId
            } else if let signIn = self.signIn {
                let verified = try await self.service.verify(signIn, code: code)
                self.signIn = verified
                guard verified.status == .complete else {
                    throw PasswordSignInError(String(localized: "This account needs another step. Sign in with email instead."))
                }
                sessionID = verified.createdSessionId
            } else {
                throw PasswordSignInError(String(localized: "Send a verification code first."))
            }
            guard let sessionID else { throw PasswordSignInError(String(localized: "Sign-in did not create a session. Please try again.")) }
            try Task.checkCancellation()
            try await self.service.activate(sessionID: sessionID)
            try await self.onComplete()
            self.step = .complete
        }
    }

    func changeNumber() { guard !busy else { return }; signIn = nil; signUp = nil; china = false; error = nil; step = .phone }

    static func isUnknownIdentifier(_ error: Error) -> Bool {
        (error as? ClerkAPIError)?.code == "form_identifier_not_found"
    }

    private func perform(_ operation: () async throws -> Void) async {
        guard !busy else { return }
        busy = true; error = nil
        defer { busy = false }
        do { try await operation() }
        catch is CancellationError { }
        catch { self.error = SignInErrors.message(error) }
    }
}
