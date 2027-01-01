import SwiftUI
import InstantClient
import ResponseText

/// The Family page (contracts/family.md), opened from the switch in Main Chat and from Settings: create and name
/// a Family, its people, the person's own invites, leaving and deleting it. Shown only when the server allows
/// Family for the account. It has no switch of its own; the switch is in Main Chat.
struct FamilySettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @Environment(\.dismiss) private var dismiss
    var creating = false
    var recovery = false
    var allowsModalBack = false
    var onCreated: ((Family, [InviteOutcome]) -> Void)?
    var onOpenGroup: (([GroupRoute]) -> Void)?
    var embedded = false
    var onBoost: (() -> Void)?
    var onStartGroup: ((FamilyPerson) -> Void)?
    @State private var inviting: FamilyInviteSheet.Presentation?
    @State private var name = ""
    @State private var creation = GroupCreationDraft()
    @State private var submitting = false
    @State private var renaming = false
    @State private var confirmLeave = false
    @State private var confirmDissolve = false
    @State private var choosingSuccessor = false
    @State private var transfer: TransferChoice?
    @State private var removing: FamilyMember?
    @State private var withdrawing: FamilyMember?
    @State private var failedMembershipAction: MembershipAction?
    @State private var promoting: FamilyMember?
    @State private var pendingChoice: FamilyMember?
    @State private var messenger = InviteMessenger()
    @State private var choosingPicture: String?
    @State private var reporting: ContentReportTarget?
    @State private var boosting = false
    @FocusState private var focused: Field?
    private enum Field { case name }
    private struct TransferChoice: Identifiable {
        let member: FamilyMember
        let leaving: Bool
        var id: String { member.id }
    }

    private enum MembershipAction {
        case remove(FamilyMember)
        case withdraw(FamilyMember)
        case transfer(TransferChoice)

        var target: String {
            switch self {
            case .remove(let member), .withdraw(let member): member.title
            case .transfer(let choice): choice.member.title
            }
        }
    }

    private var family: FamilyModel { model.family }

    private var ownBoostHere: Bool { family.members.contains { $0.person?.isSelf == true && $0.isBooster } }

    private var canCancelCreate: Bool {
        !creating && !embedded && family.family != nil && family.createRequested && family.canCreate
    }

    private var hasInlineBack: Bool { renaming || canCancelCreate }

    private var title: String {
        if creating { return String(localized: "Create a Circle") }
        if recovery { return String(localized: "Unsynced Group work") }
        return !embedded ? String(localized: "Group") : String(localized: "Group info")
    }

    var body: some View { memberDialogs(page) }

    private func memberDialogs(_ content: some View) -> some View {
        content
            .modifier(InviteMessagePresentation(messenger: messenger))
            .alert(promoting.map { String(localized: "Make \($0.title) an admin?") } ?? "",
                   isPresented: Binding(get: { promoting != nil }, set: { if !$0 { promoting = nil } }), presenting: promoting) { member in
                Button(String(localized: "Make admin")) { setAdmin(member, true) }
                Button("Cancel", role: .cancel) {}
            } message: { _ in
                Text("Admins can do everything the group owner can, except transfer or delete the group.")
            }
            .confirmationDialog(pendingChoice.map(pendingName) ?? "",
                                isPresented: Binding(get: { pendingChoice != nil }, set: { if !$0 { pendingChoice = nil } }),
                                titleVisibility: .visible, presenting: pendingChoice) { member in
                if let group = family.openFamily(model.activeOwnerID), group.managesGroup {
                    Button(InviteMessenger.label) { sendTextInvite(member, group: group) }
                        .disabled(messenger.busy)
                }
                if FamilyRules.canRemove(member, in: family.openFamily(model.activeOwnerID)) {
                    Button("Withdraw invite", role: .destructive) { performMembershipAction(.withdraw(member)) }
                }
                Button("Cancel", role: .cancel) {}
            } message: { member in
                Text(pendingDetail(member))
            }
    }

    private var page: some View {
        SettingsPage(title: title, onBack: goBack, embedded: embedded && !hasInlineBack) {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    if recovery {
                        ForEach(model.stranded) { strandedRow($0) }
                    } else if creating || creation.created != nil {
                        createForm
                    } else if embedded, let owner = model.activeOwnerID {
                        groupInfo(owner)
                    } else if !model.familyShown {
                        // Leaving or a removal can take the gate away (contracts/family.md, Feature gate).
                        Text("You're not in a group.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                            .accessibilityIdentifier("family.unavailable")
                        ForEach(model.stranded) { strandedRow($0) }
                    } else if let owner = model.activeOwnerID ?? (family.loaded ? nil : model.keptFamilies.first?.id),
                              family.openFamily(owner) == nil {
                        keptGroup(owner)
                    } else if !family.readIsOpen(model.activeOwnerID) && family.loadError == nil {
                        ProgressView("Loading your group…").frame(maxWidth: .infinity).padding(.vertical, AppSpace.s6)
                            .accessibilityIdentifier("family.loading")
                    } else if let error = family.loadError, !family.readIsOpen(model.activeOwnerID) {
                        Text(error).font(AppFont.body).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("family.error")
                        Button("Try again") { Task { await family.refresh(using: model) } }.buttonStyle(SecondaryButtonStyle())
                    } else {
                        ForEach(model.stranded.filter { $0.ownerId != model.activeOwnerID }) { strandedRow($0) }
                        if let offered = family.offeredSwitch {
                            FamilyInviteSwitchOffer(offered: offered, onOpen: openOfferedGroup)
                        }
                        if family.family != nil, family.createRequested, family.canCreate { createForm }
                        else if let current = family.family { familySection(current) }
                        else if family.canCreate { createForm }
                        else if family.invites.isEmpty {
                            Text(FamilyText.noGroup)
                                .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                                .accessibilityIdentifier("family.none")
                        }
                        if !family.invites.isEmpty { FamilyInvitationRows(invites: family.invites, showsError: family.family == nil, onOpen: openOfferedGroup) }
                        if let error = family.loadError { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                    }
                }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4)
            }
            .scrollIndicators(.hidden)
            .scrollDismissesKeyboard(.interactively)
            .refreshable { await family.refresh(using: model) }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if creating { createDock.padding(.horizontal, AppSpace.s3).padding(.bottom, AppSpace.s2) }
            }
        }
        .task {
            if !embedded { await family.refresh(using: model) }
            #if DEBUG
            // `--family-confirm dissolve|leave` opens that confirmation for hand-check screenshots.
            let arguments = ProcessInfo.processInfo.arguments
            if let index = arguments.firstIndex(of: "--family-confirm"), arguments.indices.contains(index + 1) {
                confirmDissolve = arguments[index + 1] == "dissolve" && FamilyRules.canDissolve(family.family)
                confirmLeave = arguments[index + 1] == "leave" && FamilyRules.canLeave(family.family)
            }
            #endif
        }
        .preference(key: GroupInPlaceBack.self, value: hasInlineBack)
        .swipeBack(enabled: hasInlineBack || allowsModalBack, coordinateSpace: .local, goBack)
        .interactiveDismissDisabled(creatingBusy)
        .onChange(of: model.listeningAuthorizationID) { _, _ in creation = GroupCreationDraft(); renaming = false }
        .onChange(of: model.activeOwnerID) { _, _ in renaming = false }
        .onChange(of: model.stranded.isEmpty) { _, empty in if recovery && empty { dismiss() } }
        .onChange(of: model.driveLinkContext) { _, _ in failedMembershipAction = nil }
        .onDisappear { family.actionError = nil; family.createRequested = false }
        .sheet(item: $inviting) {
            FamilyInviteFlow(presentation: $0).primaryPagePresentation()
        }
        .sheet(item: $reporting) { ContentReportSheet(target: $0).primaryPagePresentation() }
        .sheet(isPresented: $boosting) { GroupBoostView(owner: model.activeOwnerID).swipeToDismiss() }
        .sheet(isPresented: Binding(get: { choosingPicture != nil }, set: { if !$0 { choosingPicture = nil } })) {
            if let owner = choosingPicture {
                GroupPicturePicker(current: groupPicture(owner)) { picture in
                    Task { await family.setPicture(picture, using: model, owner: owner) }
                }.presentationDetents([.large])
            }
        }
        .confirmationDialog("Leave \(family.family?.name ?? String(localized: "this group"))?", isPresented: $confirmLeave, titleVisibility: .visible) {
            Button("Leave group", role: .destructive) { Task { await family.leave(using: model) } }
            Button("Cancel", role: .cancel) {}
        } message: { Text([FamilyText.leaveWarning, ownBoostHere ? BoostText.yourBoostStays : nil].compactMap { $0 }.joined(separator: " ")) }
        .confirmationDialog("Choose a new group owner", isPresented: $choosingSuccessor, titleVisibility: .visible) {
            ForEach(family.members.filter { FamilyRules.canTransfer(to: $0, in: family.family) }) { member in
                Button(member.title) { transfer = TransferChoice(member: member, leaving: true) }
            }
            Button("Cancel", role: .cancel) {}
        }
        .alert("Make \(transfer?.member.title ?? "") the group owner?",
               isPresented: Binding(get: { transfer != nil }, set: { if !$0 { transfer = nil } }), presenting: transfer) { choice in
            Button(choice.leaving ? String(localized: "Transfer and leave") : String(localized: "Make owner")) {
                performMembershipAction(.transfer(choice))
            }
            Button("Cancel", role: .cancel) {}
        } message: { choice in
            Text(choice.leaving
                 ? [String(localized: "\(choice.member.title) becomes the group owner. You leave the group."),
                    ownBoostHere ? BoostText.yourBoostStays : nil].compactMap { $0 }.joined(separator: " ")
                 : String(localized: "\(choice.member.title) becomes the group owner. You become a member. Boosts stay on the group."))
        }
        .alert(FamilyText.dissolveTitle, isPresented: $confirmDissolve) {
            Button("Delete group", role: .destructive) { Task { await family.dissolve(using: model) } }
            Button("Cancel", role: .cancel) {}
        } message: { Text(FamilyText.dissolveWarning) }
        .confirmationDialog(removalTitle,
                            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible) {
            if let member = removing {
                Button("Remove from group", role: .destructive) {
                    performMembershipAction(.remove(member))
                }
            }
            Button("Keep", role: .cancel) {}
        } message: {
            Text([String(localized: "They lose access. Their work stays in the group."),
                  removing?.isBooster == true ? BoostText.theirBoostStays : nil].compactMap { $0 }.joined(separator: " "))
        }
        .alert("Withdraw this invite?", isPresented: Binding(get: { withdrawing != nil }, set: { if !$0 { withdrawing = nil } }),
               presenting: withdrawing) { member in
            Button("Withdraw invite", role: .destructive) { performMembershipAction(.withdraw(member)) }
            Button("Keep", role: .cancel) {}
        } message: { member in
            Text(member.contact ?? member.title)
        }
    }

    private var removalTitle: String {
        guard let member = removing else { return "" }
        return String(localized: "Remove \(member.title)?")
    }

    private func performMembershipAction(_ action: MembershipAction) {
        let context = model.driveLinkContext
        failedMembershipAction = nil
        Task {
            let succeeded: Bool
            switch action {
            case .remove(let member), .withdraw(let member): succeeded = await family.remove(member, using: model)
            case .transfer(let choice): succeeded = await family.transfer(to: choice.member, leaving: choice.leaving, using: model)
            }
            if !succeeded, model.driveLinkContext == context, family.actionError != nil { failedMembershipAction = action }
        }
    }


    private func setAdmin(_ member: FamilyMember, _ admin: Bool) {
        Task { await family.setAdmin(member, admin: admin, using: model) }
    }

    private func pendingName(_ member: FamilyMember) -> String {
        let note = member.awaitsText ? model.activeOwnerID.flatMap { InviteTextBook.note(member.id, group: $0, app: model) } : nil
        return note?.name ?? member.person?.name ?? member.contact ?? member.title
    }

    private func pendingDetail(_ member: FamilyMember) -> String {
        if member.awaitsText {
            let note = model.activeOwnerID.flatMap { InviteTextBook.note(member.id, group: $0, app: model) }
            return InviteText.notOnImpoYet(note.map { PhoneNumbers.display($0.phone) } ?? member.contact)
        }
        let date = member.invitedAt.flatMap(ServerDate.parse)?.formatted(date: .abbreviated, time: .shortened)
        return [member.contact, date].compactMap { $0 }.joined(separator: " · ")
    }

    private func sendTextInvite(_ member: FamilyMember, group: Family) {
        let phone = InviteTextBook.note(member.id, group: group.id, app: model)?.phone
        messenger.open(group: group, phone: phone, app: model)
    }

    private func goBack() {
        guard !creatingBusy else { return }
        if hasInlineBack {
            if renaming { renaming = false }
            else { family.createRequested = false; creation = GroupCreationDraft() }
            focused = nil
            family.actionError = nil
            name = ""
        } else { dismiss() }
    }

    private func openOfferedGroup(_ path: [GroupRoute]) {
        if let onOpenGroup {
            onOpenGroup(path)
        } else {
            model.openGroupPage()
            if allowsModalBack { dismiss() }
        }
    }

    @ViewBuilder private func groupInfo(_ owner: String) -> some View {
        let current = family.openFamily(owner)
        let inviteGroup = model.groupForInvite(owner)
        if let count = model.familyPeopleCount(owner) { SectionEyebrow(text: FamilyText.people(count)) }
        memberGrid(owner, current: current, inviteGroup: inviteGroup)
        groupName(current?.name ?? model.spaceLook(owner).name ?? FamilyText.family, owner: owner)
        if current != nil { GroupMuteToggle(owner: owner) }
        let memberError = current == nil ? nil : family.memberError
        if let error = memberError ?? family.loadError {
            Text(error).font(AppFont.body).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("family.error")
            Button("Try again") {
                Task {
                    if memberError != nil { await family.refreshGroup(using: model) }
                    else { await family.refresh(using: model) }
                }
            }.buttonStyle(SecondaryButtonStyle()).disabled(family.loading)
                .accessibilityIdentifier(memberError == nil ? "family.retry" : "family.retry-members")
        }
        if let current { membershipActions(current) }
        Button(String(localized: "Report this group")) { reporting = ContentReportTarget(ownerID: owner, messageID: nil) }
            .buttonStyle(TextButtonStyle()).accessibilityIdentifier("family.report")
    }

    private func memberGrid(_ owner: String, current: Family?, inviteGroup: Family?) -> some View {
        let people = model.groupMembers(owner)
        let removable = family.members.filter { $0.status == "active" && FamilyRules.canRemove($0, in: current) }
        return LazyVGrid(columns: [GridItem(.adaptive(minimum: 64), spacing: AppSpace.s2, alignment: .top)], spacing: AppSpace.s3) {
            if current != nil, family.membersLoaded {
                ForEach(family.members) { member in
                    if FamilyRules.canSetAdmin(member, in: current) {
                        Menu {
                            if let onStartGroup, let person = member.person {
                                Button(PersonCardText.startGroup(member.title)) { onStartGroup(person) }
                            }
                            if member.isGroupAdmin {
                                Button(String(localized: "Remove admin")) { setAdmin(member, false) }
                            } else {
                                Button(String(localized: "Make admin")) { promoting = member }
                            }
                            if FamilyRules.canTransfer(to: member, in: current) {
                                Button("Make owner") { transfer = TransferChoice(member: member, leaving: false) }
                            }
                        }
                        label: { memberFace(member.title, imageURL: member.person?.imageUrl, isSelf: false, role: FamilyText.roleLabel(member), booster: member.isBooster, pro: member.isPro) }
                            .disabled(family.busy != nil).accessibilityIdentifier("family.member.transfer.\(member.id)")
                    } else if let onStartGroup, let person = member.person, !person.isSelf, member.status == "active" {
                        Menu {
                            Button(PersonCardText.startGroup(member.title)) { onStartGroup(person) }
                        } label: {
                            memberFace(member.title, imageURL: person.imageUrl, isSelf: false, role: FamilyText.roleLabel(member), booster: member.isBooster, pro: member.isPro)
                        }
                        .disabled(family.busy != nil).accessibilityIdentifier("family.member.startGroup.\(member.id)")
                    } else {
                        memberFace(member.title, imageURL: member.person?.imageUrl, isSelf: member.person?.isSelf == true,
                                   role: FamilyText.roleLabel(member), booster: member.isBooster, pro: member.isPro)
                    }
                }
                if let current, FamilyRules.canInvite(current) {
                    ForEach(family.pendingInvites) { member in
                        Button { pendingChoice = member } label: {
                            memberCell(pendingName(member), detail: FamilyText.roleLabel(member)) {
                                PersonAvatar(name: pendingName(member), imageURL: member.person?.imageUrl, size: 46, isSelf: false).opacity(0.55)
                            }
                        }.buttonStyle(PressStyle()).disabled(family.busy != nil).accessibilityIdentifier("family.pendingInvite")
                    }
                }
            } else {
                ForEach(Array(people.enumerated()), id: \.offset) { _, person in
                    memberFace(person.name, imageURL: person.imageUrl, isSelf: person.isSelf == true)
                }
            }
            if let inviteGroup {
                Button { inviting = .init(group: inviteGroup) } label: {
                    memberCell(String(localized: "Invite people"), lines: 2) { memberControl("plus") }
                }.buttonStyle(PressStyle()).accessibilityIdentifier("family.invite.send")
                Menu {
                    ForEach(removable) { member in
                        Button(role: .destructive) { removing = member } label: { Text(member.title) }
                    }
                } label: {
                    memberCell(String(localized: "Remove")) { memberControl("user-round-minus") }
                }.disabled(removable.isEmpty || family.busy != nil)
                    .opacity(removable.isEmpty ? 0.5 : 1)
                    .accessibilityLabel("Remove members").accessibilityIdentifier("family.members.remove")
            }
        }.accessibilityIdentifier("family.members")
    }

    private func memberFace(_ name: String, imageURL: String?, isSelf: Bool, role: String? = nil, booster: Bool = false, pro: Bool = false) -> some View {
        memberCell(isSelf ? String(localized: "\(name) (you)") : name, detail: role, booster: booster, pro: pro) {
            PersonAvatar(name: name, imageURL: imageURL, size: 46, isSelf: isSelf)
        }.accessibilityIdentifier("family.member")
    }

    private func memberCell<Picture: View>(_ title: String, lines: Int = 1, detail: String? = nil, booster: Bool = false, pro: Bool = false,
                                           @ViewBuilder picture: () -> Picture) -> some View {
        VStack(spacing: AppSpace.s1) {
            picture().accessibilityHidden(true)
            HStack(alignment: .lastTextBaseline, spacing: 2) {
                Text(title).font(AppFont.meta).lineLimit(lines).multilineTextAlignment(.center).foregroundStyle(InstantStyle.ink)
                if pro { ProMark(textSize: 12, relativeTo: .caption) }
            }
            if detail != nil || booster {
                HStack(spacing: 3) {
                    if booster { BoosterMark() }
                    if let detail { Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center) }
                }
            }
        }.frame(maxWidth: .infinity).contentShape(Rectangle()).accessibilityElement(children: .combine)
    }

    private func memberControl(_ icon: String) -> some View {
        ImpoIcon(icon, size: 20).foregroundStyle(InstantStyle.iconStrong)
            .frame(width: 46, height: 46).background(InstantStyle.secondary, in: Circle())
    }

    @ViewBuilder private func keptGroup(_ owner: String) -> some View {
        let look = model.spaceLook(owner)
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            groupName(look.name ?? FamilyText.family, owner: owner)
            if let role = model.accountSpaces?.looks[SpaceLookRules.key(owner)]?.role {
                Text(FamilyText.roleLabel(role: role)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
        }
        if let group = model.groupForInvite(owner) {
            Button("Invite people") { inviting = .init(group: group) }.buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("family.invite.send")
        }
        if let count = look.people { SectionEyebrow(text: FamilyText.people(count)) }
        VStack(spacing: 0) {
            ForEach(Array(model.groupMembers(owner).enumerated()), id: \.offset) { _, person in
                HStack(spacing: AppSpace.s3) {
                    PersonAvatar(name: person.name, imageURL: person.imageUrl, size: 36, isSelf: person.isSelf == true)
                    Text(person.isSelf == true ? String(localized: "\(person.name) (you)") : person.name)
                        .font(AppFont.ui).frame(maxWidth: .infinity, alignment: .leading)
                }.padding(.vertical, AppSpace.s2).accessibilityElement(children: .contain).accessibilityIdentifier("family.member")
            }
        }.accessibilityIdentifier("family.members")
        if let error = family.loadError {
            Text(error).font(AppFont.body).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("family.error")
            Button("Try again") { Task { await family.refresh(using: model) } }.buttonStyle(SecondaryButtonStyle())
        }
    }

    private var createForm: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            CircleCreateForm(draft: $creation)
                .disabled(model.listeningAuthorizationID == nil)
            if !creating { createDock }
            if family.family != nil && !creating {
                Button("Cancel", action: goBack).buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("family.create.cancel")
            }
        }
        .disabled(creatingBusy)
        .onAppear(perform: seedCreation)
        .task { await family.loadKnownPeople(using: model) }
    }

    private var createDock: some View {
        VStack(spacing: AppSpace.s2) {
            if !creatingBusy, let error = creation.invited.isEmpty ? family.actionError
                : (family.actionError ?? String(localized: "Your Circle was created. Try setting up its agent again or skip this step.")) {
                VStack(spacing: 0) {
                    Text(error).font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading).accessibilityIdentifier("family.setup.error")
                    if let created = creation.created, !creation.invited.isEmpty {
                        Button("Skip setup") { finishCreate(created) }.buttonStyle(TextButtonStyle())
                            .accessibilityIdentifier("family.setup.skip")
                    }
                }
                .padding(AppSpace.s3)
                .background(InstantStyle.paperElevated, in: RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
                .overlay(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous).strokeBorder(InstantStyle.borderStrong, lineWidth: 1))
            }
            CircleCreateDock(draft: creation, busy: creatingBusy, create: createGroup)
        }
        .disabled(model.listeningAuthorizationID == nil)
    }

    private func seedCreation() {
        guard creating, let person = family.createWith else { return }
        family.createWith = nil
        guard model.canStartCircle(with: .person(person)) else { return }
        var draft = GroupCreationDraft()
        draft.suggested = person
        draft.people = [person.userId]
        draft.typedName = PersonCardText.groupName(model.accountName, person.name)
        creation = draft
    }

    private var creatingBusy: Bool { submitting || family.busy.map { ["create", "setup", "invitePeople"].contains($0) } ?? false }

    private func createGroup() {
        let people = creation.selection(using: model).people
        guard let name = creation.name, let first = people.first, let login = model.listeningAuthorizationID else { return }
        let draft = creation
        submitCreation {
            var group = draft.created
            var initialInvite: FamilyMember?
            if group == nil {
                var made: FamilyCreation?
                guard await family.create(name: name, inviting: first.inviteContact, using: model, onCreated: { made = $0 }),
                      let made, login == model.listeningAuthorizationID else { return }
                creation.created = made.family
                group = made.family
                initialInvite = made.initialInvite
            }
            guard let group else { return }
            if draft.invited.isEmpty {
                let outcomes = await family.invite(people, to: group, initialInvite: initialInvite, using: model)
                guard login == model.listeningAuthorizationID else { return }
                guard outcomes.contains(where: { $0.memberId != nil }) else {
                    switch outcomes.first?.result {
                    case .failed(let message), .already(let message): family.actionError = message
                    default: family.actionError = GroupCreationDraft.inviteRequired
                    }
                    return
                }
                creation.invited = outcomes
            }
            if draft.scene != .blank || name != group.name {
                guard await family.use(draft.scene, replacing: nil, name: name == group.name ? nil : name,
                                       requestID: draft.requestID, owner: group.id, using: model) else { return }
            }
            finishCreate(group)
        }
    }

    private func submitCreation(_ work: @escaping @MainActor () async -> Void) {
        guard !creatingBusy, family.busy == nil else { return }
        submitting = true
        focused = nil
        Task {
            await work()
            submitting = false
        }
    }

    private func finishCreate(_ group: Family) {
        let invited = creation.invited
        guard !invited.isEmpty else { return }
        creation = GroupCreationDraft()
        family.actionError = nil
        family.newCircle = group
        if let onCreated { onCreated(group, invited) }
        else {
            family.offeredSwitch = nil
            model.switchContext(to: group.id)
            openOfferedGroup(GroupRoute.path(owner: group.id))
        }
    }

    private func groupPicture(_ owner: String) -> GroupPicture? {
        if case .sticker(let picture) = model.spaceLook(owner).picture { return picture }
        return nil
    }

    private func familySection(_ current: Family) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            groupName(current.name, owner: current.id)
            members(current)

            SectionEyebrow(text: String(localized: "You in this group"))
            FamilyShareLocationToggle(group: current)

            membershipActions(current)
        }
    }

    private func groupName(_ title: String, owner: String) -> some View {
        let canRename = model.canRenameGroup(owner)
        return VStack(alignment: .leading, spacing: AppSpace.s2) {
            if renaming && canRename {
                nameField($name, prompt: String(localized: "Circle name"))
                HStack(spacing: AppSpace.s3) {
                    Button("Cancel", action: goBack).buttonStyle(SecondaryButtonStyle())
                    Button(family.busy == "rename" ? String(localized: "Saving…") : String(localized: "Save")) {
                        let proposedName = name
                        Task { if await family.rename(proposedName, using: model, owner: owner) { renaming = false } }
                    }.buttonStyle(PrimaryButtonStyle())
                        .disabled(FamilyRules.validName(name) == nil || family.busy != nil || model.listeningAuthorizationID == nil)
                        .accessibilityIdentifier("family.rename.save")
                }
            } else {
                let current = family.openFamily(owner)
                let boosted = current?.boosted ?? model.groupBoosted(owner)
                HStack(alignment: .center, spacing: AppSpace.s3) {
                    Button { choosingPicture = owner } label: {
                        GroupListPicture(picture: model.spaceLook(owner).picture, personal: false, size: 48, boosted: boosted == true)
                            .overlay(alignment: boosted == true ? .topTrailing : .bottomTrailing) {
                                if canRename && model.listeningAuthorizationID != nil {
                                    EditPictureBadge(size: 22).offset(x: 5, y: boosted == true ? -5 : 5)
                                }
                            }
                    }
                    .buttonStyle(PressStyle()).disabled(!canRename || model.listeningAuthorizationID == nil)
                    .accessibilityLabel(String(localized: "Change Circle picture"))
                    .accessibilityValue(boosted == true ? BoostText.pictureLabel(title) : "")
                    .accessibilityIdentifier("family.picture")
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text(title).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(2)
                            .accessibilityIdentifier("family.name")
                        if let boosted, !embedded {
                            let pill = BoostStatePill(boosted: boosted, count: current?.boosts)
                            if owner.lowercased() == model.activeOwnerID?.lowercased() {
                                Button { if let onBoost { onBoost() } else { boosting = true } } label: {
                                    pill.padding(.vertical, AppSpace.s2).contentShape(Rectangle()).padding(.vertical, -AppSpace.s2)
                                }
                                .buttonStyle(.plain).accessibilityIdentifier("family.boost.pill")
                            } else {
                                pill
                            }
                        }
                    }
                    Spacer(minLength: 0)
                    if canRename {
                        Button { name = title; renaming = true; focused = .name } label: {
                            ImpoIcon("pencil", size: 18).frame(width: 44, height: 44)
                        }.buttonStyle(ToolbarButtonStyle()).accessibilityLabel("Rename Circle").accessibilityIdentifier("family.rename")
                            .disabled(model.listeningAuthorizationID == nil)
                    }
                }
                Text(FamilyText.sharedChat).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("family.about")
            }
            if embedded || !renaming && !family.createRequested { actionError }
        }
    }

    private func membershipActions(_ current: Family) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            if FamilyRules.canLeave(current) {
                Button(family.busy == "leave" ? String(localized: "Leaving…") : String(localized: "Leave group"), role: .destructive) { confirmLeave = true }
                    .buttonStyle(TextButtonStyle()).disabled(family.busy != nil).accessibilityIdentifier("family.leave")
            }
            if FamilyRules.canDissolve(current) {
                if family.members.contains(where: { FamilyRules.canTransfer(to: $0, in: current) }) {
                    Button("Leave group", role: .destructive) { choosingSuccessor = true }
                        .buttonStyle(TextButtonStyle()).disabled(family.busy != nil).accessibilityIdentifier("family.leave")
                }
                Button(family.busy == "dissolve" ? String(localized: "Deleting…") : String(localized: "Delete group"), role: .destructive) { confirmDissolve = true }
                    .buttonStyle(TextButtonStyle()).disabled(family.busy != nil).accessibilityIdentifier("family.dissolve")
            }
        }.padding(.top, AppSpace.s5)
    }

    @ViewBuilder private func members(_ current: Family) -> some View {
        if FamilyRules.canInvite(current) {
            Button("Invite people") { inviting = .init(group: current) }.buttonStyle(PrimaryButtonStyle())
                .accessibilityIdentifier("family.invite.send")
        }

        SectionEyebrow(text: FamilyText.people(family.members.count))
        VStack(spacing: 0) {
            ForEach(family.members) { member in
                memberRow(member, in: current)
                if member.id != family.members.last?.id { Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline) }
            }
        }.accessibilityIdentifier("family.members")
        if FamilyRules.canInvite(current), !family.pendingInvites.isEmpty {
            pendingInvites(current)
        }
    }

    private func pendingInvites(_ current: Family) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            SectionEyebrow(text: String(localized: "Pending invites"))
            ForEach(family.pendingInvites) { member in
                let note = member.awaitsText ? InviteTextBook.note(member.id, group: current.id, app: model) : nil
                HStack(spacing: AppSpace.s3) {
                    VStack(alignment: .leading, spacing: AppSpace.s1) {
                        Text(note?.name ?? member.person?.name ?? member.contact ?? member.title).font(AppFont.ui).foregroundStyle(InstantStyle.ink)
                        if member.awaitsText {
                            Text(InviteText.notOnImpoYet(note.map { PhoneNumbers.display($0.phone) } ?? member.contact))
                                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        } else if let date = member.invitedAt.flatMap(ServerDate.parse) {
                            Text(date.formatted(date: .abbreviated, time: .shortened)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                        }
                        Button(InviteMessenger.label) { sendTextInvite(member, group: current) }
                            .buttonStyle(TextButtonStyle()).disabled(messenger.busy)
                            .accessibilityIdentifier("family.pendingInvite.text")
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    if FamilyRules.canRemove(member, in: current) {
                        Button("Cancel", role: .destructive) { withdrawing = member }
                            .buttonStyle(TextButtonStyle()).disabled(family.busy != nil)
                            .accessibilityIdentifier("family.pendingInvite.cancel")
                    }
                }.accessibilityElement(children: .contain).accessibilityIdentifier("family.pendingInvite")
            }
        }.accessibilityIdentifier("family.pendingInvites")
    }

    /// Why a tap that would change the space did nothing (a Rewind is recording).

    private func memberRow(_ member: FamilyMember, in current: Family) -> some View {
        HStack(spacing: AppSpace.s3) {
            PersonAvatar(name: member.title, imageURL: member.person?.imageUrl, size: 36, isSelf: member.person?.isSelf == true)
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .lastTextBaseline, spacing: 3) {
                    Text(member.person?.isSelf == true ? String(localized: "\(member.title) (you)") : member.title).font(AppFont.ui).foregroundStyle(InstantStyle.ink).lineLimit(1)
                    if member.isPro { ProMark(textSize: 15, relativeTo: .subheadline) }
                }
                HStack(spacing: 3) {
                    if member.isBooster { BoosterMark() }
                    Text(FamilyText.roleLabel(member)).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
                }
            }.frame(maxWidth: .infinity, alignment: .leading)
            if FamilyRules.canRemove(member, in: current) {
                if FamilyRules.canSetAdmin(member, in: current) {
                    Button(member.isGroupAdmin ? String(localized: "Remove admin") : String(localized: "Make admin")) {
                        if member.isGroupAdmin { setAdmin(member, false) } else { promoting = member }
                    }.buttonStyle(TextButtonStyle()).disabled(family.busy != nil)
                }
                if FamilyRules.canTransfer(to: member, in: current) {
                    Button("Make owner") { transfer = TransferChoice(member: member, leaving: false) }
                        .buttonStyle(TextButtonStyle()).disabled(family.busy != nil)
                }
                // A word, not ✕: beside a person ✕ reads as "close".
                Button("Remove") { removing = member }
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).frame(minHeight: 44).contentShape(Rectangle())
                    .buttonStyle(PressStyle()).disabled(family.busy != nil)
                    .accessibilityLabel("Remove \(member.title)")
                    .accessibilityIdentifier("family.member.remove")
            }
        }.padding(.vertical, AppSpace.s2).accessibilityElement(children: .contain).accessibilityIdentifier("family.member")
    }

    @State private var strandedNotice: String?
    @State private var deleting: AppModel.StrandedFamilyWork?

    /// Never uploaded elsewhere, never deleted by itself: Retry in the same Family, or Delete after a confirmation.
    private func strandedRow(_ work: AppModel.StrandedFamilyWork) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text("Waiting from \(work.name)").font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
            Text(FamilyText.strandedDetail(rewinds: work.rewinds, message: work.message))
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            if let strandedNotice { Text(strandedNotice).font(AppFont.meta).foregroundStyle(InstantStyle.accent) }
            HStack(spacing: AppSpace.s3) {
                Button("Delete", role: .destructive) { deleting = work }.buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("family.stranded.delete")
                Button("Retry") {
                    Task { strandedNotice = await model.retryStranded(work) }
                }.buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("family.stranded.retry")
            }
        }.padding(AppSpace.s3).paperSurface(cornerRadius: AppRadii.lg).accessibilityElement(children: .contain)
            .accessibilityIdentifier("family.stranded")
            .alert("Delete waiting items from \(work.name)?", isPresented: Binding(get: { deleting == work }, set: { if !$0 { deleting = nil } })) {
                Button("Delete", role: .destructive) {
                    Task {
                        do { try await model.deleteStranded(work, listening: listening); strandedNotice = nil }
                        catch { strandedNotice = String(localized: "Couldn't delete them. They're still on this iPhone.") }
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: { Text(FamilyText.deleteStrandedWarning) }
    }


    private func nameField(_ value: Binding<String>, prompt: String, submit: SubmitLabel = .done) -> some View {
        TextField(text: value, prompt: Text(prompt).foregroundStyle(InstantStyle.tertiary)) { Text("Circle name") }
            .focused($focused, equals: .name).submitLabel(submit)
            .font(AppFont.ui).padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface(focused: focused == .name)
            .accessibilityLabel(Text("Circle name"))
            .accessibilityIdentifier("family.name.field")
    }

    @ViewBuilder private var actionError: some View {
        if let error = family.actionError {
            Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.accent).fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("family.action.error")
            if let action = failedMembershipAction {
                Button(String(localized: "Try again for \(action.target)")) {
                    switch action {
                    case .remove(let member): removing = member
                    case .withdraw(let member): withdrawing = member
                    case .transfer(let choice): transfer = choice
                    }
                }.buttonStyle(SecondaryButtonStyle()).disabled(family.busy != nil)
            }
        }
    }
}

/// The code of a new invite, with Share (any app: Messages, WeChat, email) and Copy. It is shown once.
struct FamilySpaceNote: View {
    @Environment(AppModel.self) private var model
    /// The line, from the Family's name.
    let text: (String) -> String
    var body: some View {
        if let name = model.activeFamilyName {
            HStack(alignment: .top, spacing: AppSpace.s2) {
                FamilyMark(size: 16).padding(.top, 2)
                Text(text(name)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
            }
            .padding(AppSpace.s3).frame(maxWidth: .infinity, alignment: .leading)
            .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
            .accessibilityElement(children: .combine).accessibilityIdentifier("family.space-note")
        }
    }
}

/// The Family mark next to the context name.
struct FamilyMark: View {
    var size: CGFloat = 14
    var body: some View { ImpoIcon("users", size: size).foregroundStyle(InstantStyle.icon).accessibilityHidden(true) }
}

struct FamilyInvitationsView: View {
    @Environment(AppModel.self) private var model
    let preferredInviteID: String?
    let onOpenGroup: ([GroupRoute]) -> Void

    private var family: FamilyModel { model.family }

    var body: some View {
        SettingsPage(title: String(localized: "Invitations")) {
            PanelScroll {
                if let offered = family.offeredSwitch { FamilyInviteSwitchOffer(offered: offered, onOpen: onOpenGroup) }
                if !family.invites.isEmpty {
                    FamilyInvitationRows(invites: orderedInvites, showsHeading: false, showsError: true, onOpen: onOpenGroup)
                } else if !family.contextsLoaded && family.accountError == nil && model.familyEnabled {
                    ProgressView("Loading invitations…")
                } else if let error = family.accountError {
                    StatusLine(text: error, tone: .attention)
                    Button("Try again") { Task { await family.refreshAccount(using: model) } }.buttonStyle(SecondaryButtonStyle())
                } else if family.offeredSwitch == nil {
                    Text("No invitations").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                }
            }
        }
        .task { await family.refreshAccount(using: model, ifStale: true) }
        .onDisappear { family.actionError = nil }
    }

    private var orderedInvites: [FamilyInvite] {
        guard let id = preferredInviteID, let invite = family.invites.first(where: { $0.id.lowercased() == id.lowercased() }) else { return family.invites }
        return [invite] + family.invites.filter { $0.id != invite.id }
    }
}

private struct FamilyInvitationRows: View {
    @Environment(AppModel.self) private var model
    let invites: [FamilyInvite]
    var showsHeading = true
    var showsError = false
    var onOpen: (([GroupRoute]) -> Void)?
    @State private var showsDisclosure: String?

    private var family: FamilyModel { model.family }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            if showsHeading { SectionEyebrow(text: String(localized: "Invites")) }
            ForEach(invites) { invite in card(invite) }
            if showsError, let error = family.actionError {
                StatusLine(text: error, tone: .attention).accessibilityIdentifier("family.action.error")
            }
        }
    }

    private func card(_ invite: FamilyInvite) -> some View {
        let consent = model.aiConsent == true
        return VStack(alignment: .leading, spacing: AppSpace.s3) {
            HStack(spacing: AppSpace.s3) {
                PersonAvatar(name: invite.from.name, imageURL: invite.from.imageUrl, size: 40)
                    .overlay(alignment: .topTrailing) { GroupInvitationDot() }
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(invite.from.name) invited you to the Circle “\(invite.familyName)”.")
                        .font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                    if let date = invite.expiresAt.flatMap(ServerDate.parse) {
                        Text(FamilyText.expires(date.formatted(.dateTime.locale(Locale(identifier: InterfaceLanguage.current)).year().month(.abbreviated).day())))
                            .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                }
            }
            if !invite.people.isEmpty {
                HStack(spacing: AppSpace.s2) {
                    FacePile(names: invite.people.map(\.name), images: invite.people.map(\.imageUrl), size: 30)
                    Text(FamilyNames.inLine(invite.people.map(\.name), family: invite.familyName))
                        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }.accessibilityIdentifier("family.invite.people")
            }
            GroupRulesList(lines: FamilyText.joinRules).accessibilityIdentifier("family.invite.rules")
            if !consent { consentNote(invite) }
            HStack(spacing: AppSpace.s3) {
                Button("Decline") { Task { await family.decline(invite, using: model) } }
                    .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("family.invite.decline")
                Button(family.busy == invite.id ? String(localized: "Joining…") : consent ? String(localized: "Accept") : String(localized: "Allow and join")) {
                    Task { await accept(invite, allowAI: !consent) }
                }
                .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("family.invite.accept")
            }.disabled(family.busy != nil)
        }
        .padding(AppSpace.s4).paperSurface(cornerRadius: AppRadii.lg).accessibilityElement(children: .contain)
        .accessibilityIdentifier("family.invite")
    }

    private func consentNote(_ invite: FamilyInvite) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            HStack(spacing: AppSpace.s2) {
                ImpoIcon("shield-check", size: 18).foregroundStyle(InstantStyle.iconStrong)
                Text(FamilyConsentText.title).font(AppFont.rowTitle)
            }
            Text(FamilyConsentText.summary(invite.familyName)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                .fixedSize(horizontal: false, vertical: true)
            Button(showsDisclosure == invite.id ? String(localized: "Hide the full details") : String(localized: "Everything that is sent and who receives it")) {
                withAnimation { showsDisclosure = showsDisclosure == invite.id ? nil : invite.id }
            }.buttonStyle(TextButtonStyle()).accessibilityIdentifier("family.invite.consent.details")
            if showsDisclosure == invite.id { AIDisclosureText().padding(.top, AppSpace.s2) }
        }.accessibilityIdentifier("family.invite.consent")
    }

    private func accept(_ invite: FamilyInvite, allowAI: Bool) async {
        if allowAI, model.aiConsent != true {
            do { try await model.setAIConsent(true) } catch {
                family.actionError = FamilyText.message(for: error)
                return
            }
        }
        guard await family.accept(invite, using: model), let onOpen, let path = family.switchToOffered(using: model) else { return }
        onOpen(path)
    }
}

private struct FamilyInviteSwitchOffer: View {
    @Environment(AppModel.self) private var model
    let offered: OwnerContext
    let onOpen: ([GroupRoute]) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text(FamilyText.joinedOffer(offered.name))
                .font(AppFont.body).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
            HStack(spacing: AppSpace.s3) {
                Button("Not now") { model.family.offeredSwitch = nil }.buttonStyle(SecondaryButtonStyle())
                Button(FamilyText.open(offered.name)) {
                    if let path = model.family.switchToOffered(using: model) { onOpen(path) }
                }.buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("family.offer.switch")
            }
        }.padding(AppSpace.s3).paperSurface(cornerRadius: AppRadii.lg).accessibilityElement(children: .contain)
            .accessibilityIdentifier("family.offer")
    }
}

struct EditPictureBadge: View {
    var size: CGFloat = 26

    var body: some View {
        ImpoIcon("pencil", size: size * 0.5).foregroundStyle(InstantStyle.iconStrong)
            .frame(width: size, height: size).background(InstantStyle.paperElevated, in: Circle())
            .overlay(Circle().strokeBorder(InstantStyle.border, lineWidth: 1))
            .accessibilityHidden(true)
    }
}

struct PersonAvatar: View {
    @Environment(AppModel.self) private var app: AppModel?
    let name: String
    let imageURL: String?
    var size: CGFloat = 28
    var pending = false
    var isSelf = false
    var tile = false
    /// The picture read for `imageURL`; a picture read for another address is never drawn.
    @State private var loaded: (address: String, image: UIImage)?

    private var address: String? {
        guard let app else { return imageURL }
        return app.personImageAddress(imageURL, isSelf: isSelf)
    }

    private var picture: UIImage? {
        guard !pending, let address else { return nil }
        if let preview = app?.ownPhotoPreview(address: address, isSelf: isSelf) { return preview }
        if let loaded, loaded.address == address { return loaded.image }
        return FaceImages.shared.cached(address)
    }

    var body: some View {
        ZStack {
            (pending ? InstantStyle.secondary : InstantStyle.faceFill)
            if pending { ImpoIcon("mail", size: size * 0.45).foregroundStyle(InstantStyle.icon) }
            else if let picture { Image(uiImage: picture).resizable().scaledToFill() }
            else { Text(PersonInitials.of(name)).font(.system(size: size * 0.4, weight: .medium)).foregroundStyle(InstantStyle.faceInitials) }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: tile ? size * 0.18 : size / 2, style: .circular))
        .accessibilityHidden(true)
        .task(id: pending ? nil : address) {
            guard !pending, let address, loaded?.address != address else { return }
            if let image = await FaceImages.shared.load(address), !Task.isCancelled { loaded = (address, image) }
        }
    }
}

enum PersonInitials {
    /// "Ada Lovelace" → "AL"; one word → its first letter; nothing → "?".
    static func of(_ name: String) -> String {
        let words = name.split(whereSeparator: { $0.isWhitespace }).filter { $0.first?.isLetter == true || $0.first?.isNumber == true }
        let letters = words.prefix(2).compactMap { $0.first.map { String($0).uppercased() } }
        return letters.isEmpty ? "?" : letters.joined()
    }
}

/// Someone else's message in a Family or a shared gadget's conversation (contracts/family.md, Others' messages on the
/// left), as in a WeChat group: their picture, then a column with their name over the bubble, whose small corner points
/// at the picture. `below` (files, the `Said to` caption) follows under the bubble, aligned with it. Every message from
/// someone else shows the picture and the name, also several in a row from the same person.
struct OthersMessage<Below: View>: View {
    let author: MessageAuthor
    let text: String
    /// "chat.message" names the name line "chat.message.author" and the bubble "chat.message.user".
    let identifier: String
    /// Between the bubble and what follows it, as on the own side.
    var spacing: CGFloat = 8
    var reply: (() -> Void)? = nil
    var askAgent: MessageMenu.AskAgent? = nil
    var delete: (() -> Void)? = nil
    var handle: MarkdownMessageHandle? = nil
    var mentions: [MessageMention] = []
    @ViewBuilder let below: Below

    var body: some View {
        HStack(alignment: .top, spacing: ConversationStyle.pictureGap) {
            AuthorPicture(author: author)
            VStack(alignment: .leading, spacing: 4) {
                HStack(alignment: .lastTextBaseline, spacing: 3) {
                    Text(author.name).font(AppFont.scaled(12, relativeTo: .caption)).foregroundStyle(InstantStyle.muted)
                        .lineLimit(1).truncationMode(.tail)
                        .accessibilityLabel("From \(author.name)")
                    if author.isPro && !author.isGadget { ProMark(textSize: 12, relativeTo: .caption) }
                }
                .accessibilityElement(children: .combine).accessibilityIdentifier("\(identifier).author")
                VStack(alignment: .leading, spacing: spacing) {
                    if !text.isEmpty {
                        MessageBubble(text: text, side: .others, reply: reply, askAgent: askAgent, delete: delete, handle: handle, mentions: mentions)
                            .accessibilityIdentifier("\(identifier).user")
                    }
                    below
                }
            }
        }
        .padding(.trailing, 40).frame(maxWidth: .infinity, alignment: .leading)
    }
}

private struct OwnMessage<Content: View>: View {
    @Environment(AppModel.self) private var model: AppModel?
    let content: Content

    var body: some View {
        let name = model?.accountName ?? ""
        HStack(alignment: .top, spacing: ConversationStyle.pictureGap) {
            content.frame(maxWidth: .infinity, alignment: .trailing)
            PersonAvatar(name: name.isEmpty ? String(localized: "Account") : name, imageURL: nil, size: ConversationStyle.pictureSize, isSelf: true)
                .allowsHitTesting(false)
        }
    }
}

extension View {
    @ViewBuilder func ownPicture(_ isOwn: Bool) -> some View {
        if isOwn { OwnMessage(content: self) } else { self }
    }
}

private struct AuthorPicture: View {
    @Environment(\.mentionMember) private var mention
    @Environment(\.personCard) private var card
    let author: MessageAuthor
    static let size = ConversationStyle.pictureSize
    var body: some View {
        if author.isGadget {
            ImpoIcon("waypoints", size: Self.size * 0.45).foregroundStyle(InstantStyle.icon)
                .frame(width: Self.size, height: Self.size).background(InstantStyle.secondary, in: Circle())
                .accessibilityHidden(true)
        } else {
            PersonAvatar(name: author.name, imageURL: author.imageUrl, size: Self.size, isSelf: author.isSelf)
                .mentionsAuthor(author, with: mention, card: card)
        }
    }
}

extension View {
    /// The notice after the app fell back to Personal or the person left the Family, over whatever shows next: Main
    /// Chat, or setup when a Family reopened at a cold start turned out unavailable.
    func familyNoticeAlert(_ model: AppModel) -> some View {
        alert(FamilyText.family, isPresented: Binding(get: { model.familyNotice != nil }, set: { if !$0 { model.familyNotice = nil } })) {
            Button("OK", role: .cancel) { model.familyNotice = nil }
        } message: { Text(model.familyNotice ?? "") }
    }
}

struct GroupRulesList: View {
    let lines: [String]

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s1) {
            ForEach(lines, id: \.self) { line in
                HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
                    Text(verbatim: "•").accessibilityHidden(true)
                    Text(line).fixedSize(horizontal: false, vertical: true)
                }
            }
        }
        .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
        .accessibilityRepresentation {
            List(lines, id: \.self) { line in Text(line) }
        }
    }
}
