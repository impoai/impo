import Contacts
import ContactsUI
import InstantClient
import SwiftUI
#if !targetEnvironment(macCatalyst)
import MessageUI
#endif

enum InviteMethod: Hashable, Sendable {
    case phone(String)
    case email(String)

    var value: String {
        switch self {
        case .phone(let value), .email(let value): value
        }
    }

    var display: String {
        switch self {
        case .phone(let value): PhoneNumbers.display(value)
        case .email(let value): value
        }
    }

    var contact: FamilyInviteContact {
        switch self {
        case .phone(let value): .phone(value)
        case .email(let value): .email(value)
        }
    }

    var isPhone: Bool { if case .phone = self { true } else { false } }
}

enum InviteCandidate: Identifiable, Hashable, Sendable {
    case known(KnownPerson)
    case contact(name: String, method: InviteMethod, thumbnail: Data?)
    case typed(InviteMethod)

    static func == (lhs: InviteCandidate, rhs: InviteCandidate) -> Bool { lhs.id == rhs.id }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }

    var id: String {
        switch self {
        case .known(let known): "u:" + known.id
        case .contact(_, let method, _), .typed(let method): "m:" + method.value.lowercased()
        }
    }

    var name: String {
        switch self {
        case .known(let known): known.person.name
        case .contact(let name, _, _): name
        case .typed(let method): method.display
        }
    }

    var detail: String? {
        switch self {
        case .known(let known): known.groups.isEmpty ? nil : KnownPeopleText.groups(known.groups)
        case .contact(_, let method, _): method.display
        case .typed: nil
        }
    }

    var method: InviteMethod? {
        switch self {
        case .known: nil
        case .contact(_, let method, _), .typed(let method): method
        }
    }

    var inviteContact: FamilyInviteContact {
        switch self {
        case .known(let known): .person(known.person)
        case .contact(_, let method, _), .typed(let method): method.contact
        }
    }
}

struct InviteOutcome: Identifiable, Equatable {
    enum Result: Equatable {
        case invited
        case emailSent(String)
        case needsText(String)
        case textSent
        case already(String)
        case failed(String)
        case withdrawn
    }

    let candidate: InviteCandidate
    var result: Result
    var memberId: String?
    var id: String { candidate.id }

    var phone: String? { if case .phone(let value) = candidate.method { value } else { nil } }
}

enum InviteText {
    static func recipient(typed: InviteCandidate?, query: String, selection: [InviteCandidate]) -> String? {
        let useSelection = query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && selection.count == 1
        guard case .phone(let number) = (typed ?? (useSelection ? selection.first : nil))?.method else { return nil }
        return number
    }

    static func notOnImpoYet(_ contact: String?) -> String {
        guard let contact, !contact.isEmpty else { return String(localized: "Not on Impo yet") }
        return String(localized: "\(contact) · Not on Impo yet")
    }

    static func short(group: String, code: GroupCode) -> String {
        FamilyText.inviteMessage(family: group, code: code)
    }
}

@MainActor
enum InviteTextBook {
    struct Note: Codable, Equatable {
        let name: String
        let phone: String
    }

    private static func scope(_ app: AppModel, _ group: String) -> String? {
        app.accountScope.map { $0 + AppModel.ownerSuffix(group) }
    }

    static func note(_ memberId: String, group: String, app: AppModel) -> Note? {
        guard let scope = scope(app, group) else { return nil }
        return ConversationStore.kept([String: Note].self, named: "invite-texts", scope: scope)?[memberId]
    }

    static func remember(_ memberId: String, name: String, phone: String, group: String, app: AppModel) {
        guard let scope = scope(app, group) else { return }
        var notes = ConversationStore.kept([String: Note].self, named: "invite-texts", scope: scope) ?? [:]
        notes[memberId] = Note(name: name, phone: phone)
        if notes.count > 200 { notes = Dictionary(uniqueKeysWithValues: notes.suffix(200).map { ($0.key, $0.value) }) }
        ConversationStore.keep(notes, named: "invite-texts", scope: scope)
    }
}

@MainActor
enum TopPresenter {
    static func present(_ controller: UIViewController) {
        guard let root = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first?.rootViewController else { return }
        var top = root
        while let next = top.presentedViewController { top = next }
        top.present(controller, animated: true)
    }
}

@MainActor @Observable
final class InviteMessenger {
    struct Draft: Identifiable {
        let id = UUID()
        let recipient: String?
        let body: String
        let sent: () -> Void
    }

    var draft: Draft?
    var error: String?
    private var request: Task<Void, Never>?
    var busy: Bool { request != nil || draft != nil }

    static var canText: Bool {
        #if targetEnvironment(macCatalyst)
        false
        #else
        MFMessageComposeViewController.canSendText()
        #endif
    }

    static var label: String { canText ? String(localized: "Send a text") : String(localized: "Share invite") }

    func open(group: Family, phone: String?, app: AppModel, load: (() async throws -> GroupCode)? = nil, sent: @escaping () -> Void = {}) {
        guard !busy, let login = app.listeningAuthorizationID, app.family.canInvite(to: group, using: app) else { return }
        let owner = app.activeOwnerID
        error = nil
        request = Task {
            defer { if !Task.isCancelled { request = nil } }
            do {
                let code: GroupCode
                if let load { code = try await load() }
                else { code = try await app.family.reusableCode(for: group, using: app) }
                guard !Task.isCancelled, app.listeningAuthorizationID == login, app.activeOwnerID == owner,
                      app.family.canInvite(to: group, using: app) else { return }
                guard KeptInviteCode.isCurrent(code) else { throw InstantClientError.invalidResponse }
                draft = Draft(recipient: phone, body: InviteText.short(group: group.name, code: code), sent: sent)
            } catch is CancellationError {
            } catch {
                guard !Task.isCancelled, app.listeningAuthorizationID == login, app.activeOwnerID == owner else { return }
                self.error = FamilyText.message(for: error, fallback: String(localized: "Couldn't open the invitation. Try again."))
            }
        }
    }

    func cancel() {
        request?.cancel()
        request = nil
        draft = nil
        error = nil
    }
}

#if !targetEnvironment(macCatalyst)
private struct InviteMessageComposer: UIViewControllerRepresentable {
    let draft: InviteMessenger.Draft
    let finish: @MainActor (Bool, Bool) -> Void

    final class Coordinator: NSObject, MFMessageComposeViewControllerDelegate {
        let finish: @MainActor (Bool, Bool) -> Void
        init(_ finish: @escaping @MainActor (Bool, Bool) -> Void) { self.finish = finish }

        nonisolated func messageComposeViewController(_ controller: MFMessageComposeViewController, didFinishWith result: MessageComposeResult) {
            let sent = result == .sent
            let failed = result == .failed
            Task { @MainActor [finish] in finish(sent, failed) }
        }
    }

    func makeCoordinator() -> Coordinator { Coordinator(finish) }

    func makeUIViewController(context: Context) -> MFMessageComposeViewController {
        let controller = MFMessageComposeViewController()
        controller.messageComposeDelegate = context.coordinator
        if let number = draft.recipient { controller.recipients = [number] }
        controller.body = draft.body
        return controller
    }

    func updateUIViewController(_ controller: MFMessageComposeViewController, context: Context) {}
}
#endif

struct InviteMessagePresentation: ViewModifier {
    @Environment(AppModel.self) private var app
    @Bindable var messenger: InviteMessenger

    func body(content: Content) -> some View {
        content
            .sheet(item: $messenger.draft) { draft in
                #if !targetEnvironment(macCatalyst)
                if InviteMessenger.canText {
                    InviteMessageComposer(draft: draft) { sent, failed in
                        guard messenger.draft?.id == draft.id else { return }
                        messenger.draft = nil
                        if sent { draft.sent() }
                        if failed { messenger.error = String(localized: "Couldn't send the text. Try again.") }
                    }.ignoresSafeArea()
                } else {
                    InviteActivityView(items: [draft.body])
                }
                #else
                InviteActivityView(items: [draft.body])
                #endif
            }
            .alert(messenger.error ?? "", isPresented: Binding(get: { messenger.error != nil }, set: { if !$0 { messenger.error = nil } })) {
                Button("OK") { messenger.error = nil }
            }
            .onChange(of: app.listeningAuthorizationID) { _, _ in messenger.cancel() }
            .onChange(of: app.activeOwnerID) { _, _ in messenger.cancel() }
            .onDisappear { messenger.cancel() }
    }
}

struct DeviceContact: Identifiable, Hashable, Sendable {
    struct Method: Hashable, Sendable {
        let method: InviteMethod?
        let raw: String
        let label: String?
        let mobile: Bool
    }

    let id: String
    let name: String
    let methods: [Method]
    let thumbnail: Data?

    var preferred: Method? {
        methods.first { $0.method?.isPhone == true && $0.mobile } ?? methods.first { $0.method?.isPhone == true } ?? methods.first { $0.method != nil }
    }

    var needsChoice: Bool {
        let phones = methods.filter { $0.method?.isPhone == true }
        return phones.count > 1 && phones.filter(\.mobile).count != 1
    }

    func matches(_ query: String) -> Bool {
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return true }
        if name.localizedStandardContains(text) { return true }
        let digits = text.filter(\.isNumber)
        return methods.contains { method in
            if digits.count >= 3, method.raw.filter(\.isNumber).contains(digits) { return true }
            return method.raw.localizedCaseInsensitiveContains(text)
        }
    }

    static func from(_ contact: CNContact, region: String) -> DeviceContact? {
        let formatted = CNContactFormatter.string(from: contact, style: .fullName)?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let phones = contact.phoneNumbers.map { labeled -> Method in
            let raw = labeled.value.stringValue
            let label = labeled.label.map { CNLabeledValue<CNPhoneNumber>.localizedString(forLabel: $0) }
            let mobile = labeled.label == CNLabelPhoneNumberMobile || labeled.label == CNLabelPhoneNumberiPhone
            return Method(method: PhoneNumbers.e164(raw, region: region).map(InviteMethod.phone), raw: raw, label: label, mobile: mobile)
        }
        let emails = contact.emailAddresses.map { labeled -> Method in
            let raw = String(labeled.value).trimmingCharacters(in: .whitespacesAndNewlines)
            let valid = PersonInviteInput.parse(raw, region: region)
            let method: InviteMethod? = if case .email(let email) = valid { .email(email) } else { nil }
            return Method(method: method, raw: raw, label: labeled.label.map { CNLabeledValue<NSString>.localizedString(forLabel: $0) }, mobile: false)
        }
        let methods = phones + emails
        guard !methods.isEmpty else { return nil }
        let name = formatted.isEmpty ? (methods.first?.raw ?? "") : formatted
        return DeviceContact(id: contact.identifier, name: name, methods: methods, thumbnail: contact.thumbnailImageData)
    }
}

@MainActor @Observable
final class DeviceContactsModel {
    enum Access: Equatable { case notAsked, full, limited, denied, restricted }

    private(set) var access: Access = DeviceContactsModel.currentAccess()
    private(set) var contacts: [DeviceContact] = []
    private(set) var loaded = false

    static let explainedKey = "impo.contacts.inviteExplained"

    static func currentAccess() -> Access {
        switch CNContactStore.authorizationStatus(for: .contacts) {
        case .notDetermined: .notAsked
        case .authorized: .full
        case .limited: .limited
        case .restricted: .restricted
        case .denied: .denied
        @unknown default: .denied
        }
    }

    var canRead: Bool { access == .full || access == .limited }

    func refresh() async {
        access = Self.currentAccess()
        guard canRead else { contacts = []; loaded = true; return }
        let region = PhoneNumbers.defaultRegion()
        let read = await Task.detached(priority: .userInitiated) { Self.read(region: region) }.value
        contacts = read
        loaded = true
    }

    func requestAccess() async {
        _ = try? await CNContactStore().requestAccess(for: .contacts)
        await refresh()
    }

    nonisolated static func read(region: String) -> [DeviceContact] {
        let keys: [CNKeyDescriptor] = [
            CNContactFormatter.descriptorForRequiredKeys(for: .fullName),
            CNContactPhoneNumbersKey as CNKeyDescriptor,
            CNContactEmailAddressesKey as CNKeyDescriptor,
            CNContactThumbnailImageDataKey as CNKeyDescriptor,
        ]
        let request = CNContactFetchRequest(keysToFetch: keys)
        request.sortOrder = .userDefault
        var found: [DeviceContact] = []
        try? CNContactStore().enumerateContacts(with: request) { contact, _ in
            if let device = DeviceContact.from(contact, region: region) { found.append(device) }
        }
        return found
    }
}

@MainActor
final class ContactPickerPresenter: NSObject, CNContactPickerDelegate {
    static let shared = ContactPickerPresenter()
    private var picked: (([DeviceContact]) -> Void)?

    func present(picked: @escaping ([DeviceContact]) -> Void) {
        let controller = CNContactPickerViewController()
        controller.delegate = self
        controller.predicateForEnablingContact = NSPredicate(format: "phoneNumbers.@count > 0 OR emailAddresses.@count > 0")
        self.picked = picked
        TopPresenter.present(controller)
    }

    nonisolated func contactPicker(_ picker: CNContactPickerViewController, didSelect contacts: [CNContact]) {
        let region = PhoneNumbers.defaultRegion()
        let chosen = contacts.compactMap { DeviceContact.from($0, region: region) }
        Task { @MainActor in
            self.picked?(chosen)
            self.picked = nil
        }
    }

    nonisolated func contactPickerDidCancel(_ picker: CNContactPickerViewController) {
        Task { @MainActor in self.picked = nil }
    }
}

struct InvitePeoplePicker: View {
    @Environment(AppModel.self) private var app
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    let group: Family
    @Binding var working: Bool
    let inviteCode: (() async throws -> GroupCode)?
    @State private var messenger = InviteMessenger()
    @State private var selection: [InviteCandidate] = []
    @State private var query = ""
    @State private var region = PhoneNumbers.defaultRegion()
    @State private var choosingCountry = false
    @State private var contacts = DeviceContactsModel()
    @State private var explaining = false
    @State private var choosingMethod: DeviceContact?
    @State private var addingContacts = false
    @State private var showsAllKnown = false
    @State private var showsAllContacts = false
    @State private var outcomes: [InviteOutcome]?
    @State private var notice: String?
    @FocusState private var searching: Bool

    init(group: Family, working: Binding<Bool>, inviteCode: (() async throws -> GroupCode)? = nil) {
        self.group = group
        _working = working
        self.inviteCode = inviteCode
    }

    private var places: Int { app.family.openFamily(group.id)?.placesLeft ?? group.placesLeft }

    private var activeMembers: Set<String> {
        guard app.family.openFamily(group.id) != nil else { return [] }
        return Set(app.family.members.compactMap(\.person?.userId))
    }

    private var pendingPeople: Set<String> {
        guard app.family.openFamily(group.id) != nil else { return [] }
        return Set(app.family.pendingInvites.compactMap(\.person?.userId))
    }

    private var typed: InviteCandidate? {
        guard let contact = PersonInviteInput.parse(query, region: region) else { return nil }
        switch contact {
        case .email(let email): return .typed(.email(email))
        case .phone(let phone): return .typed(.phone(phone))
        case .person: return nil
        }
    }

    private var known: [KnownPerson] {
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return app.family.knownPeople.filter { !activeMembers.contains($0.id) && (text.isEmpty || $0.person.name.localizedStandardContains(text)) }
    }

    private var matchingContacts: [DeviceContact] { contacts.contacts.filter { $0.matches(query) } }

    var body: some View {
        Group {
            if let outcomes {
                InviteOutcomesPage(group: group, outcomes: outcomes) { self.outcomes = nil; selection = [] }
            } else {
                pickerPage
            }
        }
        .task {
            async let people: Void = app.family.loadKnownPeople(using: app)
            async let device: Void = contacts.refresh()
            _ = await (people, device)
        }
        .onChange(of: scenePhase) { _, phase in if phase == .active { Task { await contacts.refresh() } } }
        .sheet(isPresented: $explaining) {
            ContactsExplainSheet(onContinue: {
                explaining = false
                UserDefaults.standard.set(true, forKey: DeviceContactsModel.explainedKey)
                Task { await contacts.requestAccess() }
            }, onOnce: {
                explaining = false
                UserDefaults.standard.set(true, forKey: DeviceContactsModel.explainedKey)
                pickOnce()
            }, onLater: { explaining = false })
            .presentationDetents([.large])
            .presentationDragIndicator(.visible)
        }
        .sheet(isPresented: $choosingCountry) { CountryPicker(selected: region) { region = $0 } }
        .confirmationDialog(String(localized: "Which one should Impo use?"), isPresented: Binding(get: { choosingMethod != nil }, set: { if !$0 { choosingMethod = nil } }), titleVisibility: .visible, presenting: choosingMethod) { contact in
            ForEach(contact.methods.filter { $0.method?.isPhone == true }, id: \.self) { method in
                Button([method.label, method.raw].compactMap { $0 }.joined(separator: " · ")) {
                    if let value = method.method { add(.contact(name: contact.name, method: value, thumbnail: contact.thumbnail)) }
                }
            }
        }
        .modifier(InviteMessagePresentation(messenger: messenger))
        .contactAccessPicker(isPresented: $addingContacts) { _ in Task { await contacts.refresh() } }
    }

    private var pickerPage: some View {
        VStack(spacing: 0) {
            PanelScroll {
                header
                searchField
                if let notice { StatusLine(text: notice, tone: .attention).accessibilityIdentifier("invite.picker.notice") }
                if let typed { typedRow(typed) }
                messageRow(group).paperSurface()
                knownSection
                contactsSection
                if !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, typed == nil, known.isEmpty, matchingContacts.isEmpty {
                    Text("No one found. Type a full phone number or email to invite.")
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
            }
            bottomBar
        }
    }

    private var header: some View {
        HStack {
            Text(places == 0 ? String(localized: "This group is full.") : String(localized: "\(places) places left"))
                .font(AppFont.meta).foregroundStyle(places == 0 ? InstantStyle.destructive : InstantStyle.muted)
                .accessibilityIdentifier("invite.picker.places")
            Spacer()
        }
    }

    private var searchField: some View {
        HStack(spacing: 0) {
            if PersonInviteInput.showsCountry(query), !query.isEmpty, let country = PhoneNumbers.country(region) {
                Button { choosingCountry = true } label: {
                    HStack(spacing: AppSpace.s1) {
                        Text(country.flag)
                        Text(verbatim: "+\(country.dialCode)").monospacedDigit()
                        ImpoIcon("chevron-down", size: 14)
                    }.font(AppFont.body).foregroundStyle(InstantStyle.ink)
                        .padding(.horizontal, AppSpace.s3).frame(minHeight: 48).contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Country: \(country.name), +\(String(country.dialCode))")
                .accessibilityIdentifier("invite.picker.country")
                Rectangle().fill(InstantStyle.borderStrong).frame(width: 1, height: 24)
            } else {
                ImpoIcon("search", size: 18).foregroundStyle(InstantStyle.icon).padding(.leading, AppSpace.s3)
            }
            TextField("Search name, phone or email", text: $query)
                .font(AppFont.body).focused($searching)
                .keyboardType(.default).textInputAutocapitalization(.never).autocorrectionDisabled()
                .submitLabel(.done).onSubmit { if let typed { add(typed); query = "" } }
                .padding(.horizontal, AppSpace.s3).frame(minHeight: 48)
                .accessibilityIdentifier("invite.picker.search")
        }
        .fieldSurface(focused: searching)
        .onChange(of: query) { _, _ in notice = nil }
    }

    private func typedRow(_ candidate: InviteCandidate) -> some View {
        Button {
            add(candidate)
            query = ""
        } label: {
            HStack(spacing: AppSpace.s3) {
                ImpoIcon("plus", size: 18).foregroundStyle(InstantStyle.forest)
                    .frame(width: 36, height: 36).background(InstantStyle.secondary, in: Circle())
                VStack(alignment: .leading, spacing: 2) {
                    Text("Invite \(candidate.name)").font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    Text("Invite this phone number or email directly").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
            .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s2).contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle()).paperSurface()
        .accessibilityIdentifier("invite.picker.typed")
    }

    private func messageRow(_ group: Family) -> some View {
        let phone = InviteText.recipient(typed: typed, query: query, selection: selection)
        let canText = InviteMessenger.canText
        let full = (app.family.openFamily(group.id) ?? group).members > group.memberLimit
        let detail = canText ? phone.map(PhoneNumbers.display) ?? String(localized: "Choose a recipient in Messages.")
                             : String(localized: "Copy the link or send it in another app.")
        return Button {
            searching = false
            messenger.open(group: group, phone: phone, app: app, load: inviteCode)
        } label: {
            HStack(spacing: AppSpace.s3) {
                ImpoIcon(canText ? "message-circle" : "share", size: 20).foregroundStyle(InstantStyle.forest)
                    .frame(width: 36, height: 36).background(InstantStyle.secondary, in: Circle())
                VStack(alignment: .leading, spacing: 2) {
                    Text(InviteMessenger.label).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    Text(full ? String(localized: "This group is full.") : detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }.frame(maxWidth: .infinity, alignment: .leading)
                if messenger.busy { ProgressView().controlSize(.small) }
                else { ImpoIcon("chevron-right", size: 16).foregroundStyle(InstantStyle.icon) }
            }
            .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s2).contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle()).disabled(working || messenger.busy || full)
        .accessibilityIdentifier("invite.picker.text")
    }

    @ViewBuilder private var knownSection: some View {
        let people = known
        if !people.isEmpty {
            let searchingNow = !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            let shown = showsAllKnown || searchingNow || people.count <= 5 ? people : Array(people.prefix(5))
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                SectionEyebrow(text: String(localized: "People you know"))
                VStack(spacing: 0) {
                    ForEach(shown) { person in
                        let candidate = InviteCandidate.known(person)
                        let invited = pendingPeople.contains(person.id)
                        candidateRow(candidate, thumbnail: nil, imageURL: person.person.imageUrl, state: invited ? .invited : nil) { toggle(candidate) }
                            .accessibilityIdentifier("invite.picker.person.\(person.id)")
                        if person.id != shown.last?.id { Divider().padding(.leading, 84) }
                    }
                    if shown.count < people.count {
                        Divider()
                        Button(String(localized: "Show all (\(people.count))")) { showsAllKnown = true }
                            .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.forest)
                            .frame(maxWidth: .infinity, minHeight: 44).buttonStyle(PressStyle())
                    }
                }.paperSurface()
            }
        }
    }

    @ViewBuilder private var contactsSection: some View {
        let searchingNow = !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        if !(searchingNow && contacts.access == .full && matchingContacts.isEmpty) { contactsContent }
    }

    @ViewBuilder private var contactsContent: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            SectionEyebrow(text: String(localized: "Contacts"))
            switch contacts.access {
            case .notAsked:
                Button(action: startContacts) {
                    HStack(spacing: AppSpace.s3) {
                        ImpoIcon("users", size: 20).foregroundStyle(InstantStyle.forest)
                            .frame(width: 36, height: 36).background(InstantStyle.secondary, in: Circle())
                        VStack(alignment: .leading, spacing: 2) {
                            Text("Choose from contacts").font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                            Text("Your contact list stays on this device. Only the people you invite are sent.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                .fixedSize(horizontal: false, vertical: true)
                        }.frame(maxWidth: .infinity, alignment: .leading)
                        ImpoIcon("chevron-right", size: 16).foregroundStyle(InstantStyle.icon)
                    }
                    .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s2).contentShape(Rectangle())
                }
                .buttonStyle(RowPressStyle()).paperSurface()
                .accessibilityIdentifier("invite.picker.contacts.start")
            case .denied, .restricted:
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    Text(contacts.access == .restricted ? String(localized: "This device doesn't allow reading contacts.") : String(localized: "Impo can't read your contacts."))
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    HStack(spacing: AppSpace.s3) {
                        Button(String(localized: "Choose just this once"), action: pickOnce).buttonStyle(SecondaryButtonStyle())
                            .accessibilityIdentifier("invite.picker.contacts.once")
                        if contacts.access == .denied, let url = URL(string: UIApplication.openSettingsURLString) {
                            Button(String(localized: "Open Settings")) { openURL(url) }.buttonStyle(SecondaryButtonStyle())
                        }
                    }
                }
                .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface()
                .accessibilityIdentifier("invite.picker.contacts.denied")
            case .full, .limited:
                contactList
            }
        }
    }

    @ViewBuilder private var contactList: some View {
        let found = matchingContacts
        let searchingNow = !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        let shown = showsAllContacts || found.count <= 50 ? found : Array(found.prefix(50))
        VStack(spacing: 0) {
            if contacts.loaded, contacts.contacts.isEmpty {
                Text("No contacts with a phone number or email.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading)
            }
            ForEach(shown) { contact in
                let candidate = contact.preferred?.method.map { InviteCandidate.contact(name: contact.name, method: $0, thumbnail: contact.thumbnail) }
                candidateRow(candidate ?? .contact(name: contact.name, method: .email(contact.id), thumbnail: contact.thumbnail),
                              thumbnail: contact.thumbnail, imageURL: nil, detail: contact.preferred?.raw,
                              state: candidate == nil ? .unusable : nil, selectedOverride: selectedContact(contact)) {
                    tapContact(contact)
                }
                .accessibilityIdentifier("invite.picker.contact")
                if contact.id != shown.last?.id { Divider().padding(.leading, 84) }
            }
            if shown.count < found.count {
                Divider()
                Button(String(localized: "Show all (\(found.count))")) { showsAllContacts = true }
                    .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.forest)
                    .frame(maxWidth: .infinity, minHeight: 44).buttonStyle(PressStyle())
            }
            if contacts.access == .limited {
                Divider()
                if searchingNow {
                    ContactAccessButton(queryString: query) { _ in Task { await contacts.refresh() } }
                        .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s2)
                }
                Button(String(localized: "Add more contacts")) { addingContacts = true }
                    .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.forest)
                    .frame(maxWidth: .infinity, minHeight: 44).buttonStyle(PressStyle())
                    .accessibilityIdentifier("invite.picker.contacts.more")
            }
        }
        .paperSurface()
    }

    private enum RowState { case invited, unusable }

    private func candidateRow(_ candidate: InviteCandidate, thumbnail: Data?, imageURL: String?, detail: String? = nil, state: RowState?,
                              selectedOverride: Bool? = nil, action: @escaping () -> Void) -> some View {
        let selected = selectedOverride ?? selection.contains { $0.id == candidate.id }
        let full = !selected && selection.count >= places
        return Button(action: action) {
            HStack(spacing: AppSpace.s3) {
                if state == nil {
                    ImpoIcon(selected ? "square-check" : "square", size: 20)
                        .foregroundStyle(selected ? InstantStyle.forest : full ? InstantStyle.tertiary : InstantStyle.icon)
                        .accessibilityHidden(true)
                } else {
                    Color.clear.frame(width: 20, height: 20)
                }
                avatar(name: candidate.name, thumbnail: thumbnail, imageURL: imageURL)
                VStack(alignment: .leading, spacing: 2) {
                    Text(candidate.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                    if let line = state == .unusable ? String(localized: "Can't invite this number") : (detail ?? candidate.detail) {
                        Text(line).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                if state == .invited {
                    HStack(spacing: 4) { ImpoIcon("check", size: 14); Text("Invited") }
                        .font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.muted)
                }
            }
            .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s2).contentShape(Rectangle())
        }
        .buttonStyle(RowPressStyle())
        .disabled(state != nil || full)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(selected ? .isSelected : [])
    }

    @ViewBuilder private func avatar(name: String, thumbnail: Data?, imageURL: String?) -> some View {
        if let thumbnail, let image = UIImage(data: thumbnail) {
            Image(uiImage: image).resizable().scaledToFill().frame(width: 36, height: 36).clipShape(Circle())
        } else {
            PersonAvatar(name: name, imageURL: imageURL, size: 36)
        }
    }

    private var bottomBar: some View {
        VStack(spacing: AppSpace.s2) {
            Divider()
            HStack(spacing: AppSpace.s3) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(selection.isEmpty ? String(localized: "No one chosen yet") : String(localized: "\(selection.count) chosen"))
                        .font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    Text("They join after they accept.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }.frame(maxWidth: .infinity, alignment: .leading)
                Button(primaryTitle, action: submit)
                    .buttonStyle(PrimaryButtonStyle()).frame(maxWidth: 180)
                    .disabled(primaryDisabled)
                    .accessibilityIdentifier("invite.picker.submit")
            }
            .padding(.horizontal, AppLayout.pageInset).padding(.bottom, AppSpace.s2)
        }
        .background(InstantStyle.paper.opacity(0.96))
    }

    private var primaryTitle: String {
        working ? String(localized: "Inviting…") : selection.isEmpty ? String(localized: "Invite") : String(localized: "Invite \(selection.count)")
    }

    private var primaryDisabled: Bool {
        working || messenger.busy || selection.isEmpty || app.family.busy != nil || !app.family.canInvite(to: group, using: app)
    }

    private func selectedContact(_ contact: DeviceContact) -> Bool {
        selection.contains { candidate in
            guard case .contact(_, let method, _) = candidate else { return false }
            return contact.methods.contains { $0.method == method }
        }
    }

    private func toggle(_ candidate: InviteCandidate) {
        if let index = selection.firstIndex(where: { $0.id == candidate.id }) { selection.remove(at: index) }
        else { add(candidate) }
    }

    private func add(_ candidate: InviteCandidate) {
        guard !selection.contains(where: { $0.id == candidate.id }) else { return }
        guard selection.count < places else { notice = String(localized: "This group is full."); return }
        if case .known(let person) = candidate, activeMembers.contains(person.id) { return }
        selection.append(candidate)
    }

    private func tapContact(_ contact: DeviceContact) {
        if selectedContact(contact) {
            selection.removeAll { candidate in
                guard case .contact(_, let method, _) = candidate else { return false }
                return contact.methods.contains { $0.method == method }
            }
            return
        }
        if contact.needsChoice { choosingMethod = contact }
        else if let method = contact.preferred?.method { add(.contact(name: contact.name, method: method, thumbnail: contact.thumbnail)) }
    }

    private func startContacts() {
        if UserDefaults.standard.bool(forKey: DeviceContactsModel.explainedKey) { Task { await contacts.requestAccess() } }
        else { explaining = true }
    }

    private func pickOnce() {
        ContactPickerPresenter.shared.present { picked in
            for device in picked {
                guard let method = device.preferred?.method else { continue }
                add(.contact(name: device.name, method: method, thumbnail: device.thumbnail))
            }
        }
    }

    private func submit() {
        guard !selection.isEmpty, !working else { return }
        working = true
        notice = nil
        let chosen = selection
        Task {
            let results = await app.family.invite(chosen, to: group, using: app)
            working = false
            guard !results.isEmpty else { notice = app.family.actionError ?? String(localized: "Couldn't send the invites. Check your connection and try again."); return }
            outcomes = results
        }
    }
}

struct ContactsExplainSheet: View {
    let onContinue: () -> Void
    let onOnce: () -> Void
    let onLater: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            Text("Choose from contacts").font(AppFont.h3).accessibilityAddTraits(.isHeader)
            Text("Impo reads names, phone numbers and emails on this phone so you can find people here.")
                .font(AppFont.body).fixedSize(horizontal: false, vertical: true)
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                line("1", String(localized: "Your contact list stays on this device. Only the people you invite are sent."))
                line("2", String(localized: "Only the phone number or email of people you pick and invite is sent to Impo, to send the invite."))
                line("3", String(localized: "Impo never sends messages for you and never changes your contacts."))
            }
            Spacer(minLength: 0)
            Button(String(localized: "Continue"), action: onContinue).buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("invite.contacts.continue")
            Button(String(localized: "Choose just this once"), action: onOnce).buttonStyle(SecondaryButtonStyle())
                .accessibilityIdentifier("invite.contacts.once")
            Button(String(localized: "Not now"), action: onLater).buttonStyle(TextButtonStyle()).frame(maxWidth: .infinity)
        }
        .padding(AppLayout.pageInset).padding(.top, AppSpace.s6)
        .background { InstantBackground() }
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
    }

    private func line(_ number: String, _ text: String) -> some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            Text(number).font(AppFont.meta.weight(.semibold)).foregroundStyle(InstantStyle.forest)
                .frame(width: 24, height: 24).background(InstantStyle.secondary, in: Circle())
            Text(text).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
        }
    }
}

struct InviteOutcomesPage: View {
    let group: Family
    let outcomes: [InviteOutcome]
    let done: () -> Void

    var body: some View {
        PanelScroll {
            Text("Invites sent").font(AppFont.h3).accessibilityAddTraits(.isHeader)
            InviteOutcomeList(group: group, outcomes: outcomes)
            Button(String(localized: "Done"), action: done).buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("invite.results.done")
        }
    }
}

struct InviteOutcomeList: View {
    @Environment(AppModel.self) private var app
    let group: Family
    @State private var outcomes: [InviteOutcome]
    @State private var busy: String?
    @State private var messenger = InviteMessenger()

    init(group: Family, outcomes: [InviteOutcome]) {
        self.group = group
        _outcomes = State(initialValue: outcomes)
    }

    private var invited: [InviteOutcome] {
        outcomes.filter {
            switch $0.result {
            case .invited, .emailSent, .textSent, .withdrawn: true
            default: false
            }
        }
    }
    private var needsText: [InviteOutcome] { outcomes.filter { if case .needsText = $0.result { true } else { false } } }
    private var failed: [InviteOutcome] {
        outcomes.filter {
            switch $0.result {
            case .failed, .already: true
            default: false
            }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            if !invited.isEmpty { section(String(localized: "Invited"), invited, id: "invite.results.invited") }
            if !needsText.isEmpty {
                section(String(localized: "Not on Impo yet"), needsText, id: "invite.results.text")
                if needsText.count > 1, let next = needsText.first {
                    Text("Next: \(next.candidate.name)").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                }
            }
            if !failed.isEmpty { section(String(localized: "Not sent"), failed, id: "invite.results.failed") }
        }
        .modifier(InviteMessagePresentation(messenger: messenger))
    }

    private func section(_ title: String, _ rows: [InviteOutcome], id: String) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            SectionEyebrow(text: title)
            VStack(spacing: 0) {
                ForEach(rows) { outcome in
                    row(outcome)
                    if outcome.id != rows.last?.id { Divider().padding(.leading, 60) }
                }
            }.paperSurface().accessibilityIdentifier(id)
        }
    }

    private func row(_ outcome: InviteOutcome) -> some View {
        HStack(spacing: AppSpace.s3) {
            PersonAvatar(name: outcome.candidate.name, imageURL: avatarURL(outcome), size: 32)
            VStack(alignment: .leading, spacing: 2) {
                Text(outcome.candidate.name).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).lineLimit(1)
                Text(detail(outcome)).font(AppFont.meta).foregroundStyle(isProblem(outcome) ? InstantStyle.destructive : InstantStyle.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }.frame(maxWidth: .infinity, alignment: .leading)
            action(outcome)
        }
        .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s3)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("invite.result")
    }

    private func avatarURL(_ outcome: InviteOutcome) -> String? {
        if case .known(let known) = outcome.candidate { known.person.imageUrl } else { nil }
    }

    private func isProblem(_ outcome: InviteOutcome) -> Bool {
        if case .failed = outcome.result { true } else { false }
    }

    private func detail(_ outcome: InviteOutcome) -> String {
        switch outcome.result {
        case .invited: String(localized: "Gets an invite in Impo")
        case .emailSent(let email): String(localized: "Invitation email sent to \(email).")
        case .needsText(let phone): PhoneNumbers.display(phone)
        case .textSent: String(localized: "Text sent. Waiting for them to join.")
        case .already(let message), .failed(let message): message
        case .withdrawn: String(localized: "Invite withdrawn")
        }
    }

    @ViewBuilder private func action(_ outcome: InviteOutcome) -> some View {
        if busy == outcome.id {
            ProgressView().controlSize(.small)
        } else {
            switch outcome.result {
            case .invited, .emailSent, .textSent, .needsText:
                VStack(alignment: .trailing, spacing: AppSpace.s1) {
                    small(InviteMessenger.label, filled: outcome.result != .textSent) {
                        messenger.open(group: group, phone: outcome.phone, app: app, sent: {
                            if case .needsText = outcome.result { update(outcome, .textSent) }
                        })
                    }.accessibilityIdentifier("invite.result.text")
                    if let memberId = outcome.memberId {
                        small(String(localized: "Undo"), filled: false) { withdraw(outcome, memberId: memberId) }
                    }
                }
            case .failed:
                small(String(localized: "Retry"), filled: false) { retry(outcome) }
            case .already, .withdrawn:
                EmptyView()
            }
        }
    }

    private func small(_ title: String, filled: Bool, action: @escaping () -> Void) -> some View {
        Button(title, action: action)
            .font(AppFont.meta.weight(.semibold)).foregroundStyle(filled ? InstantStyle.paperElevated : InstantStyle.forest)
            .padding(.horizontal, AppSpace.s3).frame(minHeight: 32)
            .background(filled ? InstantStyle.forest : InstantStyle.secondary, in: Capsule())
            .buttonStyle(PressStyle()).disabled(busy != nil || messenger.busy)
    }

    private func update(_ outcome: InviteOutcome, _ result: InviteOutcome.Result) {
        guard let index = outcomes.firstIndex(where: { $0.id == outcome.id }) else { return }
        outcomes[index].result = result
    }

    private func withdraw(_ outcome: InviteOutcome, memberId: String) {
        busy = outcome.id
        Task {
            let removed = await app.family.withdraw(memberId: memberId, in: group, using: app)
            busy = nil
            if removed { update(outcome, .withdrawn) }
        }
    }

    private func retry(_ outcome: InviteOutcome) {
        busy = outcome.id
        Task {
            let fresh = await app.family.invite([outcome.candidate], to: group, using: app)
            busy = nil
            if let first = fresh.first, let index = outcomes.firstIndex(where: { $0.id == outcome.id }) { outcomes[index] = first }
        }
    }
}
