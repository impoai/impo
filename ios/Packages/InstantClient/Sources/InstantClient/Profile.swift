import Foundation

/// The account's plan (contracts/subscriptions.md). The server is the only judge of it.
public struct AccountPlan: Decodable, Equatable, Sendable {
    public let tier: String
    public let since: Date?
    public let expiresAt: Date?
    public let willRenew: Bool?
    public let store: String?
    public let environment: String?
    public let duplicate: Bool?
    public let duplicateStores: [String]?

    public var isPro: Bool { tier == "pro" }
    /// The stores of the other subscriptions that charge now, empty when the server names none; nil while the account pays once.
    public var otherStores: [String]? { isPro && duplicate == true ? duplicateStores ?? [] : nil }

    public init(tier: String, since: Date? = nil, expiresAt: Date? = nil, willRenew: Bool? = nil, store: String? = nil, environment: String? = nil,
                duplicate: Bool? = nil, duplicateStores: [String]? = nil) {
        self.tier = tier; self.since = since; self.expiresAt = expiresAt; self.willRenew = willRenew; self.store = store; self.environment = environment
        self.duplicate = duplicate; self.duplicateStores = duplicateStores
    }

    private enum CodingKeys: String, CodingKey { case tier, since, expiresAt, willRenew, store, environment, duplicate, duplicateStores }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        tier = try c.decode(String.self, forKey: .tier)
        since = try c.decodeIfPresent(String.self, forKey: .since).flatMap(AccountPlan.date)
        expiresAt = try c.decodeIfPresent(String.self, forKey: .expiresAt).flatMap(AccountPlan.date)
        willRenew = try c.decodeIfPresent(Bool.self, forKey: .willRenew)
        store = try c.decodeIfPresent(String.self, forKey: .store)
        environment = try c.decodeIfPresent(String.self, forKey: .environment)
        duplicate = try? c.decodeIfPresent(Bool.self, forKey: .duplicate)
        duplicateStores = try? c.decodeIfPresent([String].self, forKey: .duplicateStores)
    }
}

extension AccountPlan {
    /// Server timestamps are ISO 8601 with or without fractional seconds.
    static func date(_ value: String) -> Date? {
        serverFractional.date(from: value) ?? serverWhole.date(from: value)
    }
    // Built once: creating a formatter is expensive. ISO8601DateFormatter is thread-safe; these are never mutated.
    nonisolated(unsafe) private static let serverFractional: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter(); formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]; return formatter
    }()
    nonisolated(unsafe) private static let serverWhole = ISO8601DateFormatter()
}

/// Account-level app profile. `onboarded` lets a returning account skip onboarding on any device.
/// `mode` is the effective mode and `plan` the plan behind it; both absent from older servers.
/// Language and region (contracts/client-protocol.md): `languages` is empty until set and both
/// `*Auto` flags default to true when an older server leaves them out.
public struct AccountProfile: Decodable, Equatable, Sendable {
    /// Nil from an older server; empty text clears the account's response preferences.
    public let customInstructions: String?
    public let accountId: String?
    public let mode: String?
    public let model: String?
    public let plan: AccountPlan?
    public let onboarded: Bool
    public let displayName: String?
    public let assistantName: String?
    public let avatarIndex: Int?
    public let languages: [String]
    public let locale: String?
    public let localeAuto: Bool
    public let timeZone: String?
    public let timeZoneAuto: Bool
    /// Public identifiers shared for profile research; nil from an older server, empty when none is set.
    public let links: ProfileLinks?
    /// False until the account saved links or chose Not now once, on any device; nil from an older server.
    public let linksPrompted: Bool?
    /// The user's city snapshot (`PATCH /profile` `location`); nil when none is kept.
    public let location: TodayLocation?
    /// The account agreed to the current AI data disclosure (contracts/client-protocol.md, AI data consent); nil from an older server.
    public let aiConsent: Bool?
    /// The person allowed Photo Recap in its consent prompt (contracts/client-protocol.md, Photo Recap consent); nil from an older server.
    public let photoConsent: Bool?
    /// The account may see Family (contracts/family.md, Feature gate); false when the field is absent.
    public let family: Bool
    /// The server hands out the on-device photo models (contracts/photo-intelligence.md, Turning search on); false when absent.
    public let photoModels: Bool
    /// The open space is in the Family chat preview (contracts/family-main-chat.md): in a Family, plain messages go to the
    /// members and only an explicit mention reaches the agent; in Personal, a gadget may be chosen. False when absent.
    public let familyChat: Bool
    public let speechInput: String?
    /// The person's choice for the audio of new Rewinds; nil until they choose.
    public let rewindAudio: RewindAudioChoice?
    /// The server knows the Rewind audio choice. False from a server before the choice existed, which keeps every
    /// Rewind's audio as before and refuses the field in `PATCH /profile`; an app then asks nothing.
    public let rewindAudioSupported: Bool
    public let deviceTranscription: Bool
    public let deviceNotes: Bool

    public init(onboarded: Bool, displayName: String? = nil, assistantName: String? = nil, avatarIndex: Int? = nil, mode: String? = nil, model: String? = nil, plan: AccountPlan? = nil, accountId: String? = nil,
                languages: [String] = [], locale: String? = nil, localeAuto: Bool = true, timeZone: String? = nil, timeZoneAuto: Bool = true, links: ProfileLinks? = nil, linksPrompted: Bool? = nil, customInstructions: String? = nil, location: TodayLocation? = nil, aiConsent: Bool? = nil, photoConsent: Bool? = nil, family: Bool = false, photoModels: Bool = false, familyChat: Bool = false, speechInput: String? = nil, rewindAudio: RewindAudioChoice? = nil, rewindAudioSupported: Bool = true, deviceTranscription: Bool = false, deviceNotes: Bool = false) {
        self.familyChat = familyChat
        self.speechInput = speechInput
        self.rewindAudio = rewindAudio
        self.rewindAudioSupported = rewindAudioSupported
        self.deviceTranscription = deviceTranscription
        self.deviceNotes = deviceNotes
        self.family = family
        self.photoModels = photoModels
        self.aiConsent = aiConsent
        self.photoConsent = photoConsent
        self.location = location
        self.customInstructions = customInstructions
        self.accountId = accountId
        self.mode = mode
        self.model = model
        self.plan = plan
        self.onboarded = onboarded
        self.displayName = displayName
        self.assistantName = assistantName
        self.avatarIndex = avatarIndex
        self.languages = languages
        self.locale = locale
        self.localeAuto = localeAuto
        self.timeZone = timeZone
        self.timeZoneAuto = timeZoneAuto
        self.links = links
        self.linksPrompted = linksPrompted
    }

    private enum CodingKeys: String, CodingKey { case accountId, mode, model, plan, onboarded, displayName, assistantName, avatarIndex, languages, locale, localeAuto, timeZone, timeZoneAuto, links, linksPrompted, customInstructions, location, aiConsent, photoConsent, family, photoModels, familyChat, speechInput, rewindAudio, deviceTranscription, deviceNotes }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        accountId = try c.decodeIfPresent(String.self, forKey: .accountId)
        mode = try c.decodeIfPresent(String.self, forKey: .mode)
        model = try c.decodeIfPresent(String.self, forKey: .model)
        plan = try c.decodeIfPresent(AccountPlan.self, forKey: .plan)
        onboarded = try c.decode(Bool.self, forKey: .onboarded)
        displayName = try c.decodeIfPresent(String.self, forKey: .displayName)
        assistantName = try c.decodeIfPresent(String.self, forKey: .assistantName)
        avatarIndex = try c.decodeIfPresent(Int.self, forKey: .avatarIndex)
        languages = try c.decodeIfPresent([String].self, forKey: .languages) ?? []
        locale = try c.decodeIfPresent(String.self, forKey: .locale)
        localeAuto = try c.decodeIfPresent(Bool.self, forKey: .localeAuto) ?? true
        timeZone = try c.decodeIfPresent(String.self, forKey: .timeZone)
        timeZoneAuto = try c.decodeIfPresent(Bool.self, forKey: .timeZoneAuto) ?? true
        links = try c.decodeIfPresent(ProfileLinks.self, forKey: .links)
        linksPrompted = try c.decodeIfPresent(Bool.self, forKey: .linksPrompted)
        customInstructions = try c.decodeIfPresent(String.self, forKey: .customInstructions)
        location = try? c.decodeIfPresent(TodayLocation.self, forKey: .location)
        aiConsent = try c.decodeIfPresent(Bool.self, forKey: .aiConsent)
        photoConsent = try? c.decodeIfPresent(Bool.self, forKey: .photoConsent)
        family = (try? c.decodeIfPresent(Bool.self, forKey: .family)) == true
        photoModels = (try? c.decodeIfPresent(Bool.self, forKey: .photoModels)) == true
        familyChat = (try? c.decodeIfPresent(Bool.self, forKey: .familyChat)) == true
        speechInput = try? c.decodeIfPresent(String.self, forKey: .speechInput)
        rewindAudio = ((try? c.decodeIfPresent(String.self, forKey: .rewindAudio)) ?? nil).flatMap(RewindAudioChoice.init(rawValue:))
        rewindAudioSupported = c.contains(.rewindAudio)
        deviceNotes = (try? c.decodeIfPresent(Bool.self, forKey: .deviceNotes)) == true
        deviceTranscription = (try? c.decodeIfPresent(Bool.self, forKey: .deviceTranscription)) == true
    }
}

/// What happens to a Rewind's audio once its transcript and Note are done: `keep` stores it so the transcript can
/// be played back, `delete` removes it. The person chooses before their first Rewind and can change it in Settings;
/// a change applies to Rewinds started after it.
public enum RewindAudioChoice: String, Codable, CaseIterable, Sendable {
    case keep, delete
}

/// The public identifiers a user shares so Impo can look them up (contracts/client-protocol.md,
/// Profile links and research). `PATCH /profile` takes the whole set; an empty field clears that link.
public struct ProfileLinks: Codable, Equatable, Sendable {
    public var github: String?
    public var x: String?
    public var linkedin: String?
    public var instagram: String?
    public var website: String?
    public var phone: String?

    public init(github: String? = nil, x: String? = nil, linkedin: String? = nil, instagram: String? = nil, website: String? = nil, phone: String? = nil) {
        self.github = github; self.x = x; self.linkedin = linkedin; self.instagram = instagram; self.website = website; self.phone = phone
    }

    /// The kinds in display order, with the label and placeholder each field shows.
    public enum Kind: String, CaseIterable, Codable, Sendable {
        case github, x, linkedin, instagram, website, phone
        public var title: String {
            switch self {
            case .github: "GitHub"
            case .x: "X"
            case .linkedin: "LinkedIn"
            case .instagram: "Instagram"
            case .website: String(localized: "Website", bundle: .module)
            case .phone: String(localized: "Phone", bundle: .module)
            }
        }
        public var placeholder: String {
            switch self {
            case .github: "username"
            case .x: "@username"
            case .linkedin: "linkedin.com/in/name"
            case .instagram: "@username"
            case .website: "yourname.com"
            case .phone: "+1 415 555 2671"
            }
        }
    }

    public subscript(kind: Kind) -> String? {
        get {
            switch kind {
            case .github: github
            case .x: x
            case .linkedin: linkedin
            case .instagram: instagram
            case .website: website
            case .phone: phone
            }
        }
        set {
            let value = newValue?.trimmingCharacters(in: .whitespacesAndNewlines)
            let clean = value?.isEmpty == true ? nil : value
            switch kind {
            case .github: github = clean
            case .x: x = clean
            case .linkedin: linkedin = clean
            case .instagram: instagram = clean
            case .website: website = clean
            case .phone: phone = clean
            }
        }
    }

    public var isEmpty: Bool { Kind.allCases.allSatisfy { self[$0] == nil } }
    /// The kinds that have a value, in display order.
    public var filled: [Kind] { Kind.allCases.filter { self[$0] != nil } }

    /// The public page a link points to, for a tappable row; phone numbers have none.
    public func url(for kind: Kind) -> URL? {
        guard let value = self[kind] else { return nil }
        switch kind {
        case .github: return URL(string: "https://github.com/\(value)")
        case .x: return URL(string: "https://x.com/\(value)")
        case .instagram: return URL(string: "https://www.instagram.com/\(value)/")
        case .linkedin: return URL(string: "https://www.linkedin.com/in/\(value.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? value)/")
        case .website: return URL(string: value)
        case .phone: return nil
        }
    }

    /// The request body: every kind is sent so a cleared field clears it on the server.
    var json: JSONValue {
        .object(Dictionary(uniqueKeysWithValues: Kind.allCases.map { ($0.rawValue, self[$0].map(JSONValue.string) ?? .null) }))
    }
}

/// `GET /profile/research`: what Impo found from the user's links (contracts/client-protocol.md).
public struct ProfileResearch: Decodable, Equatable, Sendable {
    public enum Status: String, Decodable, Sendable { case none, pending, running, completed, failed }
    public struct Fact: Decodable, Equatable, Sendable {
        public let text: String
        public let source: String?
        public init(text: String, source: String? = nil) { self.text = text; self.source = source }
    }
    public struct Suggestion: Decodable, Equatable, Sendable, Identifiable {
        public let title: String
        public let body: String
        public let prompt: String
        public var id: String { prompt }
        public init(title: String, body: String, prompt: String) { self.title = title; self.body = body; self.prompt = prompt }
    }
    public struct Source: Decodable, Equatable, Sendable {
        public let title: String
        public let url: String
    }
    public let status: Status
    public let found: Bool?
    public let headline: String?
    public let summary: String?
    public let facts: [Fact]
    public let suggestions: [Suggestion]
    public let sources: [Source]
    public let feedPostId: String?
    public let requestedAt: Date?
    public let completedAt: Date?

    public init(status: Status, found: Bool? = nil, headline: String? = nil, summary: String? = nil, facts: [Fact] = [], suggestions: [Suggestion] = [], sources: [Source] = [], feedPostId: String? = nil, requestedAt: Date? = nil, completedAt: Date? = nil) {
        self.status = status; self.found = found; self.headline = headline; self.summary = summary; self.facts = facts; self.suggestions = suggestions; self.sources = sources
        self.feedPostId = feedPostId; self.requestedAt = requestedAt; self.completedAt = completedAt
    }

    /// Research is still working; clients may poll.
    public var inProgress: Bool { status == .pending || status == .running }

    private enum CodingKeys: String, CodingKey { case status, found, headline, summary, facts, suggestions, sources, feedPostId, requestedAt, completedAt }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        status = (try? c.decode(Status.self, forKey: .status)) ?? .none
        found = try c.decodeIfPresent(Bool.self, forKey: .found)
        headline = try c.decodeIfPresent(String.self, forKey: .headline)
        summary = try c.decodeIfPresent(String.self, forKey: .summary)
        facts = try c.decodeIfPresent([Fact].self, forKey: .facts) ?? []
        suggestions = try c.decodeIfPresent([Suggestion].self, forKey: .suggestions) ?? []
        sources = try c.decodeIfPresent([Source].self, forKey: .sources) ?? []
        feedPostId = try c.decodeIfPresent(String.self, forKey: .feedPostId)
        requestedAt = try c.decodeIfPresent(String.self, forKey: .requestedAt).flatMap(AccountPlan.date)
        completedAt = try c.decodeIfPresent(String.self, forKey: .completedAt).flatMap(AccountPlan.date)
    }
}

/// The language and region fields of `PATCH /profile`; nil fields are left unchanged.
public struct LanguageRegionUpdate: Codable, Equatable, Sendable {
    public var languages: [String]?
    public var locale: String?
    public var localeAuto: Bool?
    public var timeZone: String?
    public var timeZoneAuto: Bool?

    public init(languages: [String]? = nil, locale: String? = nil, localeAuto: Bool? = nil, timeZone: String? = nil, timeZoneAuto: Bool? = nil) {
        self.languages = languages; self.locale = locale; self.localeAuto = localeAuto; self.timeZone = timeZone; self.timeZoneAuto = timeZoneAuto
    }

    public var isEmpty: Bool { self == LanguageRegionUpdate() }

    /// This update with `newer`'s fields written over it.
    public func merging(_ newer: LanguageRegionUpdate) -> LanguageRegionUpdate {
        LanguageRegionUpdate(languages: newer.languages ?? languages, locale: newer.locale ?? locale, localeAuto: newer.localeAuto ?? localeAuto,
                             timeZone: newer.timeZone ?? timeZone, timeZoneAuto: newer.timeZoneAuto ?? timeZoneAuto)
    }

    var json: [String: JSONValue] {
        var body: [String: JSONValue] = [:]
        if let languages { body["languages"] = .array(languages.map(JSONValue.string)) }
        if let locale { body["locale"] = .string(locale) }
        if let localeAuto { body["localeAuto"] = .bool(localeAuto) }
        if let timeZone { body["timeZone"] = .string(timeZone) }
        if let timeZoneAuto { body["timeZoneAuto"] = .bool(timeZoneAuto) }
        return body
    }
}

/// The languages an account can speak (contracts/client-protocol.md, Language and region).
public enum AccountLanguages {
    public static let supported: [(tag: String, name: String)] = [
        ("en-US", "English"), ("zh-CN", "简体中文"), ("zh-TW", "繁體中文"), ("ja-JP", "日本語"), ("ko-KR", "한국어"),
        ("es-ES", "Español"), ("fr-FR", "Français"), ("de-DE", "Deutsch"), ("pt-BR", "Português"),
    ]
    public static let maximum = 3
    public static let fallback = "en-US"

    public static func name(_ tag: String) -> String { supported.first { $0.tag == tag }?.name ?? tag }

    /// The closest supported language for a BCP 47 tag, or nil. For Chinese an explicit script decides
    /// (Hant → zh-TW, Hans → zh-CN); without one, TW, HK and MO map to zh-TW and any other zh to zh-CN.
    public static func match(_ tag: String) -> String? {
        if supported.contains(where: { $0.tag == tag }) { return tag }
        let parts = tag.replacingOccurrences(of: "_", with: "-").split(separator: "-").map { $0.lowercased() }
        guard let base = parts.first else { return nil }
        if base == "zh" {
            // An explicit script decides; without one, TW, HK and MO are Traditional.
            let subtags = parts.dropFirst()
            if subtags.contains("hant") { return "zh-TW" }
            if subtags.contains("hans") { return "zh-CN" }
            return subtags.contains { ["tw", "hk", "mo"].contains($0) } ? "zh-TW" : "zh-CN"
        }
        return supported.first { $0.tag.split(separator: "-")[0].lowercased() == base }?.tag
    }
}

/// What this device says about language and region.
public struct DeviceRegion: Equatable, Sendable {
    public var language: String
    public var locale: String
    public var timeZone: String

    public init(language: String, locale: String, timeZone: String) { self.language = language; self.locale = locale; self.timeZone = timeZone }

    public static var current: DeviceRegion {
        DeviceRegion(language: Locale.preferredLanguages.first ?? AccountLanguages.fallback,
                     locale: bcp47(Locale.current), timeZone: TimeZone.current.identifier)
    }

    /// A BCP 47 tag the API accepts: Unicode extensions such as `-u-rg-gbzzzz` are dropped.
    public static func bcp47(_ locale: Locale) -> String {
        var tags: [Substring] = []
        for part in locale.identifier(.bcp47).split(separator: "-") {
            if part.count == 1 || tags.count == 4 { break }
            tags.append(part)
        }
        let tag = tags.joined(separator: "-")
        return tag.isEmpty || tag.count > 35 ? AccountLanguages.fallback : tag
    }

    /// The one update that brings `profile` in line with this device, or nil when nothing differs. A value that is not
    /// set yet is filled once also where it is not Automatic (a Family's, contracts/client-protocol.md).
    public func update(for profile: AccountProfile) -> LanguageRegionUpdate? {
        var update = LanguageRegionUpdate()
        if profile.languages.isEmpty { update.languages = [AccountLanguages.match(language) ?? AccountLanguages.fallback] }
        if profile.localeAuto || profile.locale == nil, profile.locale != locale { update.locale = locale }
        if profile.timeZoneAuto || profile.timeZone == nil, profile.timeZone != timeZone { update.timeZone = timeZone }
        return update.isEmpty ? nil : update
    }
}

/// `POST /subscription/apple` answers with the plan the signed transaction grants.
public struct PlanResponse: Decodable, Equatable, Sendable {
    public let plan: AccountPlan
}

/// A model in the signed-in Power list and Debug catalog (contracts/model-modes.md).
public struct AgentModelChoice: Decodable, Equatable, Sendable, Identifiable {
    public let id: String
    public let name: String
    public let maker: String
    public init(id: String, name: String, maker: String) { self.id = id; self.name = name; self.maker = maker }
    public var makerName: String {
        switch maker {
        case "anthropic": "Anthropic"
        case "openai": "OpenAI"
        case "google": "Google"
        case "xai": "xAI"
        case "deepseek": "DeepSeek"
        case "zhipu": "Zhipu"
        case "alibaba": "Alibaba"
        case "moonshot": "Moonshot"
        case "rebyte": "Rebyte"
        default: String(localized: "Other", bundle: .module)
        }
    }
}

public struct ModelCatalog: Decodable, Equatable, Sendable {
    public let power: [AgentModelChoice]
    public let catalog: [AgentModelChoice]
    public let admin: Bool?
    public init(power: [AgentModelChoice], catalog: [AgentModelChoice], admin: Bool? = nil) {
        self.power = power; self.catalog = catalog; self.admin = admin
    }
    public func selectedID(_ model: String?) -> String? { model ?? power.first?.id }
    public func summary(mode: String, model: String?) -> String {
        guard mode == "Power" else { return String(localized: "Balanced", bundle: .module) }
        let id = selectedID(model)
        let choice = power.first { $0.id == id } ?? (admin == true ? catalog.first { $0.id == id } : nil)
        return choice.map { String(localized: "Power · \(String(describing: $0.name))", bundle: .module) } ?? String(localized: "Power", bundle: .module)
    }
}


public enum AccountNameRules {
    public static let limit = 100

    public static func needsName(_ confirmedName: String?) -> Bool {
        confirmedName?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == true
    }

    public static func validName(_ raw: String) -> String? {
        let name = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, name.utf16.count <= limit, !name.contains("\u{0}") else { return nil }
        return name
    }

    public static func signInName(first: String?, last: String?) -> String {
        let parts = [first, last].compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        var length = 0
        return String(parts.joined(separator: " ").prefix { character in
            length += String(character).utf16.count
            return length <= limit
        })
    }
}
