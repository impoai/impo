import Foundation

/// Share to Impo (contracts/share-to-impo.md, Choosing the space): the spaces a share can go to and what a waiting
/// share does now. Android `ShareSpaces` follows the same rules.
public enum ShareSpaceRules {
    /// The key of Personal; a Family's key is its owner id in lower case.
    public static let personal = "personal"

    /// What a share carries once a space is chosen: `personal`, or the Family's owner id in lower case.
    public static func key(_ owner: String?) -> String { owner?.lowercased() ?? personal }

    /// One space a share can go to: Personal (`ownerId` nil) or a Family, and whether it is the open one.
    public struct Space: Equatable, Sendable {
        public let ownerId: String?
        public let name: String
        public let active: Bool
        public var key: String { ShareSpaceRules.key(ownerId) }

        public init(ownerId: String?, name: String, active: Bool) {
            self.ownerId = ownerId; self.name = name; self.active = active
        }
    }

    /// What a waiting share does now.
    public enum Step: Equatable, Sendable {
        /// The spaces are not known yet, or the chosen space is still opening.
        case wait
        /// The list asks which space.
        case ask
        /// The open space's Main Chat composer takes the share.
        case take
    }

    /// The switch's spaces in the switch's order: Personal unless the person has only a Family (`personal` false), then
    /// each Family once, as listed (owner ids compare without case). The open space (`activeOwner`, nil in Personal) is
    /// marked; it is not moved.
    public static func spaces(personal: Bool, families: [(id: String, name: String)], activeOwner: String?) -> [Space] {
        let open = key(activeOwner)
        var seen = Set<String>()
        let listed = families.filter { seen.insert(key($0.id)).inserted }
            .map { Space(ownerId: $0.id, name: $0.name, active: key($0.id) == open) }
        return (personal ? [Space(ownerId: nil, name: FamilyText.personal, active: open == Self.personal)] : []) + listed
    }

    /// The spaces are known well enough to choose: this launch's context list answered or failed (`contextsRead`), this
    /// device kept a list with a Family from the last launch (`keptFamily`), or Family is off for the account
    /// (`familyOff`, so there is only Personal).
    public static func known(contextsRead: Bool, keptFamily: Bool, familyOff: Bool) -> Bool {
        contextsRead || keptFamily || familyOff
    }

    /// What a waiting share does now. A chosen space (`chosen`, a `key`) that is still listed is taken once it is the
    /// open space and waited for until then; a choice no longer listed counts as none. Without a choice, a list already
    /// showing (`asking`) stays while it lists more than one space, also while the spaces are not known again; a share
    /// with nothing usable goes to the open space at once, and otherwise the share waits until the spaces are known,
    /// then asks when there are more than one. With only one (a list showing closes) the share goes to it once it is
    /// the open space and waits until then, so another space's composer never takes it; with none listed it goes to
    /// the open space.
    public static func step(usable: Bool = true, chosen: String?, asking: Bool = false, spaces: [Space], known: Bool,
                            activeOwner: String?) -> Step {
        if let chosen, spaces.contains(where: { $0.key == chosen }) { return chosen == key(activeOwner) ? .take : .wait }
        if asking, spaces.count > 1 { return .ask }
        if !usable { return .take }
        guard known else { return .wait }
        if spaces.count > 1 { return .ask }
        if let only = spaces.first, only.key != key(activeOwner) { return .wait }
        return .take
    }
}

/// The share list's copy (contracts/share-to-impo.md, Choosing the space).
public enum ShareSpaceText {
    public static let title = String(localized: "Share to", bundle: .module)
    public static let detail = String(localized: "Choose where it goes. Nothing is sent until you send.", bundle: .module)
    public static let cancel = String(localized: "Cancel", bundle: .module)
}
