import SwiftUI
import UIKit
import CryptoKit
import InstantClient

// The switch's look (contracts/family-everyday.md): what the centre of Main Chat's top bar draws for each space, kept on
// this device per signed-in account and owner, so a switch and a cold start draw the right picture at once and never
// another space's, a default agent or a stand-in icon.

/// One person in a Family's kept look.
struct LookPerson: Codable, Equatable, Sendable {
    var name: String
    var imageUrl: String?
}

/// What the switch draws for one space. Personal: its agent's name and picture. A Family: its name and the people who
/// joined it, the reader first. The space's agent and mode are kept with it, so a switch shows the space's own agent
/// in Settings and texts before its profile answers.
struct SpaceLook: Codable, Equatable, Sendable {
    var agentName: String?
    var avatarIndex: Int?
    var mode: String?
    var familyName: String?
    /// Nil until the Family's members were read once on this device.
    var people: [LookPerson]?
    var role: String?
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
}

/// What the switch draws now: only the open space, from its own look.
struct SwitchLook: Equatable {
    enum Picture: Equatable {
        /// Not known yet: an empty slot of the same size.
        case none
        case agent(Int)
        /// Up to four faces, the reader first.
        case faces([LookPerson])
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
        return (joined.filter(\.isSelf) + joined.filter { !$0.isSelf }).map { LookPerson(name: $0.name, imageUrl: $0.imageUrl) }
    }

    /// The Family read this launch (`GET /family` and its members, which always answer together).
    struct ReadFamily: Equatable {
        let id: String
        let name: String
        let people: [LookPerson]
    }

    /// The switch's look of the open space (`owner` nil is Personal).
    /// - Personal draws its agent only when the agent is this space's own (kept, read, or just chosen): `agent` is nil
    ///   otherwise, and the slot stays empty.
    /// - A Family takes its name from the context list, else from this launch's read of that same Family, else from its
    ///   kept look; its faces from this launch's read of that same Family, else from its kept look. Another Family's read
    ///   (the one read last, for a super admin in several) is never used.
    static func look(owner: String?, agent: (name: String, avatar: Int)?, listedName: String?, read: ReadFamily?, kept: SpaceLook?) -> SwitchLook {
        guard let owner = owner?.lowercased() else {
            guard let agent else { return SwitchLook(picture: .none, name: nil) }
            return SwitchLook(picture: .agent(agent.avatar), name: agent.name)
        }
        let own = read?.id.lowercased() == owner ? read : nil
        let people = own?.people ?? kept?.people
        let picture: SwitchLook.Picture = people.map { $0.isEmpty ? .none : .faces(Array($0.prefix(4))) } ?? .none
        return SwitchLook(picture: picture, name: listedName ?? own?.name ?? kept?.familyName, people: people?.count)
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
        for context in families {
            next.looks[key(context.ownerId), default: SpaceLook()].familyName = context.name
            next.looks[key(context.ownerId), default: SpaceLook()].role = context.role
        }
        if let read, listed.contains(key(read.id)) {
            next.looks[key(read.id), default: SpaceLook()].familyName = read.name
            next.looks[key(read.id), default: SpaceLook()].people = read.people
        }
        next.switchShown = switchShown
        return next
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
        return next
    }

    /// The space's agent, after a profile answer or the person's own change.
    static func withAgent(_ spaces: KeptSpaces, owner: String?, name: String, avatar: Int, mode: String) -> KeptSpaces {
        var next = spaces
        var look = next.looks[key(owner)] ?? SpaceLook()
        look.agentName = name; look.avatarIndex = avatar; look.mode = mode
        next.looks[key(owner)] = look
        return next
    }

    static func keptAgent(_ look: SpaceLook?) -> (name: String, avatar: Int)? {
        guard let name = look?.agentName, let avatar = look?.avatarIndex else { return nil }
        return (name, avatar)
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
        guard let url = URL(string: address), ["http", "https"].contains(url.scheme?.lowercased() ?? "") else { return nil }
        let session = session, target = file(address), directory = directory, started = generation
        let task = Task<UIImage?, Never> {
            guard let (data, response) = try? await session.data(from: url),
                  (response as? HTTPURLResponse).map({ (200..<300).contains($0.statusCode) }) ?? true,
                  let small = await Task.detached(operation: { FaceImages.shrink(data) }).value else { return nil }
            return self.store(small, address: address, target: target, directory: directory, generation: started)
        }
        loading[address] = task
        let image = await task.value
        loading[address] = nil
        return image
    }

    /// Drops every kept picture (sign-out, another account).
    func clear() {
        generation += 1
        memory.removeAllObjects(); missing = []
        for task in loading.values { task.cancel() }
        loading = [:]
        try? FileManager.default.removeItem(at: directory)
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
