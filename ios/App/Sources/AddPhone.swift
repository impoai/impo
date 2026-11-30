import ClerkKit
import Foundation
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
}

@MainActor
struct ClerkAddPhoneService: AddPhoneService {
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
    private let service: any AddPhoneService

    init(service: any AddPhoneService = ClerkAddPhoneService()) { self.service = service }

    func sendCode(to input: String) async {
        await perform {
            guard let number = PhoneNumbers.e164(input, region: "US") else { throw PasswordSignInError("Enter a valid phone number.") }
            var entry = self.service.unverifiedEntry(for: number)
            if entry == nil { entry = try await self.service.create(phoneNumber: number) }
            guard let entry else { return }
            self.pending = try await self.service.sendCode(entry)
            self.step = .code
        }
    }

    func resend() async {
        guard let pending else { return }
        await perform { self.pending = try await self.service.sendCode(pending) }
    }

    func verify(code: String) async {
        await perform {
            guard let pending = self.pending else { throw PasswordSignInError("Send a verification code first.") }
            let code = code.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !code.isEmpty else { throw PasswordSignInError("Enter your verification code.") }
            _ = try await self.service.verify(pending, code: code)
            try await self.service.reloadUser()
            self.step = .done
        }
    }

    func changeNumber() { guard !busy else { return }; pending = nil; error = nil; step = .phone }

    /// "Not now": remember the skip on the account. A failed save still closes; the caller hides it for this launch.
    func skip() async {
        guard !busy else { return }
        busy = true
        defer { busy = false }
        try? await service.saveSkip()
    }

    static func message(for error: Error) -> String {
        switch (error as? ClerkAPIError)?.code {
        case "form_identifier_exists": "This number already belongs to another Impo account."
        case "form_code_incorrect": "That code isn't right. Check it and try again."
        default: error.localizedDescription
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
