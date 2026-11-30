import SwiftUI
import InstantClient

/// The Family page (contracts/family.md), opened from the switch in Main Chat and from Settings: create and name
/// a Family, its people, the person's own invites, leaving and deleting it. Shown only when the server allows
/// Family for the account. It has no switch of its own; the switch is in Main Chat.
struct FamilySettingsView: View {
    @Environment(AppModel.self) private var model
    @Environment(ListeningModel.self) private var listening
    @State private var name = ""
    @State private var renaming = false
    @State private var confirmLeave = false
    @State private var confirmDissolve = false
    @State private var removing: FamilyMember?
    @State private var showPlan = false
    @FocusState private var focused: Field?
    private enum Field { case name }

    private var family: FamilyModel { model.family }

    var body: some View {
        SettingsPage(title: "Group") {
            ScrollView {
                VStack(alignment: .leading, spacing: AppSpace.s5) {
                    if !model.familyShown {
                        // Leaving or a removal can take the gate away (contracts/family.md, Feature gate).
                        Text("You're not in a group.").font(AppFont.body).foregroundStyle(InstantStyle.muted)
                            .accessibilityIdentifier("family.unavailable")
                        ForEach(model.stranded) { strandedRow($0) }
                        codeEntry
                    } else if !family.readIsOpen(model.activeOwnerID) && family.loadError == nil {
                        ProgressView("Loading your group…").frame(maxWidth: .infinity).padding(.vertical, AppSpace.s6)
                            .accessibilityIdentifier("family.loading")
                    } else if let error = family.loadError, !family.readIsOpen(model.activeOwnerID) {
                        Text(error).font(AppFont.body).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("family.error")
                        Button("Try again") { Task { await family.refresh(using: model) } }.buttonStyle(SecondaryButtonStyle())
                    } else {
                        ForEach(model.stranded.filter { $0.ownerId != model.activeOwnerID }) { strandedRow($0) }
                        if let offered = family.offeredSwitch { switchOffer(offered) }
                        // A super admin making another Family: the form first, over the open Family's page.
                        if family.family != nil, family.createRequested, family.canCreate { createSection }
                        if let current = family.family { familySection(current) }
                        else if family.canCreate { createSection }
                        else if family.invites.isEmpty {
                            Text("You're not in a group. When someone invites you, the invite shows here.")
                                .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                                .accessibilityIdentifier("family.none")
                        }
                        if !family.invites.isEmpty { invitesSection }
                        if family.mayJoin { codeEntry }
                        if let error = family.loadError { Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                    }
                }.padding(.horizontal, AppLayout.pageInset).padding(.vertical, AppSpace.s4)
            }.scrollIndicators(.hidden).refreshable { await family.refresh(using: model) }
        }
        .task {
            await family.refresh(using: model)
            #if DEBUG
            // `--family-confirm dissolve|leave` opens that confirmation for hand-check screenshots.
            let arguments = ProcessInfo.processInfo.arguments
            if let index = arguments.firstIndex(of: "--family-confirm"), arguments.indices.contains(index + 1) {
                confirmDissolve = arguments[index + 1] == "dissolve" && FamilyRules.canDissolve(family.family)
                confirmLeave = arguments[index + 1] == "leave" && FamilyRules.canLeave(family.family)
            }
            #endif
        }
        .onDisappear { family.actionError = nil; family.shownCode = nil; family.createRequested = false }
        .sheet(isPresented: $showPlan, onDismiss: { Task { await family.refresh(using: model) } }) {
            ProPaywallView(reason: .plan, personalPlan: AccountPlan(tier: "free"))
        }
        // Joining with a code, over this page: it is a sheet itself, so the app's own cover cannot show from here.
        .fullScreenCover(item: $joining) { flow in FamilyJoinView(flow: flow) }
        .confirmationDialog("Leave \(family.family?.name ?? "this group")?", isPresented: $confirmLeave, titleVisibility: .visible) {
            Button("Leave group", role: .destructive) { Task { await family.leave(using: model) } }
            Button("Cancel", role: .cancel) {}
        } message: { Text(FamilyText.leaveWarning) }
        .alert(FamilyText.dissolveTitle, isPresented: $confirmDissolve) {
            Button("Delete group", role: .destructive) { Task { await family.dissolve(using: model) } }
            Button("Cancel", role: .cancel) {}
        } message: { Text(FamilyText.dissolveWarning) }
        .confirmationDialog(removing.map { $0.isPending ? "Cancel this invite?" : "Remove \($0.title)?" } ?? "",
                            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), titleVisibility: .visible) {
            if let member = removing {
                Button(member.isPending ? "Cancel invite" : "Remove from group", role: .destructive) {
                    Task { await family.remove(member, using: model) }
                }
            }
            Button("Keep", role: .cancel) {}
        } message: {
            if removing?.isPending == false { Text("They lose access at once. Everything they wrote stays in the group.") }
        }
    }


    @ViewBuilder private var createSection: some View {
        if family.creationRequiresPro {
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                SectionEyebrow(text: "Create a group")
                Text("Creating a group requires Impo Pro. \(FamilyText.sharedBilling)")
                    .font(AppFont.body).foregroundStyle(InstantStyle.muted)
                HStack(spacing: AppSpace.s3) {
                    if family.family != nil {
                        Button("Cancel") { family.createRequested = false }.buttonStyle(SecondaryButtonStyle())
                    }
                    Button("See Impo Pro") { showPlan = true }.buttonStyle(PrimaryButtonStyle())
                        .accessibilityIdentifier("family.create.pro")
                }
            }
        } else {
            createForm
        }
    }

    private var createForm: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text(FamilyText.createIntro)
                .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            Text(FamilyText.sharedBilling)
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            // Creating a Family turns location sharing on, as joining does.
            HStack(alignment: .top, spacing: AppSpace.s2) {
                ImpoIcon("map-pin", size: 16).foregroundStyle(InstantStyle.iconStrong).padding(.top, 2).accessibilityHidden(true)
                Text("**\(FamilyText.locationTitle)** \(FamilyText.locationDetail("the group"))")
                    .font(AppFont.bodySmall).fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityElement(children: .combine).accessibilityIdentifier("family.create.location")
            SectionEyebrow(text: "Create a group")
            nameField(prompt: "Group name, for example The Smiths")
            actionError
            HStack(spacing: AppSpace.s3) {
                // Another Family: the open one's page is below, so the form can be closed.
                if family.family != nil {
                    Button("Cancel") { family.createRequested = false; family.actionError = nil; name = "" }.buttonStyle(SecondaryButtonStyle())
                        .accessibilityIdentifier("family.create.cancel")
                }
                Button(family.busy == "create" ? "Creating…" : "Create group") { Task { if await family.create(name: name, using: model) { name = "" } } }
                    .buttonStyle(PrimaryButtonStyle())
                    .disabled(FamilyRules.validName(name) == nil || family.busy != nil)
                    .accessibilityIdentifier("family.create")
            }
        }
    }


    private func familySection(_ current: Family) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                if renaming {
                    nameField(prompt: "Group name")
                    HStack(spacing: AppSpace.s3) {
                        Button("Cancel") { renaming = false; family.actionError = nil }.buttonStyle(SecondaryButtonStyle())
                        Button(family.busy == "rename" ? "Saving…" : "Save") {
                            Task { if await family.rename(name, using: model) { renaming = false } }
                        }.buttonStyle(PrimaryButtonStyle()).disabled(FamilyRules.validName(name) == nil || family.busy != nil)
                            .accessibilityIdentifier("family.rename.save")
                    }
                } else {
                    HStack(alignment: .center, spacing: AppSpace.s2) {
                        FamilyMark(size: 18)
                        Text(current.name).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(2)
                            .accessibilityIdentifier("family.name")
                        Spacer(minLength: 0)
                        Button { name = current.name; renaming = true; focused = .name } label: { ImpoIcon("pencil", size: 18).frame(width: 44, height: 44) }
                            .buttonStyle(ToolbarButtonStyle()).accessibilityLabel("Rename group").accessibilityIdentifier("family.rename")
                    }
                    // What a Family is, for the person who was invited into one and never saw the create form.
                    Text(FamilyText.about).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                        .accessibilityIdentifier("family.about")
                    if current.role == "owner" {
                        Text(FamilyText.sharedBilling).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    }
                }
                // While the create form is open above, its failure shows there.
                if !renaming && !family.createRequested { actionError }
            }
            if FamilyRules.canInvite(current) { inviteSection }

            SectionEyebrow(text: FamilyText.people(family.members.filter { !$0.isPending }.count))
            VStack(spacing: 0) {
                ForEach(family.members) { member in
                    memberRow(member, in: current)
                    if member.id != family.members.last?.id { Rectangle().fill(InstantStyle.border).frame(height: AppLayout.hairline) }
                }
            }.accessibilityIdentifier("family.members")

            SectionEyebrow(text: "You in this group")
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                FamilyShareLocationToggle(sharing: current.sharesLocation)
                Text(current.sharesLocation
                     ? "Your group sees where you are when you open the group on this iPhone, and where you went while its Home is open."
                     : "Your group can't see where you are. What you shared before stays hidden until you turn this on again.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }

            // Leaving and deleting are rare and final: quiet text at the end of the page, never its main button.
            VStack(alignment: .leading, spacing: AppSpace.s1) {
                if FamilyRules.canLeave(current) {
                    Button(family.busy == "leave" ? "Leaving…" : "Leave group", role: .destructive) { confirmLeave = true }
                        .buttonStyle(TextButtonStyle()).disabled(family.busy != nil).accessibilityIdentifier("family.leave")
                }
                if FamilyRules.canDissolve(current) {
                    Button(family.busy == "dissolve" ? "Deleting…" : "Delete group", role: .destructive) { confirmDissolve = true }
                        .buttonStyle(TextButtonStyle()).disabled(family.busy != nil).accessibilityIdentifier("family.dissolve")
                    Text(FamilyText.deleteHint).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
            }.padding(.top, AppSpace.s5)
        }
    }

    /// Why a tap that would change the space did nothing (a Rewind is recording).

    private func memberRow(_ member: FamilyMember, in current: Family) -> some View {
        HStack(spacing: AppSpace.s3) {
            PersonAvatar(name: member.title, imageURL: member.person?.imageUrl, size: 36, pending: member.isPending)
            VStack(alignment: .leading, spacing: 2) {
                Text(member.person?.isSelf == true ? "\(member.title) (you)" : member.title).font(AppFont.ui).foregroundStyle(InstantStyle.ink).lineLimit(1)
                Text(memberDetail(member)).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1)
            }.frame(maxWidth: .infinity, alignment: .leading)
            if member.isPending, FamilyRules.canInvite(current) {
                Menu {
                    Button("New code") { Task { await family.newCode(for: member, using: model) } }
                    Button("Cancel invite", role: .destructive) { removing = member }
                } label: { Text("Options").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).frame(minHeight: 44).contentShape(Rectangle()) }
                    .disabled(family.busy != nil).accessibilityLabel("Options for this invite")
                    .accessibilityIdentifier("family.member.options")
            } else if FamilyRules.canRemove(member, in: current) {
                // A word, not ✕: beside a person ✕ reads as "close".
                Button(member.isPending ? "Cancel invite" : "Remove") { removing = member }
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).frame(minHeight: 44).contentShape(Rectangle())
                    .buttonStyle(PressStyle()).disabled(family.busy != nil)
                    .accessibilityLabel(member.isPending ? "Cancel invite to \(member.title)" : "Remove \(member.title)")
                    .accessibilityIdentifier("family.member.remove")
            }
        }.padding(.vertical, AppSpace.s2).accessibilityElement(children: .contain).accessibilityIdentifier("family.member")
    }

    private func memberDetail(_ member: FamilyMember) -> String {
        if member.isPending, let expires = ServerDate.parse(member.expiresAt ?? "") {
            return FamilyText.expires(expires.formatted(date: .abbreviated, time: .omitted))
        }
        return FamilyText.roleLabel(member)
    }

    /// Inviting, the first thing on the page for the Family owner: one button, then the one-time code to pass on.
    /// No email and no name: whoever gets the code joins with it.
    private var inviteSection: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            if let shown = family.shownCode { InviteCodeCard(code: shown.code, from: model.displayName, family: family.family?.name ?? FamilyText.family) }
            Button(family.busy == "invite" ? "Making a code…" : family.shownCode == nil ? "Invite someone" : "Invite another person") {
                Task { await family.invite(using: model) }
            }
                .buttonStyle(PrimaryButtonStyle())
                .disabled(family.busy != nil || FamilyRules.seatsLeft(family.members) == 0)
                .accessibilityIdentifier("family.invite.send")
            Text(FamilyRules.seatsLeft(family.members) == 0 ? "A group can have up to 10 members and invites." : FamilyText.inviteHint)
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
        }
    }

    /// Someone in no Family who got a code (in a message, from the person who invited them) enters it here.
    private var codeEntry: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            SectionEyebrow(text: "Have an invite code?")
            Button("Enter an invite code") { joining = FamilyJoinFlow() }
                .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("family.join.code")
        }
    }

    @State private var joining: FamilyJoinFlow?


    private var invitesSection: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            SectionEyebrow(text: "Invites")
            ForEach(family.invites) { invite in
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    HStack(spacing: AppSpace.s3) {
                        PersonAvatar(name: invite.from.name, imageURL: invite.from.imageUrl, size: 36)
                        Text(FamilyText.invitedBy(invite)).font(AppFont.ui).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                    }
                    if !family.mayJoin {
                        Text("Leave your current group before you join another.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                    HStack(spacing: AppSpace.s3) {
                        Button("Decline") { Task { await family.decline(invite, using: model) } }
                            .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("family.invite.decline")
                        Button(family.busy == invite.id ? "Joining…" : "Accept") { Task { await family.accept(invite, using: model) } }
                            .buttonStyle(PrimaryButtonStyle()).disabled(!family.mayJoin).accessibilityIdentifier("family.invite.accept")
                    }.disabled(family.busy != nil)
                }.padding(AppSpace.s3).paperSurface(cornerRadius: AppRadii.lg).accessibilityElement(children: .contain)
                    .accessibilityIdentifier("family.invite")
            }
            if family.family == nil { actionError }
        }
    }

    private func switchOffer(_ offered: OwnerContext) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text(FamilyText.joinedOffer(offered.name))
                .font(AppFont.body).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
            HStack(spacing: AppSpace.s3) {
                Button("Not now") { family.offeredSwitch = nil }.buttonStyle(SecondaryButtonStyle())
                Button(FamilyText.open(offered.name)) {
                    family.switchToOffered(using: model)
                }.buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("family.offer.switch")
            }
        }.padding(AppSpace.s3).paperSurface(cornerRadius: AppRadii.lg).accessibilityElement(children: .contain).accessibilityIdentifier("family.offer")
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
                        catch { strandedNotice = "Couldn't delete them. They're still on this iPhone." }
                    }
                }
                Button("Cancel", role: .cancel) {}
            } message: { Text(FamilyText.deleteStrandedWarning) }
    }


    private func nameField(prompt: String) -> some View {
        TextField(text: $name, prompt: Text(prompt).foregroundStyle(InstantStyle.tertiary)) { Text("Group name") }
            .focused($focused, equals: .name).submitLabel(.done)
            .font(AppFont.ui).padding(.horizontal, AppSpace.s3).frame(minHeight: 44).fieldSurface(focused: focused == .name)
            .accessibilityIdentifier("family.name.field")
    }

    @ViewBuilder private var actionError: some View {
        if let error = family.actionError {
            Text(error).font(AppFont.meta).foregroundStyle(InstantStyle.accent).fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("family.action.error")
        }
    }
}

/// The code of a new invite, with Share (any app: Messages, WeChat, email) and Copy. It is shown once.
struct InviteCodeCard: View {
    let code: InviteCode
    /// The Family owner's name, for the message.
    let from: String
    let family: String
    @State private var copied = false

    var body: some View {
        let expires = ServerDate.parse(code.expiresAt).map { $0.formatted(date: .abbreviated, time: .omitted) }
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text("Send this code to the person you invite").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            Text(code.value).font(AppFont.h1.monospaced()).foregroundStyle(InstantStyle.ink).textSelection(.enabled)
                .accessibilityIdentifier("family.invite.code")
            HStack(spacing: AppSpace.s3) {
                ShareLink(item: FamilyText.inviteMessage(from: from, family: family, code: code.value, expires: expires)) { ImpoLabel("Share invite", icon: "share") }
                    .buttonStyle(PrimaryButtonStyle()).accessibilityIdentifier("family.invite.share")
                Button(copied ? "Copied" : "Copy code") { UIPasteboard.general.string = code.value; copied = true; Haptics.tap() }
                    .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("family.invite.copy")
            }
            Text([expires.map { "Works once, until \($0)." }, FamilyText.codeShownOnce].compactMap { $0 }.joined(separator: " "))
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
        }.padding(AppSpace.s3).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
            .accessibilityElement(children: .contain).accessibilityIdentifier("family.invite.codeCard")
            .onChange(of: code) { _, _ in copied = false }
    }
}

/// A page whose content follows the open space says, in a Family, who shares it. It shows nothing in Personal.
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

/// A person's picture, or their initials on a neutral circle. A picture this device kept (`FaceImages`) draws at once;
/// one it has not kept yet shows the initials until it arrives, then replaces them in place.
struct PersonAvatar: View {
    let name: String
    let imageURL: String?
    var size: CGFloat = 28
    var pending = false
    /// The picture read for `imageURL`; a picture read for another address is never drawn.
    @State private var loaded: (address: String, image: UIImage)?

    private var picture: UIImage? {
        guard !pending, let imageURL else { return nil }
        if let loaded, loaded.address == imageURL { return loaded.image }
        return FaceImages.shared.cached(imageURL)
    }

    var body: some View {
        ZStack {
            Circle().fill(InstantStyle.secondary)
            if pending { ImpoIcon("mail", size: size * 0.45).foregroundStyle(InstantStyle.icon) }
            else if let picture { Image(uiImage: picture).resizable().scaledToFill().clipShape(Circle()) }
            else { Text(PersonInitials.of(name)).font(.system(size: size * 0.4, weight: .medium)).foregroundStyle(InstantStyle.ink) }
        }
        .frame(width: size, height: size).accessibilityHidden(true)
        .task(id: pending ? nil : imageURL) {
            guard !pending, let address = imageURL, loaded?.address != address else { return }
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
    @ViewBuilder let below: Below

    var body: some View {
        HStack(alignment: .top, spacing: 8) {
            AuthorPicture(author: author)
            VStack(alignment: .leading, spacing: 4) {
                Text(author.name).font(AppFont.scaled(12, relativeTo: .caption)).foregroundStyle(InstantStyle.muted)
                    .lineLimit(1).truncationMode(.tail)
                    .accessibilityLabel("From \(author.name)").accessibilityIdentifier("\(identifier).author")
                VStack(alignment: .leading, spacing: spacing) {
                    if !text.isEmpty { MessageBubble(text: text, side: .others).accessibilityIdentifier("\(identifier).user") }
                    below
                }
            }
        }
        .padding(.trailing, 40).frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// The 36 pt picture beside someone else's message: a member's picture or initials, a gadget's icon, on the neutral
/// circle. Decorative: hidden from accessibility, and a tap does nothing.
private struct AuthorPicture: View {
    let author: MessageAuthor
    static let size: CGFloat = 36
    var body: some View {
        if author.isGadget {
            ImpoIcon("waypoints", size: Self.size * 0.45).foregroundStyle(InstantStyle.icon)
                .frame(width: Self.size, height: Self.size).background(InstantStyle.secondary, in: Circle())
                .accessibilityHidden(true)
        } else {
            PersonAvatar(name: author.name, imageURL: author.imageUrl, size: Self.size)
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
