import ClerkKit
import Foundation
import InstantClient
import Observation

/// Web and Android read the same key, so a skip on one device counts on all of them.
let phonePromptSkippedKey = "phonePromptSkipped"

extension User {
    var verifiedPhoneNumber: String? {
        let verified = phoneNumbers.filter { $0.verification?.status == .verified }
        return (verified.first(where: { $0.id == primaryPhoneNumberId }) ?? verified.first)?.phoneNumber
    }
    var phonePromptSkipped: Bool { unsafeMetadata?[phonePromptSkippedKey]?.boolValue == true }
}

/// Adds a verified phone number to the signed-in Clerk user so they can sign in with it next time.
@MainActor
protocol AddPhoneService {
    /// The signed-in user's entry for this number that is not verified yet, if any.
    func unverifiedEntry(for phoneNumber: String) -> PhoneNumber?
    func create(phoneNumber: String) async throws -> PhoneNumber
    func sendCode(_ entry: PhoneNumber) async throws -> PhoneNumber
    func verify(_ entry: PhoneNumber, code: String) async throws -> PhoneNumber
    func reloadUser() async throws
    func saveSkip() async throws
    func sendChinaCode(phoneNumber: String) async throws -> Bool
    func addChinaPhone(phoneNumber: String, code: String) async throws
}

@MainActor
struct ClerkAddPhoneService: AddPhoneService {
    var baseURL: @MainActor () throws -> URL = {
        guard let url = URL(string: ClerkConfig.apiBaseURL) else { throw URLError(.badURL) }
        return url
    }

    func sendChinaCode(phoneNumber: String) async throws -> Bool {
        do { try await ChinaSms.sendAddPhoneCode(phone: phoneNumber, token: try await ClerkTokenProvider().token(), baseURL: try baseURL()); return true }
        catch is ChinaSms.Unavailable { return false }
        catch let error as InstantAPIError { throw PasswordSignInError(error.message) }
    }

    func addChinaPhone(phoneNumber: String, code: String) async throws {
        do { try await ChinaSms.addPhone(phone: phoneNumber, code: code, token: try await ClerkTokenProvider().token(), baseURL: try baseURL()) }
        catch let error as InstantAPIError { throw PasswordSignInError(error.message) }
    }

    private func user() throws -> User {
        guard let user = Clerk.shared.user else { throw ClerkTokenError.notSignedIn }
        return user
    }

    func unverifiedEntry(for phoneNumber: String) -> PhoneNumber? {
        Clerk.shared.user?.phoneNumbers.first { $0.phoneNumber == phoneNumber && $0.verification?.status != .verified }
    }

    func create(phoneNumber: String) async throws -> PhoneNumber { try await user().createPhoneNumber(phoneNumber) }
    func sendCode(_ entry: PhoneNumber) async throws -> PhoneNumber { try await entry.sendCode() }
    func verify(_ entry: PhoneNumber, code: String) async throws -> PhoneNumber { try await entry.verifyCode(code) }
    func reloadUser() async throws { _ = try await user().reload() }

    func saveSkip() async throws {
        // /v1/me/metadata merges; send the whole object anyway so other keys survive either way.
        let user = try user()
        var metadata = user.unsafeMetadata?.objectValue ?? [:]
        metadata[phonePromptSkippedKey] = .bool(true)
        _ = try await user.updateMetadata(unsafeMetadata: .object(metadata))
    }
}

@MainActor @Observable
final class AddPhoneFlow {
    enum Step { case phone, code, done }
    private(set) var step: Step = .phone
    private(set) var busy = false
    private(set) var error: String?
    private(set) var pending: PhoneNumber?
    private(set) var chinaNumber: String?
    var pendingNumber: String { chinaNumber ?? pending?.phoneNumber ?? "" }
    private let service: any AddPhoneService

    init(service: any AddPhoneService = ClerkAddPhoneService()) { self.service = service }

    func sendCode(to input: String) async {
        await perform {
            guard let number = PhoneNumbers.e164(input, region: "US") else { throw PasswordSignInError(String(localized: "Enter a valid phone number.")) }
            self.chinaNumber = nil
            if ChinaSms.isChinaMobile(number), try await self.service.sendChinaCode(phoneNumber: number) {
                self.chinaNumber = number
                self.step = .code
                return
            }
            var entry = self.service.unverifiedEntry(for: number)
            if entry == nil { entry = try await self.service.create(phoneNumber: number) }
            guard let entry else { return }
            self.pending = try await self.service.sendCode(entry)
            self.step = .code
        }
    }

    func resend() async {
        if let chinaNumber { await perform { _ = try await self.service.sendChinaCode(phoneNumber: chinaNumber) }; return }
        guard let pending else { return }
        await perform { self.pending = try await self.service.sendCode(pending) }
    }

    func verify(code: String) async {
        await perform {
            let code = code.trimmingCharacters(in: .whitespacesAndNewlines)
            if let chinaNumber = self.chinaNumber {
                guard !code.isEmpty else { throw PasswordSignInError(String(localized: "Enter your verification code.")) }
                try await self.service.addChinaPhone(phoneNumber: chinaNumber, code: code)
                try await self.service.reloadUser()
                self.step = .done
                return
            }
            guard let pending = self.pending else { throw PasswordSignInError(String(localized: "Send a verification code first.")) }
            guard !code.isEmpty else { throw PasswordSignInError(String(localized: "Enter your verification code.")) }
            _ = try await self.service.verify(pending, code: code)
            try await self.service.reloadUser()
            self.step = .done
        }
    }

    func changeNumber() { guard !busy else { return }; pending = nil; chinaNumber = nil; error = nil; step = .phone }

    /// "Not now": remember the skip on the account. A failed save still closes; the caller hides it for this launch.
    func skip() async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        try? await service.saveSkip()
    }

    static func message(for error: Error) -> String {
        switch (error as? ClerkAPIError)?.code {
        case "form_identifier_exists": String(localized: "This number already belongs to another Impo account.")
        case "form_code_incorrect": String(localized: "That code isn't right. Check it and try again.")
        default: SignInErrors.message(error)
        }
    }

    private func perform(_ operation: () async throws -> Void) async {
        guard !busy else { return }
        busy = true; error = nil
        defer { busy = false }
        do { try await operation() }
        catch is CancellationError { }
        catch { self.error = Self.message(for: error) }
    }
}
