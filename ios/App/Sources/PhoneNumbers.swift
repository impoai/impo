import Foundation
import PhoneNumberKit

/// Country list, as-you-type formatting and validation for the phone field, all from PhoneNumberKit's metadata.
enum PhoneNumbers {
    struct Country: Identifiable, Hashable {
        let id: String
        let name: String
        let dialCode: UInt64
        var flag: String { PhoneNumbers.flag(id) }
    }

    /// Pinned above the A–Z list in the country sheet.
    static let pinned = ["US", "CA"]
    nonisolated(unsafe) private static let utility = PhoneNumberUtility()

    static let countries: [Country] = utility.allCountries().compactMap { region in
        guard region != "001", let code = utility.countryCode(for: region) else { return nil }
        return Country(id: region, name: Locale.current.localizedString(forRegionCode: region) ?? region, dialCode: code)
    }
    .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }

    static func country(_ region: String) -> Country? { countries.first { $0.id == region } }

    /// The device region when it has phone metadata, otherwise the United States.
    static func defaultRegion(_ locale: Locale = .current) -> String {
        guard let region = locale.region?.identifier, country(region) != nil else { return "US" }
        return region
    }

    static func flag(_ region: String) -> String {
        String(String.UnicodeScalarView(region.uppercased().unicodeScalars.compactMap { UnicodeScalar(127_397 + $0.value) }))
    }

    /// Countries whose name, ISO code or dial code matches the query; names starting with it come first.
    static func search(_ query: String) -> [Country] {
        let query = query.trimmingCharacters(in: .whitespaces)
        guard !query.isEmpty else { return countries }
        let digits = query.filter(\.isNumber)
        let matches = countries.filter {
            $0.name.localizedCaseInsensitiveContains(query) || $0.id.caseInsensitiveCompare(query) == .orderedSame
                || (!digits.isEmpty && String($0.dialCode).hasPrefix(digits))
        }
        let leading = matches.filter { $0.name.lowercased().hasPrefix(query.lowercased()) }
        return leading + matches.filter { !leading.contains($0) }
    }

    /// Formats typed text for the national field. Text starting with + picks the country from its dial code
    /// and keeps only the national part.
    static func entry(_ text: String, region: String) -> (region: String, national: String) {
        let trimmed = text.trimmingCharacters(in: .whitespaces)
        var region = region
        var digits = trimmed.filter { $0.isASCII && $0.isNumber }
        if trimmed.hasPrefix("+") {
            if let number = try? utility.parse("+" + digits), let detected = utility.getRegionCode(of: number) {
                return (detected, utility.format(number, toType: .national))
            }
            let detector = PartialFormatter(utility: utility, defaultRegion: region, withPrefix: true)
            _ = detector.formatPartial("+" + digits)
            let parsed = (try? utility.parse("+" + digits, ignoreType: true)).flatMap(utility.getRegionCode)
            let detected = parsed ?? detector.currentRegion
            if let code = utility.countryCode(for: detected), digits.hasPrefix(String(code)) {
                region = detected
                digits = String(digits.dropFirst(String(code).count))
            }
        }
        let formatter = PartialFormatter(utility: utility, defaultRegion: region, withPrefix: false)
        return (region, formatter.formatPartial(digits))
    }

    /// E.164 for a valid number, otherwise nil. Text starting with + carries its own country.
    static func e164(_ text: String, region: String) -> String? {
        guard let number = try? utility.parse(text, withRegion: region) else { return nil }
        return utility.format(number, toType: .e164)
    }

    /// "🇺🇸 +1 415 555 0100" for showing where a code was sent.
    static func display(_ e164: String) -> String {
        guard let number = try? utility.parse(e164, ignoreType: true) else { return e164 }
        let text = utility.format(number, toType: .international).replacingOccurrences(of: "-", with: " ")
        guard let region = utility.getRegionCode(of: number) else { return text }
        return flag(region) + " " + text
    }

    /// A mobile example in national format, used as the placeholder.
    static func example(_ region: String) -> String {
        utility.getFormattedExampleNumber(forCountry: region, ofType: .mobile, withFormat: .national, withPrefix: false) ?? String(localized: "Phone number")
    }
}
