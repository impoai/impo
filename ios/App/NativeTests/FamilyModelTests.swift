import Foundation
import InstantClient
import XCTest
@testable import Instant

/// contracts/family.md as the app carries it out: the gate, the active context in every scope and request,
/// the fall back to Personal, and the Family actions.
@MainActor final class FamilyModelTests: XCTestCase {
    private let familyID = "7d0c2a8e-4a51-4d0e-9a55-0d7c7f1b2a10"

    private func withApp(gate: Bool = true, _ body: (AppModel, UserDefaults) async throws -> Void) async throws {
        let suite = "FamilyModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [FamilyServerProtocol.self]
        let session = URLSession(configuration: config)
        FamilyServerProtocol.reset(familyID: familyID); FamilyServerProtocol.gate = gate
        let app = AppModel(defaults: defaults, session: session)
        addTeardownBlock {
            await app.drain()
            session.invalidateAndCancel()
        }
        app.useLiveBackend = true; app.backendURL = "http://127.0.0.1:39251"
        app.applyProfile(AccountProfile(onboarded: true, family: gate))
        try await body(app, defaults)
    }

    func testDrainStopsQueuedContextRestorationBeforeSessionTeardown() async throws {
        try await withApp { app, _ in
            app.switchContext(to: familyID)
            await app.drain()
            XCTAssertFalse(app.deviceConnectionStarted)
        }
    }

    func testGroupPermissionsSeparateAgentEditsFromAuthoredItems() throws {
        let mine = FamilyAuthor(userId: "me", name: "Ada", isSelf: true)
        let other = FamilyAuthor(userId: "bob", name: "Bob")
        let owner = GroupPermissions(inGroup: true, role: "owner")
        let member = GroupPermissions(inGroup: true, role: "member")
        let unknown = GroupPermissions(inGroup: true, role: nil)
        let personal = GroupPermissions(inGroup: false, role: nil)

        XCTAssertTrue(owner.editsAgent)
        XCTAssertTrue(owner.managesItem(other))
        XCTAssertTrue(owner.managesItem(nil))
        XCTAssertFalse(owner.editsOwnItem(other), "Ownership does not reveal another member's password")
        XCTAssertFalse(member.editsAgent)
        XCTAssertTrue(member.managesItem(mine))
        XCTAssertFalse(member.managesItem(other))
        XCTAssertFalse(member.managesItem(nil))
        XCTAssertFalse(unknown.editsAgent)
        XCTAssertTrue(personal.editsAgent)
        XCTAssertTrue(personal.editsOwnItem(nil))
        let missingSelf = try JSONDecoder().decode(FamilyAuthor.self, from: Data(#"{"userId":"bob","name":"Bob"}"#.utf8))
        XCTAssertFalse(member.editsOwnItem(missingSelf))
    }

    func testTransferAndLeaveSendsBothCommandsToTheOwnedGroupInOrder() async throws {
        try await withApp { app, _ in
            app.switchContext(to: familyID)
            await app.family.refresh(using: app)
            let target = try XCTUnwrap(app.family.members.first { $0.id == "m-bob" })
            XCTAssertTrue(FamilyRules.canTransfer(to: target, in: app.family.family))
            XCTAssertFalse(app.family.pendingInvites.contains { FamilyRules.canTransfer(to: $0, in: app.family.family) })
            let result = await app.family.transfer(to: target, leaving: true, using: app)
            XCTAssertTrue(result)
            XCTAssertNil(app.activeOwnerID)
            XCTAssertEqual(FamilyServerProtocol.routed.filter { $0.hasPrefix("POST /api/v1/family/") },
                           ["POST /api/v1/family/transfer \(familyID)", "POST /api/v1/family/leave \(familyID)"])
            XCTAssertTrue(FamilyServerProtocol.seen.contains(#"POST /api/v1/family/transfer {"memberId":"m-bob"}"#))
        }
    }

    func testTransferLimitKeepsTheOwnerInTheGroup() async throws {
        try await withApp { app, _ in
            app.switchContext(to: familyID)
            await app.family.refresh(using: app)
            let target = try XCTUnwrap(app.family.members.first { $0.id == "m-bob" })
            FamilyServerProtocol.refuseTransfer = true
            let result = await app.family.transfer(to: target, leaving: true, using: app)
            XCTAssertFalse(result)
            XCTAssertEqual(app.activeOwnerID, familyID)
            XCTAssertNotNil(app.family.actionError)
            XCTAssertFalse(FamilyServerProtocol.routed.contains("POST /api/v1/family/leave \(familyID)"))
        }
    }

    func testDeletionRecoverySelectsTheOwnedGroupEvenWhileViewingAnotherGroup() async throws {
        try await withApp { app, _ in
            FamilyServerProtocol.admin = true
            app.switchContext(to: FamilyServerProtocol.otherID)
            await app.family.refresh(using: app)
            XCTAssertEqual(app.ownedGroupID, familyID)
        }
    }

    func testMemberFailureKeepsGroupInfoAndRetryLoadsItsRoster() async throws {
        try await withApp { app, _ in
            FamilyServerProtocol.refuseMembers = true
            app.switchContext(to: familyID)
            await app.family.refresh(using: app)
            XCTAssertEqual(app.family.openFamily(familyID)?.name, "The Smiths")
            XCTAssertNil(app.family.loadError)
            XCTAssertNotNil(app.family.memberError)
            XCTAssertFalse(app.family.membersLoaded)
            XCTAssertTrue(app.family.members.isEmpty)

            FamilyServerProtocol.refuseMembers = false
            await app.family.refreshGroup(using: app)
            XCTAssertNil(app.family.memberError)
            XCTAssertTrue(app.family.membersLoaded)
            XCTAssertEqual(app.family.members.map(\.id), ["m-ada", "m-bob"])

            FamilyServerProtocol.refuseMembers = true
            await app.family.refreshGroup(using: app)
            XCTAssertNotNil(app.family.memberError)
            XCTAssertEqual(app.family.members.map(\.id), ["m-ada", "m-bob"])
        }
    }

    func testPersonalSkipsAutomaticRosterAndOnlyOneAccountProfileIsReadAcrossSwitches() async throws {
        try await withApp { app, _ in
            FamilyServerProtocol.seen.removeAll()
            let restored = await app.refreshAccountProfile()
            XCTAssertTrue(restored)
            await app.region.settle()
            await app.family.refreshGroup(using: app, automatic: true)
            XCTAssertFalse(FamilyServerProtocol.seen.contains("GET /api/v1/family"))
            XCTAssertFalse(FamilyServerProtocol.seen.contains("GET /api/v1/family/members"))

            app.switchContext(to: familyID)
            let kept = await app.refreshAccountProfile(ifKept: true)
            XCTAssertTrue(kept)
            await app.family.refreshGroup(using: app, automatic: true)
            await app.family.refreshGroup(using: app, automatic: true)
            app.switchContext(to: nil)
            await app.family.refreshGroup(using: app, automatic: true)
            await app.drain()
            XCTAssertEqual(FamilyServerProtocol.seen.filter { $0 == "GET /api/v1/profile" }.count, 1)
            XCTAssertEqual(FamilyServerProtocol.routed.filter { $0 == "GET /api/v1/family/members \(familyID)" }.count, 1)
            XCTAssertEqual(FamilyServerProtocol.seen.filter { $0 == "GET /api/v1/family/members" }.count, 1)
        }
    }

    func testPersonalKeepsTheAccountScopeAndAFamilyAddsItsOwner() async throws {
        try await withApp { app, defaults in
            let personal = try XCTUnwrap(app.listeningScope)
            XCTAssertEqual(personal, app.accountScope, "Personal keeps every earlier cache key")
            XCTAssertNil(app.liveClient()?.ownerID)

            app.switchContext(to: familyID.uppercased())
            XCTAssertEqual(app.activeOwnerID, familyID)
            XCTAssertEqual(app.listeningScope, personal + "|owner:" + familyID)
            XCTAssertEqual(app.accountScope, personal, "Identity (push, Watch, deletion) stays on the person")
            XCTAssertEqual(app.liveClient()?.ownerID, familyID)
            XCTAssertEqual(app.listeningClient()?.ownerID, familyID)
            XCTAssertNil(app.accountClient()?.ownerID)
            XCTAssertEqual(defaults.string(forKey: AppModel.activeOwnerKey), familyID, "Restored at the next launch")

            app.switchContext(to: nil)
            XCTAssertEqual(app.listeningScope, personal)
            XCTAssertNil(defaults.string(forKey: AppModel.activeOwnerKey))
        }
    }

    func testSoloOwnerWorkAccessFollowsMembershipRefreshes() async throws {
        try await withApp { app, _ in
            FamilyServerProtocol.admin = true
            FamilyServerProtocol.hasSecondMember = false
            FamilyServerProtocol.hasPendingMembers = false
            XCTAssertEqual(app.groupWorkAccess, .available)
            app.switchContext(to: familyID)
            XCTAssertEqual(app.groupWorkAccess, .available, "Typing is available before the Group read")
            XCTAssertEqual(app.shareSpaces.first?.key, ShareSpaceRules.personal)
            await app.family.refresh(using: app)
            XCTAssertEqual(app.groupWorkAccess, .inviteRequired)

            FamilyServerProtocol.hasPendingMembers = true
            await app.family.refresh(using: app)
            XCTAssertFalse(app.family.pendingInvites.isEmpty)
            XCTAssertEqual(app.groupWorkAccess, .inviteRequired)

            app.switchContext(to: FamilyServerProtocol.otherID)
            await app.family.refresh(using: app)
            XCTAssertNotNil(app.family.openFamily(FamilyServerProtocol.otherID))
            XCTAssertNil(app.family.openFamily(familyID))
            XCTAssertEqual(app.groupWorkAccess(for: familyID), .inviteRequired, "A listed Group uses its kept member count")
            app.switchContext(to: familyID)
            XCTAssertEqual(app.groupWorkAccess, .inviteRequired, "A known solo Group stays locked while the roster refreshes")

            FamilyServerProtocol.hasSecondMember = true
            await app.family.refresh(using: app)
            XCTAssertEqual(app.groupWorkAccess, .available)

            FamilyServerProtocol.hasSecondMember = false
            await app.family.refresh(using: app)
            XCTAssertEqual(app.groupWorkAccess, .inviteRequired)
            XCTAssertFalse(app.send("Someone must join first"))

            app.switchContext(to: nil)
            XCTAssertEqual(app.groupWorkAccess, .available)
        }
    }

    func testOnlyKnownSoloOwnersNeedAnInvite() {
        XCTAssertEqual(GroupWorkAccess(role: "member", activeCount: nil), .available)
        XCTAssertEqual(GroupWorkAccess(role: "member", activeCount: 1), .available)
        XCTAssertEqual(GroupWorkAccess(role: nil, activeCount: nil), .available)
        XCTAssertEqual(GroupWorkAccess(role: nil, activeCount: 1), .available)
        XCTAssertEqual(GroupWorkAccess(role: "owner", activeCount: nil), .available)
        XCTAssertEqual(GroupWorkAccess(role: "owner", activeCount: 1), .inviteRequired)
        XCTAssertEqual(GroupWorkAccess(role: "owner", activeCount: 2), .available)
    }

    func testSharePickerFollowsGroupListActivityOrderWithTheOpenSpaceMarked() async throws {
        let otherID = FamilyServerProtocol.otherID
        try await withApp { app, _ in
            FamilyServerProtocol.admin = true
            FamilyServerProtocol.contextActivity = [familyID: "2026-12-05T07:00:00Z", otherID: "2026-12-05T08:00:00Z"]
            await app.family.refresh(using: app)
            app.switchContext(to: familyID)

            let pickerSpaces = app.shareSpaces
            let groupRows = GroupListRules.rows(app.shareSpaces, invitations: true)
            XCTAssertEqual(pickerSpaces.map(\.key), [ShareSpaceRules.personal, otherID, familyID])
            XCTAssertEqual(groupRows.compactMap(\.space), pickerSpaces)
            XCTAssertEqual(pickerSpaces.filter(\.active).map(\.key), [familyID])
        }
    }

    func testSwitchKeepsImpoAndDropsTheVisibleChat() async throws {
        try await withApp { app, _ in
            let agentName = String(localized: "Impo")
            app.applyProfile(AccountProfile(onboarded: true, assistantName: "Robin", avatarIndex: 2, family: true))
            app.messages = [ChatMessage(role: "user", text: "Personal note")]
            app.switchContext(to: familyID)
            XCTAssertTrue(app.messages.isEmpty, "Another owner's chat never shows in this context")
            XCTAssertEqual(app.assistantName, agentName)
            app.applyProfile(AccountProfile(onboarded: true, assistantName: "Hearth", avatarIndex: 4, family: true))
            XCTAssertEqual(app.groupAgentName, agentName)
            app.switchContext(to: nil)
            XCTAssertEqual(app.assistantName, agentName)
            XCTAssertEqual(app.switchLook, SwitchLook(picture: .agent, name: agentName), "Personal's own agent at once")
            app.switchContext(to: familyID)
            XCTAssertEqual(app.assistantName, agentName)
        }
    }

    // MARK: The switch's look (contracts/family-everyday.md)

    /// Family -> Personal -> Family: each space draws its own look the moment it opens, from this device.
    func testEachSwitchDrawsTheOpenSpacesOwnLookAtOnce() async throws {
        try await withApp { app, _ in
            app.applyProfile(AccountProfile(onboarded: true, assistantName: "Robin", avatarIndex: 2, family: true))
            await app.family.refresh(using: app)
            let faces = SwitchLook(picture: .faces([LookPerson(name: "Ada", isSelf: true), LookPerson(name: "Bob")]), name: "The Smiths", people: 2)
            app.switchContext(to: familyID)
            XCTAssertEqual(app.switchLook, faces, "The reader first, no stand-in icon")
            app.switchContext(to: nil)
            XCTAssertEqual(app.switchLook, SwitchLook(picture: .agent, name: String(localized: "Impo")), "Never the Family's look or the default agent")
            app.switchContext(to: familyID)
            XCTAssertEqual(app.switchLook, faces)
            XCTAssertEqual(app.activeFamilyName, "The Smiths")
        }
    }

    /// Today, conversations, Gadgets and Memories hold the new owner's data or nothing in the same change as the switch.
    func testASwitchEmptiesTheOwnersListsInTheSameChange() async throws {
        try await withApp { app, _ in
            let tasks = ConversationsModel(), gadgets = GadgetsModel(), today = TodayModel(), memories = MemoriesModel()
            app.followOwner(tasks: tasks, gadgets: gadgets, today: today, memories: memories)
            let personal = app.listeningScope
            tasks.configure(scope: personal); today.configure(scope: personal, client: nil); memories.configure(scope: personal, client: nil)
            tasks.tasks = [ConversationItem(id: "t1", title: "Personal goal", status: "completed", createdAt: Date())]
            today.briefs = TodayPreview.briefs
            memories.summary = try JSONDecoder().decode(MemorySummary.self, from: Data(#"{"total":1,"categories":{"people":1}}"#.utf8))
            app.readState.configure(scope: personal, account: app.accountScope, owner: nil, client: nil)

            app.switchContext(to: familyID)
            // No await between: this is what the first frame after the switch draws.
            XCTAssertTrue(tasks.tasks.isEmpty, "Not one frame of Personal's conversations")
            XCTAssertTrue(today.briefs.isEmpty)
            XCTAssertNil(memories.summary)
            XCTAssertNil(app.readState.state)
            today.briefs = TodayPreview.briefs
            app.switchContext(to: nil)
            XCTAssertTrue(today.briefs.isEmpty, "Nor the Family's on the way back")
        }
    }

    func testASwitchEndsOnlyThePreviousGroupsVoiceMessage() async throws {
        try await withApp { app, _ in
            let player = VoiceNotePlayer.shared, heard = UserDefaults.standard.stringArray(forKey: "voice.heard")
            let file = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            try VoiceTape.wav(Array(repeating: 900, count: 80_000)).write(to: file)
            defer {
                player.stop()
                try? FileManager.default.removeItem(at: file)
                UserDefaults.standard.set(heard, forKey: "voice.heard")
            }
            func message(_ id: String) -> ChatMessage {
                var row = ChatMessage(id: id, role: "user", text: "words")
                row.voiceNote = VoiceNote(fileId: "upload_" + UUID().uuidString, durationMs: 5000, sizeBytes: 10)
                row.author = MessageAuthor(name: "Ada", isSelf: false, kind: "member")
                row.localVoice = file
                return row
            }
            let late = message("late"), started = message("started"), next = message("next")
            app.switchContext(to: familyID)
            let group = try XCTUnwrap(app.listeningScope)
            player.toggle(late, model: app, keepRecordingSession: true)
            app.switchContext(to: nil)
            for _ in 0..<500 where player.loading != nil { try await Task.sleep(for: .milliseconds(10)) }
            XCTAssertNil(player.loading)
            XCTAssertNil(player.playing, "A recording that arrives after the switch does not play")
            XCTAssertNil(player.failed)
            XCTAssertFalse(player.isHeard(late))

            app.followOwner(tasks: ConversationsModel(), gadgets: GadgetsModel(), today: TodayModel(), memories: MemoriesModel())
            app.switchContext(to: familyID)
            player.toggle(started, model: app, keepRecordingSession: true)
            for _ in 0..<500 where player.loading != nil { try await Task.sleep(for: .milliseconds(10)) }
            XCTAssertEqual(player.playing, started.id)
            XCTAssertTrue(player.isHeard(started))
            player.follow(group)
            XCTAssertEqual(player.playing, started.id, "The same Group again does not end it")
            app.switchContext(to: nil)
            XCTAssertNil(player.playing)

            player.toggle(next, model: app, keepRecordingSession: true)
            player.follow(app.listeningScope)
            XCTAssertEqual(player.loading, next.id)
            player.follow(nil)
            XCTAssertNil(player.loading, "Signing out ends it")
        }
    }

    /// Main Chat after a switch: the space's stored conversation in the same step; with nothing stored, the loading
    /// state, never the opening for a moment.
    func testMainChatShowsTheSpacesStoredConversationInTheSameStepAsTheSwitch() async throws {
        try await withApp { app, _ in
            let personal = ConversationStore(scope: try XCTUnwrap(app.conversationScope))
            personal.reset(); defer { personal.reset() }
            app.switchContext(to: familyID)
            let family = ConversationStore(scope: try XCTUnwrap(app.conversationScope))
            family.reset(); defer { family.reset() }
            let stored = try JSONSerialization.data(withJSONObject: ["conversationId": "family-main", "activeSubmissions": [],
                "hasMore": false, "nextAfterSequence": 1, "messages": [["id": "m1", "role": "assistant", "sequence": 1,
                "text": "Saturday: football at ten.", "status": "completed", "createdAt": "2026-11-17T09:00:00Z", "parts": []]]])
            family.store(try JSONDecoder().decode(ConversationPage.self, from: stored))

            app.switchContext(to: nil)
            // No await between: this is what the first frame after each switch draws.
            XCTAssertTrue(app.messages.isEmpty)
            XCTAssertEqual(app.mainChatState, .loading, "Nothing stored here: the loading state, never the opening")
            app.switchContext(to: familyID)
            XCTAssertEqual(app.messages.map(\.text), ["Saturday: football at ten."], "The Family's stored chat, at once")
            XCTAssertEqual(app.mainChatState, .catchingUp)

            app.switchContext(to: nil)
            family.reset()
            family.reachedStart = true
            app.switchContext(to: familyID)
            XCTAssertEqual(app.mainChatState, .opening, "The Group's kept empty history shows during refresh")
        }
    }

    func testAFamilyMentionListHoldsOnlyTheFamilysGadgets() throws {
        let odie = try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p-1","nodeId":"","name":"odie","online":true}"#.utf8))
        let family = ComposerMention.choices(agent: "impo", gadgets: [odie], family: true, query: "")
        XCTAssertEqual(family.map(\.detail), ["Agent", "Group gadget"])
        XCTAssertEqual(family.compactMap(\.target?.scope), ["family"])
        let personal = ComposerMention.choices(agent: nil, gadgets: [odie], family: false, query: "OD")
        XCTAssertEqual(personal.map(\.detail), ["Your gadget"])
        XCTAssertEqual(personal.compactMap(\.target?.scope), ["personal"])
        XCTAssertEqual(ComposerMention.choices(agent: "Max", gadgets: [odie], family: true, query: "en").map(\.name), ["Max"])
        XCTAssertEqual(ComposerMention.choices(agent: "Max", gadgets: [odie], family: true, query: "imp").map(\.name), ["Max"])
        XCTAssertEqual(ComposerMention.choices(agent: "Max", gadgets: [odie], family: true, query: "x").map(\.name), ["Max"])
    }

    func testMainChatStateTable() {
        func state(live: Bool = true, scope: Bool = true, messages: Bool = false, older: Bool = false, loading: Bool = false,
                   readEmpty: Bool = false, offline: Bool = false) -> MainChatState {
            MainChatState.of(live: live, scopeKnown: scope, hasMessages: messages, hasOlder: older,
                             loadingHistory: loading, readEmpty: readEmpty, offline: offline)
        }
        XCTAssertEqual(state(loading: true, readEmpty: true), .opening, "A chat read empty keeps the opening while it is read again")
        XCTAssertEqual(state(messages: true, loading: true), .catchingUp)
        XCTAssertEqual(state(messages: true, loading: true, offline: true), .notConnected)
        XCTAssertEqual(state(messages: true, offline: true), .notConnected)
        XCTAssertEqual(state(messages: true), .chat)
        XCTAssertEqual(state(loading: true), .loading)
        XCTAssertEqual(state(scope: false), .connecting)
        XCTAssertEqual(state(), .opening, "A read conversation that is empty")
        XCTAssertEqual(state(older: true), .chat)
        XCTAssertEqual(state(live: false, scope: false), .opening, "The offline Demo")
    }

    /// The notice when the open Family goes says only what is true for that person.
    func testTheLostFamilyNoticeMatchesTheGroupListAndKeepsWaitingWork() throws {
        let notice = AppModel.lostFamilyNotice
        let queued = try XCTUnwrap(notice(false, true))
        XCTAssertTrue(queued.contains("from Groups"))
        XCTAssertEqual(notice(true, false), FamilyText.unavailableWithoutPersonal)
        XCTAssertEqual(notice(true, true), FamilyText.unavailableWithoutPersonal + " " + queued)
        XCTAssertNil(notice(false, false), "Leaving with nothing waiting needs no notice")
    }

    /// Someone with only a Family reopens it at a cold start; when the gate turns out closed, setup shows with the notice.
    func testAColdStartInAKeptFamilyWhoseGateClosedShowsSetupWithTheNotice() async throws {
        try await withApp { app, defaults in
            app.applyProfile(AccountProfile(onboarded: false, family: true))
            await app.family.refresh(using: app)
            app.switchContext(to: familyID)
            app.persistProfile()

            let next = AppModel(defaults: defaults)
            addTeardownBlock { await next.drain() }
            XCTAssertTrue(next.opensKeptFamily, "Opens at once, before the profile answers")
            XCTAssertTrue(next.familyShown)
            XCTAssertNil(next.familyNotice)

            next.applyProfile(AccountProfile(onboarded: false, family: false))
            XCTAssertNil(next.activeOwnerID)
            XCTAssertFalse(next.familyShown, "No Family: setup shows (needsSetup without Family)")
            XCTAssertFalse(next.familyOnly)
            XCTAssertEqual(next.familyNotice, FamilyText.unavailableWithoutPersonal, "Unavailable, and not \"back in Personal\": they have none")
            XCTAssertFalse(next.opensKeptFamily, "And the next cold start waits for the profile again")
        }
    }

    /// A cold start in a Family draws the Family's kept look and the switch before any network answer.
    func testAColdStartReopensTheLastSpaceWithItsKeptLookBeforeAnyAnswer() async throws {
        try await withApp { app, defaults in
            let personalLook = SwitchLook(picture: .agent, name: String(localized: "Impo"))
            let groupLook = SwitchLook(picture: .faces([LookPerson(name: "Ada", isSelf: true), LookPerson(name: "Bob")]), name: "The Smiths", people: 2)
            app.applyProfile(AccountProfile(onboarded: true, assistantName: "Robin", avatarIndex: 2, family: true))
            await app.family.refresh(using: app)
            app.switchContext(to: familyID)
            app.persistProfile()
            FamilyServerProtocol.seen = []

            let next = AppModel(defaults: defaults)
            addTeardownBlock { await next.drain() }
            XCTAssertEqual(next.activeOwnerID, familyID)
            XCTAssertFalse(next.familyEnabled, "The gate is this launch's, still unknown")
            XCTAssertTrue(next.ownerSwitchShown, "The switch shows as at the last launch")
            XCTAssertEqual(next.switchLook, groupLook)
            XCTAssertEqual(next.activeFamilyName, "The Smiths", "The sidebar and the pages name it at once")
            XCTAssertEqual(next.groupMembers(familyID).map(\.name), ["Ada", "Bob"])
            XCTAssertEqual(next.groupForInvite(familyID)?.role, "owner")
            XCTAssertEqual(next.groupForInvite(familyID)?.members, 2)
            XCTAssertTrue(next.familyMapAvailable, "The Family's dock")
            XCTAssertTrue(FamilyServerProtocol.seen.isEmpty, "Nothing was read")
            XCTAssertTrue(next.familyShown, "Its entry points show; no \"Join a Family\" in a reopened Family")
            XCTAssertFalse(SettingsText.showsJoin(live: true, familyEnabled: next.familyShown))

            next.switchContext(to: nil)
            XCTAssertEqual(next.switchLook, personalLook, "Personal's kept agent, before its profile answers")
            let personal = AppModel(defaults: defaults)
            addTeardownBlock { await personal.drain() }
            XCTAssertNil(personal.activeOwnerID)
            XCTAssertTrue(personal.ownerSwitchShown, "Personal keeps the switch it had")
            XCTAssertEqual(personal.switchLook, personalLook)
        }
    }

    /// This launch's profile can only take a reopened Family away: Personal with the notice, and no switch.
    func testAColdStartFallsBackToPersonalWhenTheGateClosed() async throws {
        try await withApp { app, defaults in
            await app.family.refresh(using: app)
            app.switchContext(to: familyID)
            app.persistProfile()
            let next = AppModel(defaults: defaults)
            addTeardownBlock { await next.drain() }
            XCTAssertTrue(next.ownerSwitchShown)
            next.applyProfile(AccountProfile(onboarded: true, family: false))
            XCTAssertNil(next.activeOwnerID)
            XCTAssertEqual(next.familyNotice, FamilyText.unavailableWithoutPersonal)
            XCTAssertFalse(next.ownerSwitchShown)
            XCTAssertFalse(next.familyShown)
            XCTAssertEqual(next.accountSpaces?.switchShown, false)
            XCTAssertNil(next.accountSpaces?.looks[familyID], "No Family look is kept outside the gate")
            let after = AppModel(defaults: defaults)
            addTeardownBlock { await after.drain() }
            XCTAssertFalse(after.ownerSwitchShown, "and the next launch shows no switch")
        }
    }

    /// Between two Families the switch never draws the Family read before the switch.
    func testBetweenTwoFamiliesTheSwitchNeverDrawsThePreviousFamily() async throws {
        let otherID = FamilyServerProtocol.otherID
        try await withApp { app, _ in
            let viewer = LookPerson(name: "Ada", isSelf: true)
            let smiths = SwitchLook(picture: .faces([viewer, LookPerson(name: "Bob")]), name: "The Smiths", people: 2)
            let grandmas = SwitchLook(picture: .faces([viewer, LookPerson(name: "Mei")]), name: "Grandma's", people: 2)
            FamilyServerProtocol.admin = true
            await app.family.refresh(using: app)
            app.switchContext(to: familyID)
            XCTAssertEqual(app.switchLook, smiths)

            app.switchContext(to: otherID)
            XCTAssertEqual(app.family.family?.id, familyID, "The Smiths are still the Family read last")
            XCTAssertEqual(app.switchLook, SwitchLook(picture: .none, name: "Grandma's"), "Its name, an empty slot: never the Smiths' faces")
            XCTAssertFalse(app.family.readIsOpen(app.activeOwnerID), "The Family page waits for Grandma's")
            XCTAssertNil(app.family.openFamily(app.activeOwnerID))
            await app.family.refresh(using: app)
            XCTAssertEqual(app.switchLook, grandmas)
            XCTAssertTrue(app.family.readIsOpen(app.activeOwnerID))

            app.switchContext(to: familyID)
            XCTAssertEqual(app.family.family?.id, otherID)
            XCTAssertEqual(app.switchLook, smiths, "The Smiths' own kept look while Grandma's is the Family read last")
            XCTAssertEqual(app.familyPeopleCount(otherID), 2, "The menu counts each Family's own people")
        }
    }

    func testSigningOutDropsEveryKeptLook() async throws {
        try await withApp { app, defaults in
            await app.family.refresh(using: app)
            XCTAssertNotNil(app.accountSpaces)
            XCTAssertNotNil(defaults.data(forKey: AppModel.keptSpacesKey))
            app.resetDemo()
            XCTAssertNil(app.keptSpaces)
            XCTAssertNil(defaults.data(forKey: AppModel.keptSpacesKey))
        }
    }

    func testOutsideTheGateThereIsNoFamilyContext() async throws {
        try await withApp { app, _ in
            app.switchContext(to: familyID)
            FamilyServerProtocol.gate = false
            app.applyProfile(AccountProfile(onboarded: true, family: false))
            XCTAssertFalse(app.familyEnabled)
            XCTAssertNil(app.activeOwnerID)
            await app.family.refresh(using: app)
            XCTAssertFalse(app.family.loaded, "Family routes are not read outside the gate")
            XCTAssertFalse(FamilyServerProtocol.seen.contains { $0.contains("/family") || $0.contains("/contexts") })
        }
    }

    func testALaunchShowsNoFamilyUntilThisLaunchsProfileAdmitsTheAccount() async throws {
        let suite = "FamilyModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        // What builds up to 272 kept for a member of an admin's Family, who is outside the gate since 2026-11-15.
        defaults.set(true, forKey: "instant.family.enabled")
        let app = AppModel(defaults: defaults)
        addTeardownBlock { await app.drain() }
        app.useLiveBackend = true
        XCTAssertFalse(app.familyEnabled, "No Family before the server answers")
        XCTAssertFalse(app.ownerSwitchShown)
        XCTAssertFalse(app.familyShown, "An account that never had Family sees none of it")
        app.applyProfile(AccountProfile(onboarded: true, family: false))
        XCTAssertFalse(app.familyEnabled)
        app.applyProfile(AccountProfile(onboarded: true, family: true))
        XCTAssertTrue(app.familyEnabled, "A super admin gets Family once the profile says so")
    }

    func testTheLastSpaceOpensAgainAtTheNextLaunch() async throws {
        try await withApp { app, defaults in
            app.switchContext(to: familyID)
            let next = AppModel(defaults: defaults)
            addTeardownBlock { await next.drain() }
            XCTAssertEqual(next.activeOwnerID, familyID, "A cold start opens the Family the person was in")
            app.switchContext(to: nil)
            let after = AppModel(defaults: defaults)
            addTeardownBlock { await after.drain() }
            XCTAssertNil(after.activeOwnerID, "and Personal when that was last")
        }
    }

    func testPersonalSetupOpensAfterTheAccountReadWithoutAGroupRead() async throws {
        try await withApp { app, _ in
            FamilyServerProtocol.hasFamily = false
            app.applyProfile(AccountProfile(onboarded: false, family: true))
            XCTAssertTrue(app.familyOnly)
            XCTAssertFalse(app.needsPersonalSetupWithoutGroup)

            await app.family.refreshAccount(using: app)

            XCTAssertTrue(app.family.contextsLoaded)
            XCTAssertFalse(app.family.loaded)
            XCTAssertTrue(app.needsPersonalSetupWithoutGroup)
        }
    }

    func testSomeoneWithOnlyAFamilyIsAlwaysInItAndSetsUpInPersonal() async throws {
        try await withApp { app, defaults in
            app.applyProfile(AccountProfile(onboarded: false, family: true))
            XCTAssertTrue(app.familyOnly)
            app.enterFamilyIfOnly()
            XCTAssertNil(app.activeOwnerID, "Nothing to open before the Family is read")
            await app.family.refreshAccount(using: app)
            XCTAssertTrue(app.ownerSwitchShown)
            XCTAssertFalse(app.family.loaded)
            XCTAssertFalse(app.needsPersonalSetupWithoutGroup)
            app.enterFamilyIfOnly()
            XCTAssertEqual(app.activeOwnerID, familyID)
            XCTAssertEqual(defaults.string(forKey: AppModel.activeOwnerKey), familyID)

            app.startPersonalSetup()
            XCTAssertTrue(app.showPersonalSetup)
            XCTAssertNil(app.activeOwnerID, "Setup writes the person's own profile, never the Family's")
            app.enterFamilyIfOnly()
            XCTAssertNil(app.activeOwnerID, "Setup stays open in Personal")
            app.closePersonalSetup()
            XCTAssertFalse(app.showPersonalSetup)
            XCTAssertEqual(app.activeOwnerID, familyID, "Closing setup goes back to the Family")

            app.startPersonalSetup()
            app.applyProfile(AccountProfile(onboarded: true, family: true))
            app.personalSetupFinished()
            XCTAssertFalse(app.familyOnly)
            app.enterFamilyIfOnly()
            XCTAssertNil(app.activeOwnerID, "With their own Impo set up, they stay in it and can switch")
        }
    }

    func testSomeoneWithTheirOwnImpoIsNeverMovedIntoTheFamily() async throws {
        try await withApp { app, _ in
            await app.family.refresh(using: app)
            XCTAssertFalse(app.familyOnly)
            app.enterFamilyIfOnly()
            XCTAssertNil(app.activeOwnerID)
            app.startPersonalSetup()
            XCTAssertFalse(app.showPersonalSetup, "Only someone with only a Family is offered setup")
        }
    }

    func testOwnerUnavailableReturnsToPersonalWithANotice() async throws {
        try await withApp { app, _ in
            app.observeOwnerAvailability()
            app.switchContext(to: familyID)
            NotificationCenter.default.post(name: .instantOwnerUnavailable, object: "another-owner")
            XCTAssertEqual(app.activeOwnerID, familyID, "Only the active owner's refusal moves the app")
            XCTAssertEqual(app.shareSpaces.filter(\.active).map(\.key), [familyID])
            NotificationCenter.default.post(name: .instantOwnerUnavailable, object: familyID)
            XCTAssertNil(app.activeOwnerID)
            XCTAssertEqual(app.familyNotice, FamilyText.unavailableWithoutPersonal)
            XCTAssertEqual(app.shareSpaces.filter(\.active).map(\.key), [ShareSpaceRules.personal])
        }
    }

    /// contracts/family.md, Active context: a Family that refused during this launch is never entered by itself again,
    /// even while `GET /contexts` still lists it, so someone with only a Family stays out with the notice instead of
    /// looping (403, Personal, entered, 403). Their own way in still opens it; a sign-out forgets the refusal.
    func testAFamilyThatRefusedThisLaunchIsNeverEnteredByItselfAgain() async throws {
        try await withApp { app, defaults in
            app.observeOwnerAvailability()
            app.applyProfile(AccountProfile(onboarded: false, family: true))
            await app.family.refresh(using: app)
            app.enterFamilyIfOnly()
            XCTAssertEqual(app.activeOwnerID, familyID)

            NotificationCenter.default.post(name: .instantOwnerUnavailable, object: familyID)
            XCTAssertNil(app.activeOwnerID)
            XCTAssertEqual(app.familyNotice, FamilyText.unavailableWithoutPersonal)
            await app.family.refresh(using: app)
            XCTAssertTrue(app.family.contexts.contains { $0.ownerId == familyID }, "GET /contexts still lists it")
            XCTAssertTrue(app.familyOnly)
            app.enterFamilyIfOnly()
            XCTAssertNil(app.activeOwnerID, "Not entered again by itself")
            XCTAssertNil(app.familyOnlyOwner, "None to enter: setup shows, with the notice")
            app.startPersonalSetup(); app.closePersonalSetup()
            XCTAssertNil(app.activeOwnerID, "Closing setup does not enter it either")

            app.switchContext(to: familyID.uppercased())
            XCTAssertEqual(app.activeOwnerID, familyID, "The person's own switch still opens it")
            XCTAssertEqual(app.familyOnlyOwner, familyID, "and tries it again")
            NotificationCenter.default.post(name: .instantOwnerUnavailable, object: familyID.uppercased())
            XCTAssertNil(app.activeOwnerID)
            app.enterFamilyIfOnly()
            XCTAssertNil(app.activeOwnerID, "A second refusal is recorded again")

            let next = AppModel(defaults: defaults)
            addTeardownBlock { await next.drain() }
            XCTAssertTrue(next.refusedFamilies.isEmpty, "A new launch forgets it")
            app.resetDemo()
            XCTAssertTrue(app.refusedFamilies.isEmpty, "A sign-out forgets it")
        }
    }

    func testTheFamilyOnlyOwnerIsNeverOneThatRefusedThisLaunch() throws {
        let personal = OwnerContext(ownerId: "u1", kind: "personal", name: "Personal")
        let smiths = OwnerContext(ownerId: "f-smiths", kind: "family", name: "The Smiths", role: "member")
        let lees = OwnerContext(ownerId: "F-LEES", kind: "family", name: "The Lees", role: "member")
        let read = try JSONDecoder().decode(Family.self, from: Data(#"{"id":"f-smiths","name":"The Smiths","role":"member","owner":{"userId":"u1","name":"Ada","imageUrl":null,"self":false},"members":2,"pending":0,"createdAt":"2026-11-11T10:00:00Z"}"#.utf8))
        let owner = AppModel.familyOnlyOwner(contexts:family:refused:)
        XCTAssertEqual(owner([personal, smiths, lees], read, []), "f-smiths", "The first listed")
        XCTAssertEqual(owner([personal, smiths, lees], read, ["f-smiths"]), "F-LEES", "The next listed, never the one that refused")
        XCTAssertNil(owner([personal, smiths, lees], read, ["f-smiths", "f-lees"]), "Still listed, every one refused: none")
        XCTAssertEqual(owner([], read, []), "f-smiths", "Before the list answers: the Family read")
        XCTAssertNil(owner([], read, ["f-smiths"]), "Nor the Family read when it refused")
        XCTAssertNil(owner([personal], nil, []), "No Family at all")
    }

    func testRefreshLoadsTheFamilyAndDropsAContextTheServerNoLongerLists() async throws {
        try await withApp { app, _ in
            await app.family.refresh(using: app)
            XCTAssertEqual(app.family.contexts.map(\.name), ["Personal", "The Smiths"])
            XCTAssertEqual(app.family.family?.name, "The Smiths")
            XCTAssertEqual(app.family.members.map(\.title), ["Ada", "Bob"])
            XCTAssertEqual(app.family.invites.count, 0)
            XCTAssertTrue(FamilyServerProtocol.owners.allSatisfy { $0 == nil }, "Family routes act on the person: no header")

            app.switchContext(to: familyID)
            XCTAssertEqual(app.activeFamilyName, "The Smiths")
            FamilyServerProtocol.hasFamily = false
            await app.family.refresh(using: app)
            XCTAssertNil(app.activeOwnerID, "A Family the person no longer has falls back to Personal")
            XCTAssertEqual(app.familyNotice, FamilyText.unavailableWithoutPersonal)
        }
    }

    func testCreateOffersTheSwitchAndNeverSwitchesByItself() async throws {
        try await withApp { app, _ in
            FamilyServerProtocol.hasFamily = false
            await app.family.refresh(using: app)
            XCTAssertNil(app.family.family)
            XCTAssertTrue(app.family.canCreate)
            let refused = await app.family.create(name: "   ", inviting: .email("bob@example.com"), using: app)
            XCTAssertFalse(refused)
            XCTAssertEqual(app.family.actionError, FamilyText.invalidName)
            FamilyServerProtocol.seen = []
            var presented: [String] = []
            let created = await app.family.create(name: " The Smiths ", inviting: .email("bob@example.com"), using: app) { result in
                let group = result.family
                presented.append(group.id)
                XCTAssertFalse(FamilyServerProtocol.seen.contains("GET /api/v1/contexts"))
                XCTAssertTrue(app.family.canInvite(to: group, using: app))
                XCTAssertEqual(app.familyPeopleCount(group.id), group.members)
            }
            XCTAssertTrue(created)
            XCTAssertEqual(presented, [familyID])
            XCTAssertTrue(FamilyServerProtocol.seen.contains(#"POST /api/v1/family {"initialInvite":{"email":"bob@example.com"},"name":"The Smiths"}"#))
            XCTAssertNil(app.activeOwnerID)
            XCTAssertEqual(app.family.offeredSwitch?.ownerId, familyID)
            app.family.switchToOffered(using: app)
            XCTAssertEqual(app.activeOwnerID, familyID)
        }
    }

    func testGroupCreationUsesTheServerLimitWithoutReadingEligibilityFirst() async throws {
        try await withApp { app, _ in
            XCTAssertFalse(app.family.loaded)
            XCTAssertTrue(app.family.canCreate)
            FamilyServerProtocol.refuseCreate = true
            let created = await app.family.create(name: "The next group", inviting: .email("bob@example.com"), using: app) { _ in
                XCTFail("A refused group must not open")
            }
            XCTAssertFalse(created)
            XCTAssertEqual(FamilyServerProtocol.seen.filter { $0.contains("/api/v1/family") },
                           [#"POST /api/v1/family {"initialInvite":{"email":"bob@example.com"},"name":"The next group"}"#])
            XCTAssertFalse(app.family.canCreate)
            XCTAssertEqual(app.family.actionError, "You can own up to 30 groups.")
            XCTAssertNil(app.family.busy)
        }
    }

    func testOwnerCanSendAPersonInviteBeforeTheRosterAnswers() async throws {
        try await withApp { app, _ in
            let owner = FamilyPerson(userId: "u1", name: "Ada", isSelf: true)
            let group = Family(id: familyID, name: "The Smiths", role: "owner", owner: owner, members: 1)
            app.rememberAdmittedGroup(group)
            XCTAssertNil(app.family.openFamily(group.id))
            let invited = await app.family.invite([.typed(.email("bob@example.com"))], to: group, using: app)
            XCTAssertEqual(invited.map(\.result), [.invited])
            XCTAssertTrue(FamilyServerProtocol.routed.contains("POST /api/v1/family/members \(group.id)"))

            await app.drain()
            FamilyServerProtocol.role = "member"
            await app.family.refresh(using: app)
            XCTAssertFalse(app.family.canInvite(to: group, using: app))
        }
    }

    func testLocationSharingRequiresPermissionBeforeTheOwnerScopedWrite() async throws {
        try await withApp { app, _ in
            await app.family.refresh(using: app)
            XCTAssertEqual(app.family.family?.sharesLocation, false)

            var prompts = 0
            await app.family.setLocationSharing(true, in: familyID, using: app) { prompts += 1; return false }
            XCTAssertEqual(prompts, 1)
            XCTAssertEqual(app.family.locationError, .permission)
            XCTAssertEqual(app.family.family?.sharesLocation, false)
            XCTAssertFalse(FamilyServerProtocol.seen.contains { $0.hasPrefix("PUT /api/v1/family/locations/sharing") })

            await app.family.setLocationSharing(true, in: familyID, using: app) { prompts += 1; return true }
            XCTAssertEqual(prompts, 2)
            XCTAssertNil(app.family.locationError)
            XCTAssertEqual(app.family.family?.sharesLocation, true)
            XCTAssertTrue(FamilyServerProtocol.routed.contains("PUT /api/v1/family/locations/sharing \(familyID)"))

            await app.family.setLocationSharing(false, in: familyID, using: app) { prompts += 1; return false }
            XCTAssertEqual(prompts, 2)
            XCTAssertEqual(app.family.family?.sharesLocation, false)
        }
    }

    /// A code shows who invited the person; whoever is signed in then joins, with no email step, and the app opens
    /// the Family. Someone not signed in is sent to the app's own sign-in and the code waits.
    /// A Release build signed out still holds the local development address; a code check from the welcome screen
    /// must reach production (found on 279 acceptance: it went to 127.0.0.1 and said "Check your connection").
    func testASignedOutCodeCheckReachesProductionInRelease() throws {
        let suite = "FamilyModelTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let localBackend = "http://127.0.0.1:39251"
        defaults.set(localBackend, forKey: "instant.backend")
        defaults.set(false, forKey: "instant.live")
        let app = AppModel(defaults: defaults, appliesLaunchServerOverrides: false)
        XCTAssertEqual(try app.codeCheckEndpoint(release: true).absoluteString, AppModel.productionServerURL)
        XCTAssertEqual(try app.codeCheckEndpoint(release: false).absoluteString, localBackend, "Debug keeps the server it is set to")
        app.useLiveBackend = true; app.backendURL = AppModel.productionServerURL
        XCTAssertEqual(try app.codeCheckEndpoint(release: true).absoluteString, AppModel.productionServerURL, "signed in: the ordinary endpoint")
    }

    func testACodeJoinsWhoeverIsSignedIn() async throws {
        try await withApp(gate: false) { app, _ in
            XCTAssertTrue(SettingsText.showsJoin(live: true, familyEnabled: false), "Anyone in no Family can enter a code")
            XCTAssertFalse(SettingsText.showsJoin(live: true, familyEnabled: true), "Someone shown Family uses its page")
            let flow = FamilyJoinFlow()
            flow.codeText = "abcd"
            XCTAssertFalse(flow.canCheck); flow.codeText = "abcd ef23"; XCTAssertTrue(flow.canCheck)
            await flow.check(using: app)
            XCTAssertEqual(flow.step, .found)
            XCTAssertEqual(flow.invite?.family.name, "The Smiths"); XCTAssertEqual(flow.invite?.from.name, "Ada")
            XCTAssertTrue(FamilyServerProtocol.seen.contains(#"POST /api/v1/family/codes/check {"code":"ABCD-EF23"}"#))
            if app.joinSignedIn {
                FamilyServerProtocol.profileReadFails = true
                await flow.join(using: app)
                XCTAssertEqual(flow.step, .found)
                XCTAssertNotNil(flow.joinError)
                XCTAssertNil(app.profileDisplayName)
                XCTAssertFalse(FamilyServerProtocol.seen.contains { $0.contains("codes/redeem") })

                FamilyServerProtocol.profileReadFails = false
                await flow.join(using: app)
                XCTAssertEqual(flow.step, .name)
                XCTAssertFalse(FamilyServerProtocol.seen.contains { $0.contains("codes/redeem") })

                FamilyServerProtocol.profileWriteFails = true
                do {
                    try await app.saveAccountName("Ada")
                    XCTFail("Expected the name save to fail")
                } catch let error as InstantAPIError {
                    XCTAssertEqual(error.statusCode, 503)
                }
                XCTAssertTrue(app.needsAccountName)
                FamilyServerProtocol.profileWriteFails = false
                try await app.saveAccountName(" Ada ")
                XCTAssertEqual(app.profileDisplayName, "Ada")
                FamilyServerProtocol.profileReadFails = true
                await flow.join(using: app)
                XCTAssertTrue(FamilyServerProtocol.seen.contains(#"POST /api/v1/family/codes/redeem {"code":"ABCD-EF23"}"#))
                XCTAssertEqual(flow.step, .joined)
                XCTAssertTrue(app.familyEnabled, "The redeem answer admits them even if a profile read fails")
                XCTAssertEqual(app.activeOwnerID, familyID, "They joined to be in it")
                XCTAssertEqual(app.activeFamilyName, "The Smiths")
                XCTAssertEqual(app.familyPeopleCount(familyID), 2)
                XCTAssertEqual(app.groupNavigationRequest?.path(forAccount: app.accountScope, owner: familyID), GroupRoute.path(owner: familyID))
            } else {
                await flow.join(using: app)
                XCTAssertTrue(flow.waitingForSignIn); XCTAssertTrue(app.pendingJoin === flow)
                XCTAssertEqual(app.onboardingStep, 1, "The welcome screen moves on to the app's sign-in")
                XCTAssertFalse(FamilyServerProtocol.seen.contains { $0.contains("codes/redeem") })
                flow.resumeAfterSignIn()
                XCTAssertEqual(flow.step, .found)
            }
        }
    }

    /// An invite link opens the join screen with its code already checked.
    func testAnInviteLinkOpensTheJoinScreenChecked() async throws {
        try await withApp(gate: false) { app, _ in
            app.openInvite(code: "abcdef23")
            let flow = try XCTUnwrap(app.familyJoin)
            XCTAssertEqual(flow.codeText, "ABCD-EF23")
            for _ in 0..<200 where flow.step != .found { try await Task.sleep(for: .milliseconds(10)) }
            XCTAssertEqual(flow.step, .found); XCTAssertEqual(flow.invite?.family.name, "The Smiths")
            app.openInvite(code: "WXYZ-2345")
            XCTAssertTrue(app.familyJoin === flow, "a join on screen keeps its own code")
        }
    }

    /// System Paste supplies the invite, and checks it as a link does, before sign-in.
    func testSystemPasteOpensACheckedInviteBeforeSignIn() async throws {
        try await withApp(gate: false) { app, _ in
            let flow = FamilyJoinFlow()
            app.familyJoin = flow
            flow.paste("Impo invite code ABCD-EF23 https://impo.ai/join/ABCD-EF23", using: app)
            for _ in 0..<200 where flow.step != .found { try await Task.sleep(for: .milliseconds(10)) }
            XCTAssertEqual(flow.step, .found)
            XCTAssertEqual(flow.invite?.family.name, "The Smiths")
        }
    }

    func testTheJoinScreenSaysWhatGoesToAIAndThatLocationIsPrivate() throws {
        var root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        while !FileManager.default.fileExists(atPath: root.appendingPathComponent("contracts/client-protocol.md").path), root.pathComponents.count > 1 {
            root.deleteLastPathComponent()
        }
        let contract = try String(contentsOf: root.appendingPathComponent("contracts/client-protocol.md"), encoding: .utf8)
            .replacingOccurrences(of: #"\s*\n>\s*-?\s*"#, with: " ", options: .regularExpression)
            .replacingOccurrences(of: "**", with: "")
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
        let sent = AIDisclosure.sent.map { $0.replacingOccurrences(of: "calendar events, reminders", with: "calendar events, Health records, reminders") }
        let recipients = ["en-US", "zh-Hans"].flatMap { language in
            AIDisclosure.recipients(language: language).map { "\($0.name) \($0.role)" }
        }
        for line in [AIDisclosure.title, AIDisclosure.intro, AIDisclosure.closing] + sent + recipients {
            XCTAssertTrue(contract.contains(line), "Not in the contract: \(line)")
        }
        XCTAssertTrue(AIDisclosure.sent.contains { $0.hasPrefix("If you turn on Photo Recap: a text summary") })
        XCTAssertTrue(AIDisclosure.sent.contains { $0.hasPrefix("In a group: your shared location and trail") })
        XCTAssertTrue(FamilyConsentText.summary("The Smiths").contains("your shared location and the photos you share there"))
    }

    func testGroupRuleListsNameWhatIsPrivateAndWhoPays() {
        XCTAssertEqual(FamilyText.createRules.count, 4)
        XCTAssertEqual(FamilyText.createRules.last, "This Circle has its own weekly allowance")
        XCTAssertEqual(FamilyText.joinRules.count, 4)
        XCTAssertEqual(FamilyText.joinRules[2], "Your location is off until you share it")
        XCTAssertEqual(FamilyText.joinRules.last, "This Circle has its own weekly allowance")
        XCTAssertEqual(FamilyText.moveRules.count, 3)
        XCTAssertEqual(FamilyText.moveRules.last, "You can't move it back")
    }

    func testEnglishDisclosureListsTheEnglishPowerChoices() {
        let rows = AIDisclosure.recipients(language: "en-US")
        XCTAssertEqual(rows.map(\.name), ["Rebyte", "DeepSeek", "Meta (Muse Video)", "Anthropic (Claude)", "Google (Gemini)",
                                          "ByteDance (Seedream)", "ByteDance (Doubao)", "OpenAI", "Other models"])
        XCTAssertTrue(rows.first { $0.name == "DeepSeek" }?.role.contains("animated stickers") == true)
        XCTAssertEqual(rows.first { $0.name == "Anthropic (Claude)" }?.role, "answers your messages and writes your Moments posts and memories by default in Power mode.")
        XCTAssertEqual(rows.last?.role, "only when an Impo Pro owner picks one in Power mode: OpenAI (GPT), Google (Gemini) or xAI (Grok), through Rebyte.")
        XCTAssertTrue(FamilyConsentText.recipients(language: "en-US").contains("Anthropic (Claude) by default in Power mode"))
    }

    func testChineseDisclosureNamesTheProServiceAndOmitsTheModel() throws {
        for (language, byteDance, seedream, stickers) in [("zh-Hans", "字节跳动", "即梦", "贴纸"), ("zh-Hant", "位元組跳動", "即夢", "貼紙")] {
            let path = try XCTUnwrap(Bundle.main.path(forResource: language, ofType: "lproj"))
            let bundle = try XCTUnwrap(Bundle(path: path))
            let rows = AIDisclosure.recipients(language: language, bundle: bundle)
            XCTAssertEqual(rows.map(\.name), ["Rebyte", "DeepSeek", "Meta (Muse Video)", "Google（Gemini）",
                                              "\(byteDance)（\(seedream)）", "\(byteDance)（豆包）", "OpenAI", "Anthropic（Claude）"])
            let openAI = try XCTUnwrap(rows.first { $0.name == "OpenAI" })
            let anthropic = try XCTUnwrap(rows.first { $0.name == "Anthropic（Claude）" })
            XCTAssertTrue(openAI.role.contains("Pro"))
            XCTAssertFalse(openAI.role.contains("GPT"))
            XCTAssertFalse(anthropic.role.contains("Pro"))
            XCTAssertFalse(anthropic.role.contains(stickers))
            XCTAssertTrue(rows.first { $0.name == "DeepSeek" }?.role.contains(stickers) == true)
            let join = FamilyConsentText.recipients(language: language, bundle: bundle)
            XCTAssertTrue(join.contains("Pro"))
            XCTAssertFalse(join.contains("Kimi"))
            XCTAssertFalse(join.contains("GPT"))
            XCTAssertFalse(join.contains("Anthropic"))
        }
    }

    func testTheFamilyOwnerRemovesAndDissolveLeavesTheFamilyContext() async throws {
        try await withApp { app, _ in
            await app.family.refresh(using: app)

            let owner = try XCTUnwrap(app.family.members.first)
            let notRemoved = await app.family.remove(owner, using: app)
            XCTAssertFalse(notRemoved, "Nobody removes the Family owner")
            let bob = try XCTUnwrap(app.family.members.first { $0.title == "Bob" })
            let removed = await app.family.remove(bob, using: app)
            XCTAssertTrue(removed)
            XCTAssertTrue(FamilyServerProtocol.seen.contains("DELETE /api/v1/family/members/m-bob"))

            let left = await app.family.leave(using: app)
            XCTAssertFalse(left, "The Family owner cannot leave")
            app.switchContext(to: familyID)
            let dissolved = await app.family.dissolve(using: app)
            XCTAssertTrue(dissolved)
            XCTAssertTrue(FamilyServerProtocol.seen.contains(#"DELETE /api/v1/family {"confirm":true}"#))
            XCTAssertNil(app.activeOwnerID, "The dissolved Family's context ends at once")
            XCTAssertNil(app.family.family)
        }
    }

    func testAMemberLeavesAndAServerRefusalShowsFamilyCopy() async throws {
        try await withApp { app, _ in
            FamilyServerProtocol.role = "member"
            await app.family.refresh(using: app)
            XCTAssertFalse(FamilyRules.canInvite(app.family.family), "Only the Family owner invites")
            FamilyServerProtocol.refuseLeave = true
            let refused = await app.family.leave(using: app)
            XCTAssertFalse(refused)
            XCTAssertEqual(app.family.actionError, "Group is unavailable right now. Please try again.")
            FamilyServerProtocol.refuseLeave = false
            app.switchContext(to: familyID)
            let left = await app.family.leave(using: app)
            XCTAssertTrue(left)
            XCTAssertNil(app.activeOwnerID)
            XCTAssertNil(app.familyNotice, "Leaving on purpose needs no notice")
            for _ in 0..<40 where app.familyEnabled { try await Task.sleep(for: .milliseconds(50)) }
            XCTAssertFalse(app.familyEnabled, "A member who leaves loses the gate (contracts/family.md, rule 2); the app reads it at once")
        }
    }

    func testAlertsOpenInTheirContextOnlyInsideTheGate() async throws {
        try await withApp(gate: false) { app, _ in
            let route = try XCTUnwrap(PushRoute(data: ["version": "1", "eventId": UUID().uuidString, "registrationId": UUID().uuidString,
                "targetId": UUID().uuidString, "category": "chat", "expiresAt": "2099-01-01T00:00:00.000Z", "ownerId": UUID().uuidString]))
            XCTAssertEqual(app.family.contextForPush(route, app: app, switched: false), .current, "With the gate closed, this alert opens in Personal")
            FamilyServerProtocol.gate = true
            app.applyProfile(AccountProfile(onboarded: true, family: true))
            XCTAssertEqual(app.family.contextForPush(route, app: app, switched: false), .waiting)
            await app.family.refresh(using: app)
            XCTAssertEqual(app.family.contextForPush(route, app: app, switched: false), .unavailable)
        }
    }

    func testColdStartOpensAnAlertForAKeptGroupBeforeContextsAnswer() async throws {
        try await withApp { app, defaults in
            await app.family.refresh(using: app)
            app.persistProfile()
            let next = AppModel(defaults: defaults, appliesLaunchServerOverrides: false)
            let alert = try XCTUnwrap(PushRoute(data: ["version": "1", "eventId": UUID().uuidString, "registrationId": UUID().uuidString,
                "targetId": UUID().uuidString, "category": "chat", "expiresAt": "2099-01-01T00:00:00.000Z", "ownerId": familyID]))
            XCTAssertFalse(next.familyGateRead)
            XCTAssertFalse(next.family.contextsLoaded)
            XCTAssertEqual(next.family.contextForPush(alert, app: next, switched: false), .switchTo(familyID))
            XCTAssertEqual(next.family.contextForPush(alert, app: next, switched: true), .unavailable)
        }
    }

    func testWaitingFamilyWorkIsKeptUntilAnExplicitRetryOrDelete() async throws {
        try await withApp { app, defaults in
            let key = "http://127.0.0.1:39251|instant-dev-alice|owner:" + familyID
            defaults.set(Data(#"{"\#(key)":{"clientID":"c1","text":"For the Family"}}"#.utf8), forKey: "instant.pendingLiveInputs")
            await app.family.refresh(using: app)
            let shown = { app.messages.contains { $0.text == "For the Family" } }
            app.switchContext(to: familyID)
            XCTAssertTrue(shown())
            FamilyServerProtocol.hasFamily = false
            app.contextUnavailable()
            XCTAssertNil(app.activeOwnerID)
            XCTAssertFalse(shown(), "The Family's message is never sent in Personal")
            XCTAssertEqual(app.stranded.map(\.ownerId), [familyID])
            XCTAssertEqual(app.stranded.first?.message, true)
            XCTAssertEqual(app.familyNotice, AppModel.lostFamilyNotice(unavailable: true, waitingWork: true))

            let retry = await app.retryStranded(try XCTUnwrap(app.stranded.first))
            XCTAssertEqual(retry, FamilyText.stillUnavailable("The Smiths"))
            XCTAssertEqual(app.stranded.count, 1, "Retry keeps it while the Family is unavailable")
            XCTAssertNotNil(defaults.data(forKey: "instant.pendingLiveInputs").flatMap { String(data: $0, encoding: .utf8) }?.range(of: "For the Family"))

            FamilyServerProtocol.hasFamily = true
            let again = await app.retryStranded(try XCTUnwrap(app.stranded.first))
            XCTAssertNil(again)
            XCTAssertEqual(app.activeOwnerID, familyID, "Retry continues in the same Family")
            XCTAssertTrue(shown())

            app.switchContext(to: nil)
            app.noteWaitingWork(owner: familyID, name: "The Smiths")
            let root = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            defer { try? FileManager.default.removeItem(at: root) }
            try await app.deleteStranded(try XCTUnwrap(app.stranded.first), listening: ListeningModel(storageRoot: root))
            XCTAssertTrue(app.stranded.isEmpty)
            XCTAssertNil(defaults.data(forKey: "instant.pendingLiveInputs").flatMap { String(data: $0, encoding: .utf8) }?.range(of: "For the Family"))
        }
    }

    /// Calls stay Personal; the icon badge counts every space's unread chat wherever the person is (contracts/read-state.md,
    /// App badge), and a switch shows the new space's marks from the last lists before its read answers (Spaces, Switching).
    func testCallsStayPersonalAndTheAppBadgeCountsEverySpace() async throws {
        try await withApp { app, _ in
            XCTAssertTrue(app.callsAvailable)
            var badges: [Int] = []
            app.readState.badge = { badges.append($0) }
            app.configureReadState()
            await app.readState.refresh()
            XCTAssertEqual(badges, [10], "Personal's 3 and the Family's 7 unread chat items")
            XCTAssertEqual(app.readState.mainChatCount, 3)
            XCTAssertFalse(app.readState.todayUnread, "Personal's Today has nothing new")

            app.switchContext(to: familyID)
            XCTAssertFalse(app.callsAvailable, "The server refuses a Call with a Family owner")
            XCTAssertEqual(app.readState.mainChatCount, 7, "the switch shows the Family's Main Chat count from the last lists at once")
            XCTAssertTrue(app.readState.todayUnread, "and its Today dot")
            await app.readState.refresh()
            XCTAssertTrue(app.readState.todayUnread, "The Family's Today shows its own dot in the app")
            XCTAssertEqual(app.readState.mainChatCount, 7)
            XCTAssertEqual(badges, [10, 10], "Opening a Family never changes the icon badge")
            XCTAssertEqual(FamilyServerProtocol.readStateOwners, [nil, familyID])
        }
    }

    func testGroupListCanOpenPersonalRewindWhileAGroupIsSelected() async throws {
        try await withApp { app, _ in
            app.switchContext(to: familyID)
            let storage = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
            let listening = ListeningModel(storageRoot: storage, observeAudio: false, observeNetwork: false)
            defer { try? FileManager.default.removeItem(at: storage) }
            app.configurePersonalRewind(listening)
            listening.openStartPage()
            XCTAssertTrue(listening.showStartPage)
            XCTAssertEqual(app.activeOwnerID, familyID)
            XCTAssertNil(app.accountClient()?.ownerID)
            listening.closeStartPage()
            await listening.drain()
        }
    }

    /// Rewind is Personal only: a Family has Main Chat, Today and Gadgets, and the Rewind tab never opens there.
    func testRewindIsPersonalOnly() async throws {
        try await withApp { app, _ in
            XCTAssertTrue(app.rewindAvailable)
            app.selectedTab = 3
            XCTAssertEqual(app.selectedTab, 3, "Personal opens Rewind")

            app.switchContext(to: familyID)
            XCTAssertFalse(app.rewindAvailable)
            XCTAssertEqual(app.selectedTab, 0, "Opening the Family leaves the Rewind tab for Main Chat")
            app.selectedTab = 3
            XCTAssertEqual(app.selectedTab, 0, "A link, an alert or Today cannot open Rewind in a Family")
            app.selectedTab = 2
            XCTAssertEqual(app.selectedTab, 2, "Gadgets stays a Family tab")

            app.switchContext(to: nil)
            app.selectedTab = 3
            XCTAssertEqual(app.selectedTab, 3, "Back in Personal, Rewind opens again")
        }
    }

    /// The sidebar's header is the switch too (contracts/family-everyday.md, One app, 2026-11-22), so a switch can start
    /// on any tab: the tab stays when the new space has it, and a tab it lacks opens Main Chat.
    func testASwitchFromAnyTabLandsOnATabTheNewSpaceHas() async throws {
        let otherID = FamilyServerProtocol.otherID
        try await withApp { app, _ in
            app.selectedTab = 1
            app.switchContext(to: familyID)
            XCTAssertEqual(app.selectedTab, 1, "Today in Personal stays Today in the Family")
            app.selectedTab = 4
            XCTAssertEqual(app.selectedTab, 4, "The Family's Home tab")
            app.switchContext(to: otherID)
            XCTAssertEqual(app.selectedTab, 4, "Home stays Home in another Family")
            app.switchContext(to: nil)
            XCTAssertEqual(app.selectedTab, 0, "Personal has no Home: Main Chat opens")
            app.selectedTab = 2
            app.switchContext(to: familyID)
            XCTAssertEqual(app.selectedTab, 2, "Gadgets stays Gadgets")
        }
    }

    /// A super admin may be in several Families (contracts/family.md): each is listed, its page and people are the
    /// open one's, read and changed with its `Impo-Owner`, and another can be created from inside one.
    func testASuperAdminInSeveralFamiliesUsesTheOpenOne() async throws {
        let otherID = FamilyServerProtocol.otherID
        try await withApp { app, _ in
            FamilyServerProtocol.admin = true
            await app.family.refresh(using: app)
            XCTAssertEqual(app.family.familyContexts.map(\.name), ["The Smiths", "Grandma's"])
            XCTAssertEqual(app.family.family?.name, "The Smiths", "In Personal, the first Family")
            XCTAssertTrue(app.family.canCreate, "Also while in Families")
            XCTAssertTrue(FamilyServerProtocol.routed.allSatisfy { $0.hasSuffix(" -") }, "Personal reads send no header")
            let renamedFirst = await app.family.rename("Smiths", using: app)
            XCTAssertTrue(renamedFirst)
            XCTAssertTrue(FamilyServerProtocol.routed.contains("PATCH /api/v1/family \(familyID)"), "A change names its Family, also from Personal")

            app.switchContext(to: otherID)
            FamilyServerProtocol.routed = []
            await app.family.refresh(using: app)
            XCTAssertEqual(app.family.family?.name, "Grandma's")
            XCTAssertEqual(app.activeFamilyName, "Grandma's")
            XCTAssertEqual(Set(FamilyServerProtocol.routed), ["GET /api/v1/contexts -", "GET /api/v1/family/invites -",
                                                              "GET /api/v1/family \(otherID)", "GET /api/v1/family/members \(otherID)"])

            FamilyServerProtocol.routed = []
            let renamed = await app.family.rename("Grandma", using: app)
            XCTAssertTrue(renamed)
            XCTAssertTrue(FamilyServerProtocol.routed.contains("PATCH /api/v1/family \(otherID)"), "An action names the open Family")

            FamilyServerProtocol.routed = []
            app.family.createRequested = true
            let created = await app.family.create(name: "The Lins", inviting: .email("bob@example.com"), using: app)
            XCTAssertTrue(created)
            XCTAssertTrue(FamilyServerProtocol.routed.contains("POST /api/v1/family -"), "Creating acts on the person")
            XCTAssertFalse(app.family.createRequested)
            XCTAssertNotNil(app.family.offeredSwitch)
            XCTAssertEqual(app.activeOwnerID, otherID, "Creating never switches by itself")

            app.observeOwnerAvailability()
            let scope = try XCTUnwrap(app.groupPreviewScope(otherID))
            ConversationStore.keep(["Grandma"], named: "test-refused", scope: scope)
            FamilyServerProtocol.routed = []
            FamilyServerProtocol.admin = false
            await app.family.refresh(using: app)
            XCTAssertTrue(FamilyServerProtocol.routed.contains("GET /api/v1/family \(otherID)"))
            XCTAssertTrue(app.refusedFamilies.contains(otherID))
            XCTAssertNil(app.activeOwnerID)
            XCTAssertNil(ConversationStore.kept([String].self, named: "test-refused", scope: scope))
            XCTAssertEqual(app.familyNotice, FamilyText.unavailableWithoutPersonal)
        }
    }

    /// The switch's menu lists spaces and one row about the Family's people; it holds no settings.
    func testTheSwitchMenuHasNoMembersRowAndShowsForSomeoneWhoCanStartOrJoin() async throws {
        let invite = FamilyInvite(id: "i1", familyName: "The Smiths", from: FamilyPerson(userId: "u1", name: "Ada"))
        XCTAssertNil(OwnerSwitchText.familyRow(inFamily: true, invite: invite, canCreate: false), "Someone in a Family gets no row about its people")
        XCTAssertNil(OwnerSwitchText.familyRow(inFamily: true, invite: nil, canCreate: true))
        XCTAssertEqual(OwnerSwitchText.familyRow(inFamily: false, invite: invite, canCreate: true), "Ada invited you to The Smiths")
        XCTAssertEqual(OwnerSwitchText.familyRow(inFamily: false, invite: nil, canCreate: true), "Create a Circle")
        XCTAssertNil(OwnerSwitchText.familyRow(inFamily: false, invite: nil, canCreate: false))
        XCTAssertTrue(OwnerSwitchText.createAnother(inFamily: true, canCreate: true), "A super admin in a Family can still create one")
        XCTAssertFalse(OwnerSwitchText.createAnother(inFamily: false, canCreate: true), "In none, the Family row itself creates")
        XCTAssertFalse(OwnerSwitchText.createAnother(inFamily: true, canCreate: false))
        try await withApp { app, _ in
            await app.family.refresh(using: app)
            XCTAssertTrue(app.ownerSwitchShown, "Someone in a Family")
            FamilyServerProtocol.hasFamily = false
            await app.family.refresh(using: app)
            XCTAssertTrue(app.ownerSwitchShown, "Someone who may create one finds it at the switch")
        }
        try await withApp(gate: false) { app, _ in
            await app.family.refresh(using: app)
            XCTAssertFalse(app.ownerSwitchShown, "Outside the gate the app looks as before")
        }
    }

    func testKeptMemberCanRenameBeforeTheRosterReloads() async throws {
        try await withApp { app, _ in
            FamilyServerProtocol.role = "member"
            await app.family.refresh(using: app)
            app.family.reset()
            XCTAssertFalse(app.family.contextsLoaded)
            XCTAssertNil(app.family.openFamily(familyID))
            XCTAssertTrue(app.canRenameGroup(familyID))
            XCTAssertFalse(app.canRenameGroup(FamilyServerProtocol.otherID))

            let renamed = await app.family.rename("New group name", using: app, owner: familyID)
            XCTAssertTrue(renamed)
            XCTAssertTrue(FamilyServerProtocol.routed.contains("PATCH /api/v1/family \(familyID)"))
        }
    }

    /// In a Family, Settings names what is the Family's; in Personal the words are unchanged.
    func testSettingsNameTheFamilysAgentAndMemory() async throws {
        XCTAssertEqual(SettingsText.agent(family: nil), "Agent")
        XCTAssertEqual(SettingsText.agent(family: "The Smiths"), "Agent")
        XCTAssertEqual(SettingsText.about(family: nil), "Memory")
        XCTAssertEqual(SettingsText.about(family: "The Smiths"), "Memory")
        XCTAssertEqual(SettingsText.aboutDetail(agent: "Impo", family: "The Smiths"), "Everyone in the group can read and edit this")
        XCTAssertTrue(SettingsText.aboutDetail(agent: "Impo", family: nil).contains("about you"))
        XCTAssertEqual(FamilyText.connections, "Everyone in the group can use these apps through Impo")
        XCTAssertTrue(FamilyText.photosNote("The Smiths").hasPrefix("Only you"))
        try await withApp { app, _ in
            XCTAssertNil(app.activeFamilyName, "Personal names no Family, so no page shows a note or a caption")
            await app.family.refresh(using: app)
            app.switchContext(to: familyID)
            XCTAssertEqual(app.activeFamilyName, "The Smiths")
        }
    }

    func testInitialsStandInForAPersonsPicture() {
        XCTAssertEqual(PersonInitials.of("Ada Lovelace"), "AL")
        XCTAssertEqual(PersonInitials.of("bob"), "B")
        XCTAssertEqual(PersonInitials.of("  "), "?")
    }

    /// contracts/family.md, Others' messages on the left: members and gadgets other than the reader on the left; own
    /// messages, agent replies, gadget event lines, Live and Call rows keep their rows.
    func testOthersMessagesSitOnTheLeft() {
        let bob = MessageAuthor(name: "Bob Smith", isSelf: false, kind: "member", userId: "u-bob", imageUrl: "https://example.test/bob.png")
        let alice = MessageAuthor(name: "Alice Smith", isSelf: true, kind: "member", userId: "u-alice")
        let kitchen = MessageAuthor(name: "Kitchen speaker", isSelf: false, kind: "gadget", pairingId: "family-kitchen")
        XCTAssertEqual(ChatMessage(role: "user", text: "Who picks up the kids?", author: bob).othersAuthor, bob)
        XCTAssertEqual(ChatMessage(role: "user", text: "Add milk", author: kitchen).othersAuthor, kitchen)
        XCTAssertEqual(ChatMessage(role: "user", text: "Add milk", gadget: .voice, author: kitchen).othersAuthor, kitchen)
        XCTAssertNil(ChatMessage(role: "user", text: "Thanks!", author: alice).othersAuthor)
        XCTAssertNil(ChatMessage(role: "user", text: "Personal").othersAuthor)
        XCTAssertNil(ChatMessage(role: "assistant", text: "Added milk", author: bob).othersAuthor)
        XCTAssertNil(ChatMessage(role: "user", text: "Door opened", gadget: .event(name: "door", label: "Door opened"), author: kitchen).othersAuthor)
        XCTAssertNil(ChatMessage(role: "user", text: "", gadget: .liveSession(startedAt: "2026-11-19T10:00:00Z", endedAt: "2026-11-19T10:05:00Z",
                                                                             transcript: []), author: kitchen).othersAuthor)
        XCTAssertNil(ChatMessage(role: "user", text: "", call: CallRecord(startedAt: "2026-11-19T10:00:00Z", endedAt: "2026-11-19T10:05:00Z",
                                                                         transcript: []), author: bob).othersAuthor)
    }

    /// The small corner points at the sender: bottom trailing on one's own bubble, top leading (the picture) on others'.
    func testBubbleSmallCornerPointsAtTheSender() {
        let own = MessageSide.own.corners, others = MessageSide.others.corners
        XCTAssertEqual([own.topLeading, own.topTrailing, own.bottomLeading, own.bottomTrailing], [21, 21, 21, 5])
        XCTAssertEqual([others.topLeading, others.topTrailing, others.bottomLeading, others.bottomTrailing], [5, 21, 21, 21])
    }
}

@MainActor final class ColdStartGroupListTests: XCTestCase {
    private let familyID = "7d0c2a8e-4a51-4d0e-9a55-0d7c7f1b2a10"

    private func withColdApp(cached: Bool = true, _ body: (AppModel, [String]) async throws -> Void) async throws {
        let suite = "ColdStartGroupListTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let configuration = URLSessionConfiguration.ephemeral
        configuration.protocolClasses = [FamilyServerProtocol.self]
        let session = URLSession(configuration: configuration)
        FamilyServerProtocol.reset(familyID: familyID)
        FamilyServerProtocol.gate = true
        FamilyServerProtocol.admin = true
        FamilyServerProtocol.contextActivity = [familyID: "2026-12-18T08:00:00Z", FamilyServerProtocol.otherID: "2026-12-19T08:00:00Z"]
        let previous = AppModel(defaults: defaults, session: session, appliesLaunchServerOverrides: false)
        previous.useLiveBackend = true
        previous.backendURL = "http://127.0.0.1:39251"
        previous.applyProfile(AccountProfile(onboarded: true, family: true))
        if cached { await previous.family.refreshAccount(using: previous) }
        previous.persistProfile()
        await previous.drain()

        let current = AppModel(defaults: defaults, session: session, appliesLaunchServerOverrides: false)
        addTeardownBlock {
            await current.drain()
            session.invalidateAndCancel()
        }
        current.applyProfile(AccountProfile(onboarded: true, family: true))
        XCTAssertFalse(current.family.contextsLoaded)
        XCTAssertNil(current.family.family)
        let expected = [ShareSpaceRules.personal, FamilyServerProtocol.otherID, familyID]
        try await body(current, expected)
    }

    func testCachedMembershipsSurviveEitherRefreshOrder() async throws {
        for detailFirst in [true, false] {
            try await withColdApp { app, expected in
                XCTAssertEqual(app.shareSpaces.map(\.key), expected)
                if detailFirst {
                    await app.family.refreshGroup(using: app)
                    XCTAssertNotNil(app.family.family)
                    XCTAssertFalse(app.family.contextsLoaded)
                    XCTAssertEqual(app.shareSpaces.map(\.key), expected)
                    XCTAssertEqual(app.accountSpaces?.families.count, 2)
                    await app.family.refreshAccount(using: app)
                } else {
                    await app.family.refreshAccount(using: app)
                    XCTAssertEqual(app.shareSpaces.map(\.key), expected)
                    await app.family.refreshGroup(using: app)
                }
                XCTAssertTrue(app.family.contextsLoaded)
                XCTAssertEqual(app.shareSpaces.map(\.key), expected)
            }
        }
    }

    func testFailedContextRefreshKeepsAllCachedGroupsAfterDetailArrives() async throws {
        try await withColdApp { app, expected in
            await app.family.refreshGroup(using: app)
            FamilyServerProtocol.gate = false
            await app.family.refreshAccount(using: app)
            XCTAssertNotNil(app.family.accountError)
            XCTAssertFalse(app.family.contextsLoaded)
            XCTAssertEqual(app.shareSpaces.map(\.key), expected)
        }
    }

    func testConfirmedEmptyMembershipsOverrideAStaleGroupDetail() async throws {
        try await withColdApp { app, _ in
            await app.family.refreshGroup(using: app)
            FamilyServerProtocol.hasFamily = false
            await app.family.refreshAccount(using: app)
            XCTAssertTrue(app.family.contextsLoaded)
            XCTAssertNotNil(app.family.family)
            XCTAssertEqual(app.accountSpaces?.families, [])
            XCTAssertEqual(app.shareSpaces.map(\.key), [ShareSpaceRules.personal])
        }
    }

    func testFirstDetailRemainsAvailableWhenNoMembershipsAreCached() async throws {
        try await withColdApp(cached: false) { app, expected in
            XCTAssertEqual(app.shareSpaces.map(\.key), [ShareSpaceRules.personal])
            await app.family.refreshGroup(using: app)
            XCTAssertFalse(app.family.contextsLoaded)
            XCTAssertEqual(app.shareSpaces.map(\.key), [ShareSpaceRules.personal, familyID])
            await app.family.refreshAccount(using: app)
            XCTAssertEqual(app.shareSpaces.map(\.key), expected)
        }
    }
}

/// A small Family server on port 39251 in the contract's shapes.
private final class FamilyServerProtocol: URLProtocol, @unchecked Sendable {
    nonisolated(unsafe) static var seen: [String] = []
    nonisolated(unsafe) static var owners: [String?] = []
    nonisolated(unsafe) static var familyID = ""
    nonisolated(unsafe) static var hasFamily = true
    nonisolated(unsafe) static var role = "owner"
    nonisolated(unsafe) static var hasSecondMember = true
    nonisolated(unsafe) static var hasPendingMembers = true
    nonisolated(unsafe) static var refuseLeave = false
    nonisolated(unsafe) static var refuseCreate = false
    nonisolated(unsafe) static var refuseTransfer = false
    nonisolated(unsafe) static var refuseMembers = false
    nonisolated(unsafe) static var gate = true
    nonisolated(unsafe) static var sharesLocation = false
    nonisolated(unsafe) static var profileName = ""
    nonisolated(unsafe) static var profileReadFails = false
    nonisolated(unsafe) static var profileWriteFails = false
    nonisolated(unsafe) static var readStateOwners: [String?] = []
    /// A super admin in a second Family, "Grandma's", as a member; `canCreate` is true for them.
    nonisolated(unsafe) static var admin = false
    static let otherID = "3f6b1c2d-8e4a-4b7c-9d10-2a3b4c5d6e7f"
    nonisolated(unsafe) static var contextActivity: [String: String] = [:]
    /// "METHOD /path owner" for Family routes and contexts, "-" without a header.
    nonisolated(unsafe) static var routed: [String] = []
    static func reset(familyID: String) {
        readStateOwners = []; seen = []; owners = []; routed = []; self.familyID = familyID
        hasFamily = true; role = "owner"; hasSecondMember = true; hasPendingMembers = true
        refuseLeave = false; refuseCreate = false; refuseTransfer = false; refuseMembers = false
        admin = false; sharesLocation = false; profileName = ""; profileReadFails = false; profileWriteFails = false
        contextActivity = [:]
    }

    override class func canInit(with request: URLRequest) -> Bool { request.url?.port == 39251 }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        var data = request.httpBody ?? Data()
        if let stream = request.httpBodyStream {
            stream.open(); defer { stream.close() }
            var buffer = [UInt8](repeating: 0, count: 1024)
            while stream.hasBytesAvailable {
                let count = stream.read(&buffer, maxLength: buffer.count)
                guard count > 0 else { break }
                data.append(buffer, count: count)
            }
        }
        let method = request.httpMethod ?? "GET", path = request.url?.path ?? ""
        let sent = String(decoding: data, as: UTF8.self)
        Self.seen.append(sent.isEmpty || sent == "{}" ? "\(method) \(path)" : "\(method) \(path) \(sent)")
        let owner = request.value(forHTTPHeaderField: "Impo-Owner")
        if path.hasPrefix("/api/v1/family") || path == "/api/v1/contexts" { Self.owners.append(owner); Self.routed.append("\(method) \(path) \(owner ?? "-")") }
        let id = Self.familyID, role = Self.role
        let activeCount = Self.hasSecondMember ? 2 : 1
        let family = #"{"id":"\#(id)","name":"The Smiths","role":"\#(role)","owner":{"userId":"u1","name":"Ada","imageUrl":null,"self":\#(role == "owner")},"members":\#(activeCount),"pending":\#(Self.hasPendingMembers ? 1 : 0),"createdAt":"2026-11-11T10:00:00Z","sharesLocation":\#(Self.sharesLocation)}"#
        let other = #"{"id":"\#(Self.otherID)","name":"Grandma's","role":"member","owner":{"userId":"u9","name":"Mei","imageUrl":null,"self":false},"members":2,"pending":0,"createdAt":"2026-11-12T10:00:00Z"}"#
        var status = 200
        let body: String
        // A code admits its holder: checking and redeeming need no gate.
        let gated = (path.hasPrefix("/api/v1/family") && !path.hasPrefix("/api/v1/family/codes")) || path == "/api/v1/contexts"
        switch (method, path) {
        case _ where gated && !Self.gate && !(method == "POST" && path == "/api/v1/family/leave"):
            status = 404; body = #"{"error":{"code":"not_found","message":"Not found.","retryable":false}}"#
        case ("GET", "/api/v1/profile") where Self.profileReadFails,
             ("PATCH", "/api/v1/profile") where Self.profileWriteFails:
            status = 503; body = #"{"error":{"code":"unavailable","message":"Try again.","retryable":true}}"#
        case ("GET", "/api/v1/profile"): body = #"{"onboarded":true,"family":\#(Self.gate),"displayName":"\#(Self.profileName)"}"#
        case ("PATCH", "/api/v1/profile"):
            let input = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
            if let name = input?["displayName"] as? String { Self.profileName = name }
            body = #"{"onboarded":true,"family":\#(Self.gate),"displayName":"\#(Self.profileName)"}"#
        case ("GET", "/api/v1/contexts"):
            let activity = Self.contextActivity[id].map { #""\#($0)""# } ?? "null"
            let otherActivity = Self.contextActivity[Self.otherID].map { #""\#($0)""# } ?? "null"
            let otherContext = #",{"ownerId":"\#(Self.otherID)","kind":"family","name":"Grandma's","role":"member","lastActivityAt":\#(otherActivity)}"#
            body = Self.hasFamily
                ? #"{"contexts":[{"ownerId":"u1","kind":"personal","name":"Personal","role":null},{"ownerId":"\#(id)","kind":"family","name":"The Smiths","role":"\#(role)","lastActivityAt":\#(activity)}\#(Self.admin ? otherContext : "")]}"#
                : #"{"contexts":[{"ownerId":"u1","kind":"personal","name":"Personal","role":null}]}"#
        case ("GET", "/api/v1/family") where owner == Self.otherID:
            if Self.admin { body = #"{"family":\#(other),"canCreate":true}"# }
            else { status = 403; body = #"{"error":{"code":"owner_unavailable","message":"This context is not available. Switch to Personal.","retryable":false}}"# }
        case ("GET", "/api/v1/family"): body = Self.hasFamily ? #"{"family":\#(family),"canCreate":\#(Self.admin)}"# : #"{"family":null,"canCreate":true}"#
        case ("PATCH", "/api/v1/family"): body = #"{"family":\#(owner == Self.otherID ? other : family)}"#
        case ("POST", "/api/v1/family") where Self.refuseCreate:
            status = 409; body = #"{"error":{"code":"family_creation_limit","message":"Limit reached.","retryable":false}}"#
        case ("POST", "/api/v1/family"): Self.hasFamily = true; status = 201; body = #"{"family":\#(family)}"#
        case ("POST", "/api/v1/family/transfer") where Self.refuseTransfer:
            status = 409; body = #"{"error":{"code":"family_creation_limit","message":"Limit reached.","retryable":false}}"#
        case ("POST", "/api/v1/family/transfer"):
            Self.role = "member"; body = #"{"status":"transferred"}"#
        case ("DELETE", "/api/v1/family"): Self.hasFamily = false; status = 202; body = #"{"status":"dissolving"}"#
        case ("POST", "/api/v1/family/leave") where Self.refuseLeave:
            status = 503; body = #"{"error":{"code":"family_unavailable","message":"Try later.","retryable":true}}"#
        case ("POST", "/api/v1/family/leave"): Self.hasFamily = false; Self.gate = false; body = #"{"status":"left"}"#
        case ("POST", "/api/v1/family/members") where owner == id:
            status = 201
            body = #"{"member":{"id":"invite-bob","status":"pending","role":"member","person":{"userId":"u2","name":"Bob","self":false}}}"#
        case ("GET", "/api/v1/family/members") where Self.refuseMembers:
            status = 503; body = #"{"error":{"code":"family_unavailable","message":"Try later.","retryable":true}}"#
        case ("GET", "/api/v1/family/members") where owner == Self.otherID:
            let mei = #"{"id":"m-mei","status":"active","role":"owner","person":{"userId":"u9","name":"Mei","imageUrl":null,"self":false},"contact":null,"invitedAt":null,"joinedAt":"2026-11-12T10:00:00Z","expiresAt":null}"#
            let ada = #"{"id":"m-ada-grandmas","status":"active","role":"member","person":{"userId":"u1","name":"Ada","imageUrl":null,"self":true},"contact":null,"invitedAt":null,"joinedAt":"2026-11-12T11:00:00Z","expiresAt":null}"#
            body = #"{"members":[\#(mei),\#(ada)]}"#
        case ("GET", "/api/v1/family/members"):
            var members = [#"{"id":"m-ada","status":"active","role":"owner","person":{"userId":"u1","name":"Ada","imageUrl":null,"self":true},"contact":null,"invitedAt":null,"joinedAt":"2026-11-11T10:00:00Z","expiresAt":null}"#]
            if Self.hasSecondMember {
                members.append(#"{"id":"m-bob","status":"active","role":"member","person":{"userId":"u2","name":"Bob","imageUrl":null,"self":false},"contact":"bo•••@example.com","invitedAt":"2026-11-11T10:00:00Z","joinedAt":"2026-11-11T11:00:00Z","expiresAt":null}"#)
            }
            if Self.hasPendingMembers {
                members.append(#"{"id":"i-cat","status":"pending","role":"member","person":null,"contact":"ca•••@example.com","invitedAt":"2026-11-11T10:00:00Z","joinedAt":null,"expiresAt":"2026-11-25T10:00:00Z"}"#)
                members.append(#"{"id":"i-cod","status":"pending","role":"member","person":null,"contact":null,"invitedAt":"2026-11-12T10:00:00Z","joinedAt":null,"expiresAt":"2026-11-25T10:00:00Z"}"#)
            }
            body = #"{"members":[\#(members.joined(separator: ","))]}"#
        case ("PUT", "/api/v1/family/locations/sharing"):
            let input = (try? JSONSerialization.jsonObject(with: data)) as? [String: Bool]
            Self.sharesLocation = input?["sharing"] == true
            body = #"{"sharing":\#(Self.sharesLocation)}"#
        case ("POST", "/api/v1/family/codes/check"):
            body = #"{"invite":{"family":{"name":"The Smiths","people":[{"name":"Ada","imageUrl":null}]},"from":{"userId":"u1","name":"Ada","imageUrl":null,"self":false},"expiresAt":"2026-11-25T10:00:00Z"}}"#
        case ("POST", "/api/v1/family/codes/redeem"): Self.gate = true; Self.hasFamily = true; body = #"{"family":\#(family)}"#
        case ("DELETE", _) where path.hasPrefix("/api/v1/family/members/"): body = #"{"status":"removed"}"#
        case ("GET", "/api/v1/family/invites"): body = #"{"invites":[]}"#
        case ("GET", "/api/v1/read-state"):
            Self.readStateOwners.append(request.value(forHTTPHeaderField: "Impo-Owner"))
            let personal = request.value(forHTTPHeaderField: "Impo-Owner") == nil
            let sessions = #"[{"sessionId":"c-personal","ownerId":"u1","taskId":null,"lastReadSeq":0,"unread":true,"unreadCount":3},{"sessionId":"c-family","ownerId":"\#(Self.familyID)","taskId":null,"lastReadSeq":0,"unread":true,"unreadCount":7}]"#
            body = #"{"mainChat":{"conversationId":"\#(personal ? "c-personal" : "c-family")","lastReadSequence":0,"hasUnread":true},"today":{"lastReadAt":null,"lastReadBriefId":null,"hasUnread":\#(!personal)},"spaces":[{"ownerId":"u1","chatUnread":3,"todayNew":false},{"ownerId":"\#(Self.familyID)","chatUnread":7,"todayNew":true}],"sessions":\#(sessions),"appBadge":10}"#
        default: status = 404; body = #"{"error":{"code":"not_found","message":"Not here.","retryable":false}}"#
        }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: request.url!, statusCode: status, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}

}

/// The Location tab's day (contracts/family-everyday.md, Map, In the iOS app): stays from the trails and how they read.
final class FamilyDayPlacesTests: XCTestCase {
    private let now = Calendar.current.date(bySettingHour: 15, minute: 0, second: 0, of: Date(timeIntervalSince1970: 1_763_600_000))!
    private let home = (39.99, 116.39), gym = (40.0, 116.39), school = (39.99, 116.41)
    /// About 140 m north per step.
    private let north = 0.00126
    private func point(_ minutesAgo: Double, _ place: String?, _ at: (Double, Double)) -> FamilyLocation {
        FamilyLocation(latitude: at.0, longitude: at.1, accuracy: 10, at: FamilyDates.string(now.addingTimeInterval(-minutesAgo * 60)), place: place)
    }
    private func trail(_ person: FamilyPerson, _ points: [FamilyLocation], sharing: Bool = true) -> FamilyTrail {
        FamilyTrail(person: person, sharing: sharing, from: FamilyDates.string(now.addingTimeInterval(-86_400)), to: FamilyDates.string(now), points: points)
    }
    private let lin = FamilyPerson(userId: "u1", name: "Lin Chen", isSelf: true), leo = FamilyPerson(userId: "u2", name: "Leo Chen")

    func testStaysJoinNearbyPointsAndKeepOnlyThoseReachingToday() throws {
        let sinceMidnight = now.timeIntervalSince(Calendar.current.startOfDay(for: now)) / 60
        let lins = trail(lin, [point(sinceMidnight + 120, "Home", home), point(sinceMidnight + 60, nil, home), point(sinceMidnight + 30, "Gym", gym),
                               point(sinceMidnight - 30, "Home", home), point(300, nil, home), point(200, "School", school), point(5, nil, school)])
        let stops = FamilyDayPlaces.stops(lins, now: now)
        XCTAssertEqual(stops.map(\.place), ["Home", "School"], "the gym was yesterday; unnamed points join the stay where they are")
        XCTAssertEqual(stops.first?.end, now.addingTimeInterval(-300 * 60))
        XCTAssertEqual(stops.last?.end, now.addingTimeInterval(-5 * 60))
        XCTAssertEqual(FamilyDayPlaces.stops(trail(lin, lins.points, sharing: false), now: now), [], "nothing while sharing is off")
        XCTAssertEqual(FamilyDayPlaces.stops(trail(lin, [point(90, nil, home), point(60, "Park", home)]), now: now).map(\.place), ["Park"],
                       "a stay is named by its first named point")
        XCTAssertEqual(FamilyDayPlaces.stops(trail(lin, [point(90, nil, gym), point(60, "Park", home)]), now: now).map(\.place), ["Park"],
                       "a stay nobody named is left out")
        XCTAssertEqual(FamilyDayPlaces.stops(trail(lin, [point(30, "Home", home), point(28, "Bridge", gym), point(26, "School", school)]), now: now)
            .map(\.place), ["Home", "School"], "a lone point minutes from the points around it is on the way")

        let places = FamilyDayPlaces.today([lins, trail(leo, [point(400, "School", school), point(380, nil, school)])], now: now)
        XCTAssertEqual(places.map(\.place), ["School", "Home"], "the most recent first")
        XCTAssertEqual(places.first?.visits.map(\.person.name), ["Lin Chen", "Leo Chen"])
        let visits = FamilyMapText.visits(try XCTUnwrap(places.first).visits, now: now)
        XCTAssertTrue(visits.hasPrefix("You since "), visits)
        XCTAssertTrue(visits.contains(" · Leo "), visits)
    }

    func testTheRowsSinceIsTheStartOfTheLatestStay() {
        let base = home, step1 = (home.0 + north, home.1), step2 = (home.0 + 2 * north, home.1)
        // 140 m apart each: the first two are one stay, and the latest point is near the second.
        let points = [point(120, "Alamo Square", base), point(60, "Alamo Square", step1), point(10, "Fillmore St", step2)]
        let stops = FamilyDayPlaces.stops(trail(leo, points), now: now)
        XCTAssertEqual(stops.map(\.place), ["Alamo Square", "Fillmore St"])
        XCTAssertEqual(stops.last?.start, now.addingTimeInterval(-60 * 60), "the latest stay takes the near point from the one before")
        XCTAssertEqual(stops.first?.end, now.addingTimeInterval(-60 * 60))
        XCTAssertEqual(FamilyDayPlaces.since(trail(leo, points), latest: points[2]), stops.last?.start)
        XCTAssertEqual(FamilyDayPlaces.since(trail(leo, points), latest: point(1, "Fillmore St", step2)), stops.last?.start,
                       "a latest point newer than the trail joins it")
        XCTAssertEqual(FamilyDayPlaces.since(trail(leo, [point(120, "Alamo Square", base), point(60, "Alamo Square", base)]),
                                             latest: point(1, nil, base)), now.addingTimeInterval(-120 * 60), "the whole stay")
        XCTAssertEqual(FamilyDayPlaces.since(trail(leo, [point(60, nil, base)]), latest: point(1, nil, base)),
                       now.addingTimeInterval(-60 * 60), "no name yet: the distance rule alone")
    }

    func testTimesSayTheDayWhenItIsNotToday() {
        let time = Date.FormatStyle(date: .omitted, time: .shortened)
        let morning = now.addingTimeInterval(-6 * 3600), yesterday = now.addingTimeInterval(-20 * 3600)
        XCTAssertEqual(FamilyMapText.span(morning, now.addingTimeInterval(-10 * 60), now: now), "since \(morning.formatted(time))")
        XCTAssertEqual(FamilyMapText.span(morning, now.addingTimeInterval(-2 * 3600), now: now),
                       "\(morning.formatted(time))–\(now.addingTimeInterval(-2 * 3600).formatted(time))")
        XCTAssertEqual(FamilyMapText.span(yesterday, morning, now: now), "yesterday \(yesterday.formatted(time))–\(morning.formatted(time))")
        XCTAssertEqual(FamilyMapText.since(morning, now: now), "Since \(morning.formatted(time))")
        XCTAssertTrue(FamilyMapText.since(yesterday, now: now).hasPrefix("Since \(yesterday.formatted(.dateTime.weekday(.abbreviated))) "))
    }
}
