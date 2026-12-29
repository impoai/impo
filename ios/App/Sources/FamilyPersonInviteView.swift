import Foundation
import InstantClient

enum PersonInviteInput {
    static func parse(_ input: String, region: String) -> FamilyInviteContact? {
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty, !value.unicodeScalars.contains(where: CharacterSet.controlCharacters.contains) else { return nil }
        if value.contains("@") {
            guard value.utf16.count <= 254,
                  value.range(of: #"^[^@\s]+@[^@\s]+\.[^@\s]+$"#, options: .regularExpression) != nil else { return nil }
            return .email(value.lowercased())
        }
        guard phoneCharacters(value), value.dropFirst().allSatisfy({ $0 != "+" }),
              let phone = PhoneNumbers.e164(value, region: region) else { return nil }
        return .phone(phone)
    }

    static func showsCountry(_ input: String) -> Bool {
        let value = input.trimmingCharacters(in: .whitespacesAndNewlines)
        return !value.hasPrefix("+") && phoneCharacters(value)
    }

    private static func phoneCharacters(_ value: String) -> Bool {
        value.allSatisfy { $0.isWhitespace || ($0.isASCII && ($0.isNumber || "+()-.".contains($0))) }
    }
}
