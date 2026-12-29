import Foundation

// contracts/family-everyday.md, Map: every member shares where they are with their Family unless they turn it off.
// Phones report the points they measure; the Family keeps them as a trail, and the map shows each member's latest point.

/// A point a phone measured, in WGS-84 as Core Location gives it.
public struct FamilyLocation: Decodable, Equatable, Hashable, Sendable {
    public let latitude: Double
    public let longitude: Double
    /// Horizontal accuracy in metres.
    public let accuracy: Double
    public let at: String
    /// The place the reporting phone named, when it could.
    public let place: String?

    public init(latitude: Double, longitude: Double, accuracy: Double, at: String, place: String? = nil) {
        self.latitude = latitude; self.longitude = longitude; self.accuracy = accuracy; self.at = at; self.place = place
    }
    public var date: Date? { FamilyDates.parse(at) }
}

public struct FamilyLocationControl: Decodable, Hashable, Sendable {
    public let point: GroupCoordinate?
}

public struct GroupCoordinate: Decodable, Hashable, Sendable {
    public let latitude: Double
    public let longitude: Double

    public init?(_ input: String) {
        let values = input.replacingOccurrences(of: "，", with: ",").components(separatedBy: ",")
        guard values.count == 2,
              let lat = Double(values[0].trimmingCharacters(in: .whitespacesAndNewlines)), (-90...90).contains(lat),
              let lon = Double(values[1].trimmingCharacters(in: .whitespacesAndNewlines)), (-180...180).contains(lon) else { return nil }
        latitude = lat
        longitude = lon
    }

    public init(displayLatitude: Double, displayLongitude: Double) {
        var lat = displayLatitude, lon = displayLongitude
        for _ in 0..<4 {
            let shown = FamilyGeo.display(lat, lon)
            lat += displayLatitude - shown.latitude
            lon += displayLongitude - shown.longitude
        }
        latitude = lat
        longitude = lon
    }

    public var text: String { String(format: "%.6f, %.6f", locale: Locale(identifier: "en_US_POSIX"), latitude, longitude) }
}

/// An active member and their latest point; `location` is nil before their first report and while `sharing` is off.
public struct FamilyMemberLocation: Decodable, Equatable, Hashable, Identifiable, Sendable {
    public let person: FamilyPerson
    public let role: String
    public let sharing: Bool
    public let location: FamilyLocation?
    public let locationControl: FamilyLocationControl?
    public var id: String { person.userId }

    public init(person: FamilyPerson, role: String, sharing: Bool = false, location: FamilyLocation?) {
        self.person = person; self.role = role; self.sharing = sharing; self.location = sharing ? location : nil
        self.locationControl = nil
    }

    private enum CodingKeys: String, CodingKey { case person, role, sharing, location, locationControl }
    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        person = try c.decode(FamilyPerson.self, forKey: .person); role = try c.decode(String.self, forKey: .role)
        sharing = try c.decodeIfPresent(Bool.self, forKey: .sharing) ?? false
        location = sharing ? try c.decodeIfPresent(FamilyLocation.self, forKey: .location) : nil
        locationControl = person.isSelf ? try c.decodeIfPresent(FamilyLocationControl.self, forKey: .locationControl) : nil
    }
}

/// One member's points over a time, oldest first (`GET /family/locations/trail`); none while they do not share.
public struct FamilyTrail: Decodable, Equatable, Sendable {
    public let person: FamilyPerson
    public let sharing: Bool
    public let from: String
    public let to: String
    public let points: [FamilyLocation]
    /// More than the server returns at once: only the first 1000 points are here.
    public let truncated: Bool

    public init(person: FamilyPerson, sharing: Bool = true, from: String, to: String, points: [FamilyLocation], truncated: Bool = false) {
        self.person = person; self.sharing = sharing; self.from = from; self.to = to; self.points = points; self.truncated = truncated
    }
}

/// A trail link in a Family's reply (contracts/reply-parts.md, Trail links):
/// `ai.impo://family/trail/<member_id>?from=<time>&to=<time>`.
public struct FamilyTrailLink: Equatable, Hashable, Sendable {
    public let member: String
    public let from: String
    public let to: String

    public init?(_ address: String) {
        guard let url = URLComponents(string: address), url.scheme?.lowercased() == "ai.impo", url.host?.lowercased() == "family" else { return nil }
        let path = url.path.split(separator: "/").map(String.init)
        guard path.count == 2, path[0] == "trail", UUID(uuidString: path[1]) != nil else { return nil }
        let items = Dictionary(url.queryItems?.map { ($0.name, $0.value ?? "") } ?? [], uniquingKeysWith: { first, _ in first })
        // `+` stays a plus sign in a URL query (RFC 3986), so an offset like +08:00 survives.
        guard let from = items["from"], let to = items["to"], let start = FamilyDates.parse(from), let end = FamilyDates.parse(to), start < end else { return nil }
        // Sent again as UTC: a `+` in a query reaches the server as a space.
        member = path[1].lowercased(); self.from = FamilyDates.string(start); self.to = FamilyDates.string(end)
    }
}

/// A point to report. The id is chosen once, so a retry of the same point is stored once.
public struct FamilyLocationPoint: Equatable, Sendable {
    public let id: String
    public let latitude: Double
    public let longitude: Double
    public let accuracy: Double
    public let at: Date
    /// The place the phone named for it; nil when it could not.
    public var place: String?
    /// Whether naming was tried; a point is sent only after.
    public var named: Bool

    public init(id: String = UUID().uuidString.lowercased(), latitude: Double, longitude: Double, accuracy: Double, at: Date, place: String? = nil, named: Bool = false) {
        self.id = id; self.latitude = latitude; self.longitude = longitude; self.accuracy = accuracy; self.at = at; self.place = place; self.named = named
    }
    var json: JSONValue {
        var fields: [String: JSONValue] = ["id": .string(id), "latitude": .number(latitude), "longitude": .number(longitude),
                                           "accuracy": .number(max(0, accuracy)), "at": .string(FamilyDates.string(at))]
        if let place, !place.isEmpty { fields["place"] = .string(String(place.prefix(200))) }
        return .object(fields)
    }
}

public extension InstantClient {
    /// Every active member and their latest point (`GET /family/locations`).
    func familyLocations() async throws -> [FamilyMemberLocation] {
        struct Response: Decodable { let members: [FamilyMemberLocation] }
        let response: Response = try await send("GET", ["family", "locations"])
        return response.members
    }

    /// Reports up to 100 points (`POST /family/locations`); answers how many were new. 409 `location_not_shared` while
    /// the person's sharing is off.
    @discardableResult
    func reportFamilyLocations(_ points: [FamilyLocationPoint]) async throws -> Int {
        struct Response: Decodable { let stored: Int }
        let response: Response = try await send("POST", ["family", "locations"], body: .object(["points": .array(points.map(\.json))]))
        return response.stored
    }

    @discardableResult
    func setFixedGroupLocation(_ point: GroupCoordinate) async throws -> FamilyLocationControl {
        let value: JSONValue = .object(["latitude": .number(point.latitude), "longitude": .number(point.longitude)])
        return try await send("PUT", ["family", "locations", "fixed"], body: .object(["point": value]))
    }

    /// Turns the person's own sharing on or off (`PUT /family/locations/sharing`); answers the new value.
    @discardableResult
    func setFamilyLocationSharing(_ sharing: Bool) async throws -> Bool {
        struct Response: Decodable { let sharing: Bool }
        let response: Response = try await send("PUT", ["family", "locations", "sharing"], body: .object(["sharing": .bool(sharing)]))
        return response.sharing
    }

    /// One member's points in a range (`GET /family/locations/trail`).
    func familyTrail(_ link: FamilyTrailLink) async throws -> FamilyTrail {
        try await familyTrail(member: link.member, from: link.from, to: link.to)
    }

    /// One member's points from `from` to `to`, at most 7 days apart: the Location tab's stays and today's places.
    func familyTrail(member: String, from: Date, to: Date) async throws -> FamilyTrail {
        try await familyTrail(member: member.lowercased(), from: FamilyDates.string(from), to: FamilyDates.string(to))
    }

    private func familyTrail(member: String, from: String, to: String) async throws -> FamilyTrail {
        struct Response: Decodable { let trail: FamilyTrail }
        let response: Response = try await send("GET", ["family", "locations", "trail"],
            query: [URLQueryItem(name: "member", value: member), URLQueryItem(name: "from", value: from), URLQueryItem(name: "to", value: to)])
        return response.trail
    }
}

/// How long a member has been where they are now, for the Location tab (contracts/family-everyday.md, Map, In the iOS
/// app). Only for showing; the agent reads the raw points. Phones report only while the Family's Home is open, and once on
/// opening the Family after 2 hours, so "since" is the first point of the latest run of points at this place: the member may
/// have left and come back between two points.
public enum FamilyStays {
    /// A point this far from the latest one, or nearer, is the same place: 150 m, or more when either point is rough.
    public static let samePlace = 150.0
    /// A point rougher than this neither starts nor ends a stay (a first fix from a cell tower).
    public static let roughest = 500.0

    /// When the member arrived where `latest` is: walking back from the newest point, the oldest point of the run that
    /// stayed at this place. `points` are oldest first, as a trail has them. Nil when `latest` has no time.
    public static func since(_ points: [FamilyLocation], latest: FamilyLocation) -> Date? {
        guard let end = latest.date else { return nil }
        var since = end
        for point in points.reversed() {
            guard let date = point.date, date <= end, point.accuracy <= roughest else { continue }
            let limit = max(samePlace, point.accuracy + latest.accuracy)
            if FamilyGeo.distance(point.latitude, point.longitude, latest.latitude, latest.longitude) > limit { break }
            since = date
        }
        return since
    }

    /// "4 min", "2 h 5 min", "17 h", "3 days": how long a stay has lasted.
    public static func duration(_ seconds: TimeInterval) -> String {
        let minutes = Int(max(0, seconds) / 60)
        switch minutes {
        case ..<1: return "1 min"
        case ..<60: return String(localized: "\(minutes) min", bundle: .module)
        case ..<(48 * 60):
            let hours = minutes / 60, rest = minutes % 60
            return rest == 0 || hours >= 10 ? String(localized: "\(hours) h", bundle: .module) : String(localized: "\(hours) h \(rest) min", bundle: .module)
        default: return String(localized: "\(minutes / (24 * 60)) days", bundle: .module)
        }
    }
}

public extension SyncResource {
    static let familyLocations = "familyLocations"
}

/// When a phone reports, and the points that wait to be sent (contracts/family-everyday.md, Map, In the iOS app).
public struct FamilyLocationQueue: Equatable, Sendable {
    /// A point is reported when it starts, after a move of this many metres (at most once a minute), every 5 minutes,
    /// and when it is more than twice as accurate as the last one: a first fix is often coarse (cell or Wi-Fi) and
    /// the precise one follows seconds later.
    public static let minimumMove = 50.0
    public static let minimumInterval: TimeInterval = 60
    public static let refreshInterval: TimeInterval = 300
    /// Points per request, as the server takes them.
    public static let batch = 100
    /// Points kept while sending fails; the oldest are dropped first.
    public static let kept = 500

    public private(set) var pending: [FamilyLocationPoint] = []
    /// The last point taken for reporting, sent or not.
    public private(set) var last: FamilyLocationPoint?

    public init() {}

    /// Takes a measured point when the rules say it is worth reporting; answers whether it was taken.
    @discardableResult
    public mutating func offer(_ point: FamilyLocationPoint) -> Bool {
        if let last {
            let elapsed = point.at.timeIntervalSince(last.at)
            let moved = FamilyGeo.distance(last.latitude, last.longitude, point.latitude, point.longitude)
            let sharper = point.accuracy < last.accuracy / 2
            guard sharper || elapsed >= Self.refreshInterval || (moved >= Self.minimumMove && elapsed >= Self.minimumInterval) else { return false }
        }
        last = point
        pending.append(point)
        if pending.count > Self.kept { pending.removeFirst(pending.count - Self.kept) }
        return true
    }

    /// The next request's points, oldest first: those whose place naming was tried, up to the first that waits for it.
    public var next: [FamilyLocationPoint] { Array(pending.prefix { $0.named }.prefix(Self.batch)) }

    /// The oldest point whose place has not been tried yet.
    public var unnamed: FamilyLocationPoint? { pending.first { !$0.named } }

    /// Records the place found for a point (nil: none could be found); either way it can be sent now.
    public mutating func name(_ id: String, place: String?) {
        guard let index = pending.firstIndex(where: { $0.id == id }) else { return }
        pending[index].place = place; pending[index].named = true
    }

    /// Drops points the server answered for.
    public mutating func sent(_ points: [FamilyLocationPoint]) {
        let ids = Set(points.map(\.id))
        pending.removeAll { ids.contains($0.id) }
    }

    /// Leaving a Family or the account: nothing waits to be sent anywhere else.
    public mutating func reset() { pending = []; last = nil }
}

/// One point when a Family opens after a quiet spell (contracts/family-everyday.md, In the iOS app): when this phone
/// has sent no point for 2 hours, it takes the first fix of 100 m or better, else the best one within 30 s, and
/// sends that one point. It never asks for permission and is not retried until the Family opens again.
public struct FamilyLocationCheckIn: Equatable, Sendable {
    public static let interval: TimeInterval = 2 * 3600
    public static let goodAccuracy = 100.0
    public static let window: TimeInterval = 30

    /// Due when this phone sent no point yet, when its last one is 2 hours old or more, or when the clock went back
    /// before it.
    public static func isDue(lastSent: Date?, now: Date) -> Bool {
        guard let lastSent else { return true }
        let elapsed = now.timeIntervalSince(lastSent)
        return elapsed >= interval || elapsed < 0
    }

    /// The most accurate fix so far, sent when the window ends without a good one.
    public private(set) var best: FamilyLocationPoint?

    public init() {}

    /// Takes a fix: answers it when it is accurate enough to send now, else keeps it if it is the best so far.
    public mutating func offer(_ point: FamilyLocationPoint) -> FamilyLocationPoint? {
        guard point.accuracy >= 0 else { return nil }
        if point.accuracy <= Self.goodAccuracy { return point }
        if best.map({ point.accuracy < $0.accuracy }) ?? true { best = point }
        return nil
    }
}

/// When this phone last sent a point for an account and Family (the newest sent point's time, on the phone's clock),
/// for the check-in's 2 hours. Signing out removes it with the app's other `instant.` keys.
public enum FamilyLocationSent {
    static func name(_ key: String) -> String { "instant.familyLocationSent." + key }

    public static func last(_ key: String, defaults: UserDefaults = .standard) -> Date? {
        defaults.object(forKey: name(key)) as? Date
    }

    /// Records points the server stored. An older batch sent later keeps the newer time, unless that time is ahead of
    /// the clock.
    public static func record(_ points: [FamilyLocationPoint], key: String, now: Date = Date(), defaults: UserDefaults = .standard) {
        guard let newest = points.map(\.at).max() else { return }
        if let last = last(key, defaults: defaults), last > newest, last <= now { return }
        defaults.set(newest, forKey: name(key))
    }
}

public enum FamilyGeo {
    /// Great-circle distance in metres.
    public static func distance(_ lat1: Double, _ lon1: Double, _ lat2: Double, _ lon2: Double) -> Double {
        let r = 6_371_000.0, p1 = lat1 * .pi / 180, p2 = lat2 * .pi / 180
        let dp = (lat2 - lat1) * .pi / 180, dl = (lon2 - lon1) * .pi / 180
        let a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }

    /// Mainland China, where map tiles use GCJ-02. Hong Kong, Macau and Taiwan are outside it.
    public static func inMainlandChina(_ latitude: Double, _ longitude: Double) -> Bool {
        guard (72.004...137.8347).contains(longitude), (0.8293...55.8271).contains(latitude) else { return false }
        if (113.8...114.5).contains(longitude), (22.13...22.57).contains(latitude) { return false }   // Hong Kong
        if (113.52...113.6).contains(longitude), (22.1...22.22).contains(latitude) { return false }   // Macau
        if (119.3...122.3).contains(longitude), (21.8...25.4).contains(latitude) { return false }     // Taiwan
        return true
    }

    /// Where a WGS-84 point shows on the map: in mainland China the map is drawn in GCJ-02, so the point is shifted
    /// the same way (the published conversion, about 1–2 m error); elsewhere it is unchanged. Stored points stay WGS-84.
    public static func display(_ latitude: Double, _ longitude: Double) -> (latitude: Double, longitude: Double) {
        guard inMainlandChina(latitude, longitude) else { return (latitude, longitude) }
        let a = 6_378_245.0, ee = 0.006_693_421_622_965_943
        let x = longitude - 105, y = latitude - 35
        var dLat = -100 + 2 * x + 3 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        dLat += (20 * sin(6 * x * .pi) + 20 * sin(2 * x * .pi)) * 2 / 3
        dLat += (20 * sin(y * .pi) + 40 * sin(y / 3 * .pi)) * 2 / 3
        dLat += (160 * sin(y / 12 * .pi) + 320 * sin(y * .pi / 30)) * 2 / 3
        var dLon = 300 + x + 2 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        dLon += (20 * sin(6 * x * .pi) + 20 * sin(2 * x * .pi)) * 2 / 3
        dLon += (20 * sin(x * .pi) + 40 * sin(x / 3 * .pi)) * 2 / 3
        dLon += (150 * sin(x / 12 * .pi) + 300 * sin(x / 30 * .pi)) * 2 / 3
        let radLat = latitude / 180 * .pi
        var magic = sin(radLat)
        magic = 1 - ee * magic * magic
        let sqrtMagic = sqrt(magic)
        dLat = (dLat * 180) / ((a * (1 - ee)) / (magic * sqrtMagic) * .pi)
        dLon = (dLon * 180) / (a / sqrtMagic * cos(radLat) * .pi)
        return (latitude + dLat, longitude + dLon)
    }

    /// How long ago a point was measured: "Now", "4 min ago", "2 h ago", "Yesterday", "3 days ago".
    public static func ago(_ date: Date, now: Date = Date()) -> String {
        let seconds = max(0, now.timeIntervalSince(date))
        switch seconds {
        case ..<60: return String(localized: "Now", bundle: .module)
        case ..<3600: return String(localized: "\(Int(seconds / 60)) min ago", bundle: .module)
        case ..<86_400: return String(localized: "\(Int(seconds / 3600)) h ago", bundle: .module)
        case ..<172_800: return String(localized: "Yesterday", bundle: .module)
        default: return String(localized: "\(Int(seconds / 86_400)) days ago", bundle: .module)
        }
    }
}
