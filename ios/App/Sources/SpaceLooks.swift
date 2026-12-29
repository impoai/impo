import SwiftUI
import UIKit
import CryptoKit
import InstantClient

/// One person in a Family's kept look.
struct LookPerson: Codable, Equatable, Sendable {
    var name: String
    var imageUrl: String?
    var isSelf: Bool? = nil
}

struct SpaceLook: Codable, Equatable, Sendable {
    var mode: String?
    var familyName: String?
    /// Nil until the Family's members were read once on this device.
    var people: [LookPerson]?
    var role: String?
    var memberCount: Int?
    var picture: GroupPicture?
    var boosted: Bool?
}

/// Every kept look of one signed-in account on one server, and whether its switch showed at the last launch.
/// Another account never reads them; signing out drops them with the rest of the account's `instant.` keys.
struct KeptSpaces: Codable, Equatable, Sendable {
    var account: String
    var switchShown = false
    /// The Families listed last, in `GET /contexts` order: the switch's menu before this launch's list answers.
    var families: [String] = []
    /// By `SpaceLookRules.key`: "personal", or a Family's owner id in lower case.
    var looks: [String: SpaceLook] = [:]
    var activity: [String: Date]?
    var viewerID: String?
    var lastMessages: [String: SpaceLastMessageState]?
    var reconciledSends: [String: GroupPreview.Outgoing]?
}

/// What the switch draws now: only the open space, from its own look.
struct SwitchLook: Equatable {
    enum Picture: Equatable {
        /// Not known yet: an empty slot of the same size.
        case none
        case agent
        case faces([LookPerson])
        case sticker(GroupPicture)
    }
    var picture: Picture
    /// Nil until known; the slot keeps its height.
    var name: String?
    /// How many people joined the Family; nil in Personal and while unknown.
    var people: Int? = nil
}

enum SpaceLookRules {
    static let personal = "personal"
    static func key(_ owner: String?) -> String { owner?.lowercased() ?? personal }

    /// The kept looks of this account; nothing for another account, or with nobody signed in.
    static func kept(_ spaces: KeptSpaces?, account: String?) -> KeptSpaces? {
        guard let account, let spaces, spaces.account == account else { return nil }
        return spaces
    }

    /// A Family's people as its look keeps them: those who joined, the reader first. Invites still waiting are not in it.
    static func people(_ members: [FamilyMember]) -> [LookPerson] {
        let joined = members.filter { $0.status == "active" }.compactMap(\.person)
        return (joined.filter(\.isSelf) + joined.filter { !$0.isSelf }).map {
            LookPerson(name: $0.name, imageUrl: $0.imageUrl, isSelf: $0.isSelf ? true : nil)
        }
    }

    /// The Family read this launch (`GET /family` and its members, which always answer together).
    struct ReadFamily: Equatable {
        let id: String
        let name: String
        let people: [LookPerson]
        var picture: GroupPicture? = nil
        var boosted: Bool? = nil
    }

    /// The switch's look of the open space (`owner` nil is Personal).
    /// - A Family takes its name from the context list, else from this launch's read of that same Family, else from its
    ///   kept look; its faces from this launch's read of that same Family, else from its kept look. Another Family's read
    ///   (the one read last, for a super admin in several) is never used.
    static func look(owner: String?, listedName: String?, listedPicture: GroupPicture?? = nil,
                     read: ReadFamily?, kept: SpaceLook?) -> SwitchLook {
        guard let owner = owner?.lowercased() else {
            return SwitchLook(picture: .agent, name: String(localized: "Impo"))
        }
        let own = read?.id.lowercased() == owner ? read : nil
        let people = own?.people ?? kept?.people
        let ownPicture: GroupPicture?? = own.map { $0.picture }
        let groupPicture = ownPicture ?? listedPicture ?? kept?.picture
        let picture: SwitchLook.Picture = if let groupPicture { .sticker(groupPicture) }
            else { people.map { $0.isEmpty ? .none : .faces(Array($0.prefix(9))) } ?? .none }
        return SwitchLook(picture: picture, name: listedName ?? own?.name ?? kept?.familyName, people: people?.count ?? kept?.memberCount)
    }

    /// Whether Main Chat's centre is the switch. A Family that is open always shows it. Before this launch's profile
    /// answers (`gate` nil) it shows when this account had it at the last launch; this launch's profile and Family reads
    /// can then only take it away: `family` absent hides it, and once the Family reads answered, so does having no
    /// Family, no invite and no way to create one (`rows`). A failed read takes nothing away.
    static func switchShown(gate: Bool?, keptShown: Bool, familyOpen: Bool, loaded: Bool, rows: Bool) -> Bool {
        if gate == false { return false }
        if familyOpen { return true }
        if gate == true, loaded { return rows }
        return keptShown || (gate == true && rows)
    }

    /// The kept looks after `GET /contexts` and the Family reads answered: every listed Family's name and order, the read
    /// Family's name and people, and whether the switch shows. A Family no longer listed loses its look.
    static func updated(_ spaces: KeptSpaces, contexts: [OwnerContext], read: ReadFamily?, switchShown: Bool) -> KeptSpaces {
        var next = spaces
        let families = FamilyRules.familyContexts(contexts)
        next.families = families.map { key($0.ownerId) }
        let listed = Set(next.families)
        next.looks = next.looks.filter { $0.key == personal || listed.contains($0.key) }
        next.activity = next.activity?.filter { listed.contains($0.key) }
        let messages = contexts.reduce(into: [String: SpaceLastMessageState]()) { result, context in
            result[key(context.isFamily ? context.ownerId : nil)] = context.lastMessage
        }
        next.viewerID = contexts.first { !$0.isFamily }?.ownerId ?? next.viewerID
        next.lastMessages = messages.isEmpty ? nil : messages
        next.reconciledSends = next.reconciledSends?.filter { $0.key == personal || listed.contains($0.key) }
        for context in families {
            next.looks[key(context.ownerId), default: SpaceLook()].familyName = context.name
            next.looks[key(context.ownerId), default: SpaceLook()].role = context.role
            next.looks[key(context.ownerId), default: SpaceLook()].picture = context.picture
            if let boosted = context.boosted { next.looks[key(context.ownerId), default: SpaceLook()].boosted = boosted }
        }
        if let read, listed.contains(key(read.id)) {
            next.looks[key(read.id), default: SpaceLook()].familyName = read.name
            next.looks[key(read.id), default: SpaceLook()].people = read.people
            next.looks[key(read.id), default: SpaceLook()].picture = read.picture
            if let boosted = read.boosted { next.looks[key(read.id), default: SpaceLook()].boosted = boosted }
        }
        next.switchShown = switchShown
        return withActivity(next, updates: families.map { ($0.ownerId, $0.lastActivityAt) })
    }

    /// A cold start opens the Family that was open at the last launch at once, before the profile answers, when this
    /// account kept it listed with the switch (the gate was open then). This launch's answers can only take it away.
    static func opensKeptFamily(_ spaces: KeptSpaces?, activeOwner: String?) -> Bool {
        guard let spaces, let activeOwner else { return false }
        return spaces.switchShown && spaces.families.contains(key(activeOwner))
    }

    /// The gate closed (`family` absent): no Family and no switch; Personal keeps its agent.
    static func gateClosed(_ spaces: KeptSpaces) -> KeptSpaces {
        var next = spaces
        next.switchShown = false
        next.families = []
        next.looks = next.looks.filter { $0.key == personal }
        next.activity = nil
        next.lastMessages = next.lastMessages?.filter { $0.key == personal }
        next.reconciledSends = next.reconciledSends?.filter { $0.key == personal }
        return next
    }

    static func withReadMessages(_ spaces: KeptSpaces, read: [SpaceReadState], includesFamilies: Bool, refused: Set<String> = []) -> KeptSpaces {
        var next = spaces
        var messages = spaces.lastMessages ?? [:]
        next.viewerID = read.first?.ownerId ?? next.viewerID
        for (index, space) in read.enumerated() where index == 0 || includesFamilies {
            if let message = space.lastMessage { messages[key(index == 0 ? nil : space.ownerId)] = message }
        }
        for owner in refused { messages[key(owner)] = nil }
        next.lastMessages = messages.isEmpty ? nil : messages
        next.reconciledSends = next.reconciledSends?.filter { owner, outgoing in
            if refused.contains(owner) { return false }
            guard case .message(let server) = messages[owner] else { return true }
            return outgoing.follows(server)
        }
        return next
    }

    static func withReadActivity(_ spaces: KeptSpaces, read: [SpaceReadState]) -> KeptSpaces {
        withActivity(spaces, updates: read.dropFirst().map { ($0.ownerId, $0.lastActivityAt) })
    }

    static func admitted(_ group: Family, to spaces: KeptSpaces) -> KeptSpaces {
        var next = spaces
        let id = key(group.id)
        if !next.families.contains(id) { next.families.append(id) }
        next.switchShown = true
        next.looks[id, default: SpaceLook()].familyName = group.name
        next.looks[id, default: SpaceLook()].role = group.role
        next.looks[id, default: SpaceLook()].memberCount = group.members
        next.looks[id, default: SpaceLook()].picture = group.picture
        next.looks[id, default: SpaceLook()].boosted = group.boosted
        return next
    }

    private static func withActivity(_ spaces: KeptSpaces, updates: [(ownerId: String, lastActivityAt: String?)]) -> KeptSpaces {
        let known = spaces.activity ?? [:]
        let activity = SpaceActivityRules.merging(known, with: updates)
        guard activity != known else { return spaces }
        var next = spaces
        next.activity = activity
        return next
    }

    static func sidebarSpaces(_ spaces: KeptSpaces?, personal: Bool, families: [(id: String, name: String)], read: [SpaceReadState], active: String?) -> SidebarSpaceRules.Rows {
        let owners: [String?] = (personal ? [nil] : []) + families.map { Optional($0.id) }
        let all = owners.map { owner in
            SidebarSpaceRules.Space(ownerId: owner, unread: ReadStateRules.space(read, owner: owner)?.isUnread == true)
        }
        return SidebarSpaceRules.rows(all, active: active, activity: spaces?.activity ?? [:])
    }

    static func withMode(_ spaces: KeptSpaces, owner: String?, mode: String) -> KeptSpaces {
        var next = spaces
        var look = next.looks[key(owner)] ?? SpaceLook()
        look.mode = mode
        next.looks[key(owner)] = look
        return next
    }

    /// The Families the switch's menu lists before this launch's `GET /contexts` answers: the ones listed last, with
    /// their kept names.
    static func keptFamilies(_ spaces: KeptSpaces?) -> [(id: String, name: String)] {
        guard let spaces else { return [] }
        return spaces.families.compactMap { id in spaces.looks[id]?.familyName.map { (id: id, name: $0) } }
    }
}


/// People's pictures, kept on disk so a face shown once draws at once on the next switch or launch (contracts/
/// family-everyday.md, The switch's look). A picture is kept small: faces draw at most at 52 pt. The cache goes with
/// the signed-in account (`AppModel.clearAccountState`, `resetDemo`).
@MainActor final class FaceImages {
    static let shared = FaceImages()

    private let directory: URL
    private let session: URLSession
    private let memory = NSCache<NSString, UIImage>()
    /// Addresses with no file on disk yet, so a redraw does not look again.
    private var missing: Set<String> = []
    private var loading: [String: Task<UIImage?, Never>] = [:]
    private var generation = 0

    init(directory: URL? = nil, session: URLSession = .shared) {
        self.directory = directory ?? FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("FaceImages", isDirectory: true)
        self.session = session
    }

    /// The picture at once when this device has it: memory, else disk.
    func cached(_ address: String) -> UIImage? {
        if let image = memory.object(forKey: address as NSString) { return image }
        guard !missing.contains(address) else { return nil }
        guard let data = try? Data(contentsOf: file(address)), let image = UIImage(data: data) else {
            missing.insert(address); return nil
        }
        memory.setObject(image, forKey: address as NSString)
        return image
    }

    /// The picture, from this device or the network; kept for the next time. Nil when it cannot be read.
    func load(_ address: String) async -> UIImage? {
        if let image = cached(address) { return image }
        if let running = loading[address] { return await running.value }
        guard let url = Self.webURL(address) else { return nil }
        let session = session, target = file(address), directory = directory, started = generation
        let task = Task<UIImage?, Never> {
            guard let data = try? await Self.bytes(url, session: session),
                  let small = await Task.detached(operation: { FaceImages.shrink(data) }).value else { return nil }
            guard self.generation == started else { return nil }
            return self.cached(address) ?? self.store(small, address: address, target: target, directory: directory, generation: started)
        }
        loading[address] = task
        let image = await task.value
        loading[address] = nil
        return image
    }

    func full(_ address: String) async throws -> UIImage {
        guard let url = Self.webURL(address) else { throw URLError(.badURL) }
        return try await DeliveredImageDecoder.load(Self.bytes(url, session: session), maximumPixels: 2400)
    }

    private static func webURL(_ address: String) -> URL? {
        URL(string: address).flatMap { ["http", "https"].contains($0.scheme?.lowercased() ?? "") ? $0 : nil }
    }

    private static func bytes(_ url: URL, session: URLSession) async throws -> Data {
        let (data, response) = try await session.impoData(from: url, template: "/avatars/{id}")
        guard (response as? HTTPURLResponse).map({ (200..<300).contains($0.statusCode) }) ?? true else { throw URLError(.badServerResponse) }
        return data
    }

    /// Drops every kept picture (sign-out, another account).
    func clear() {
        generation += 1
        memory.removeAllObjects(); missing = []
        for task in loading.values { task.cancel() }
        loading = [:]
        try? FileManager.default.removeItem(at: directory)
    }

    func prime(_ data: Data, address: String) -> UIImage? {
        guard let small = Self.shrink(data) else { return nil }
        return store(small, address: address, target: file(address), directory: directory, generation: generation)
    }

    private func store(_ data: Data, address: String, target: URL, directory: URL, generation started: Int) -> UIImage? {
        guard started == generation, let image = UIImage(data: data) else { return nil }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try? data.write(to: target, options: .atomic)
        missing.remove(address)
        memory.setObject(image, forKey: address as NSString)
        return image
    }

    private func file(_ address: String) -> URL {
        let hash = SHA256.hash(data: Data(address.utf8)).map { String(format: "%02x", $0) }.joined()
        return directory.appendingPathComponent(hash + ".png")
    }

    /// The picture as a small PNG, at most `side` pixels on its longer side.
    nonisolated static func shrink(_ data: Data, side: CGFloat = 160) -> Data? {
        guard let image = UIImage(data: data), image.size.width > 0, image.size.height > 0 else { return nil }
        let pixels = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
        let ratio = min(1, side / max(pixels.width, pixels.height))
        let size = CGSize(width: max(1, (pixels.width * ratio).rounded()), height: max(1, (pixels.height * ratio).rounded()))
        let format = UIGraphicsImageRendererFormat.default()
        format.scale = 1
        return UIGraphicsImageRenderer(size: size, format: format).pngData { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
    }
}
