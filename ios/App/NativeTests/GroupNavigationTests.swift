import InstantClient
import SwiftUI
import XCTest
@testable import Instant

final class GroupNavigationTests: XCTestCase {
    func testASceneSetupKeepsTheChosenPartsAndEncodesThem() throws {
        let template = try JSONDecoder().decode(GroupTemplate.self, from: Data("""
            {
              "id": "game-night",
              "name": "Game night",
              "description": "Organize a shared game.",
              "icon": "users",
              "instructions": "Keep track of scores.",
              "skills": [
                {"id":"scores","file":"Scores.md","command":"/scores","description":"Keep score."},
                {"id":"schedule","file":"Schedule.md","command":"/schedule","description":"Pick a date."}
              ],
              "googleDrive": true,
              "picture": {"sticker":"noto/1f3b2","background":"purple"},
              "names": ["Friday games", "Board game club"],
              "connectors": ["googledrive"],
              "schedules": [
                {"id":"remind","title":"Game reminder","goal":"Remind everyone.","action":"notify",
                 "schedule":{"frequency":"weekly","time":"19:00","weekdays":[5]}}
              ]
            }
            """.utf8))
        var draft = GroupSetupDraft()
        draft.choose(template)
        XCTAssertEqual(draft.name, "Friday games")
        XCTAssertEqual(draft.picture, GroupPicture(sticker: "noto/1f3b2", background: "purple"))
        XCTAssertEqual(draft.skills, ["scores", "schedule"])
        draft.skills.remove("schedule")
        draft.schedules.remove("remind")
        let input = try XCTUnwrap(draft.input(requestID: "request", name: nil, picture: .some(draft.picture)))
        XCTAssertEqual(input.template, "game-night")
        XCTAssertTrue(input.personality)
        XCTAssertEqual(input.skills, ["scores"])
        XCTAssertEqual(input.schedules, [])
        XCTAssertNil(input.name)
        guard case .object(let body) = input.json else { return XCTFail("not an object") }
        XCTAssertEqual(body["picture"], .object(["sticker": .string("noto/1f3b2"), "background": .string("purple")]))
    }

    func testANewCircleTakesItsSceneNameUntilOneIsTyped() {
        var draft = GroupCreationDraft()
        XCTAssertEqual(draft.scene, .blank)
        XCTAssertEqual(draft.name, CircleScene.blank.name)
        draft.scene = .trip
        XCTAssertEqual(draft.name, CircleScene.trip.name)
        draft.typedName = "  Kyoto  "
        draft.scene = .couple
        XCTAssertEqual(draft.name, "Kyoto", "a typed name stays when the scene changes")
        draft.typedName = "   "
        XCTAssertEqual(draft.name, CircleScene.couple.name)
        draft.typedName = String(repeating: "a", count: FamilyRules.nameLimit + 5)
        XCTAssertEqual(draft.name?.count, FamilyRules.nameLimit)
    }

    func testEveryCircleSceneHasItsWordsAndItsOwnPicture() {
        XCTAssertEqual(CircleScene.allCases.count, 15)
        XCTAssertEqual(Set(CircleScene.Section.allCases.flatMap(\.scenes)), Set(CircleScene.allCases).subtracting([.blank]))
        XCTAssertEqual(Set(CircleScene.allCases.compactMap(\.picture)).count, 14)
        for scene in CircleScene.allCases {
            for words in [scene.name, scene.detail, scene.help] + scene.openers { XCTAssertFalse(words.hasPrefix("circleScene."), words) }
            XCTAssertNotNil(FamilyRules.validName(scene.name))
            XCTAssertEqual(Set(scene.openers).count, 3)
            if let picture = scene.picture { XCTAssertEqual(CircleScene(picture: picture), scene) }
        }
    }

    func testAnOlderTemplateCatalogStillDecodes() throws {
        let template = try JSONDecoder().decode(GroupTemplate.self, from: Data("""
            {"id":"trip","name":"Trip","description":"Plan it.","icon":"luggage","instructions":"Plan.","skills":[],"googleDrive":false}
            """.utf8))
        XCTAssertNil(template.picture)
        XCTAssertEqual(template.schedules, [])
        XCTAssertEqual(template.names, [])
    }

    func testPersonalityChoiceAddsAndRemovesOnlyItsSentence() {
        let sentence = "Be warm and encouraging."
        let text = "Call me boss.\n"
        XCTAssertEqual(PersonalityDraft.toggling(sentence, in: text), text + sentence)
        XCTAssertEqual(PersonalityDraft.toggling(sentence, in: sentence + "\nCall me boss.\n" + sentence), "Call me boss.")
        XCTAssertEqual(PersonalityDraft.toggling(sentence, in: sentence + "\n" + sentence + " Call me boss."), " Call me boss.")
    }

    func testGroupListSyncStatusPrefersDisconnectionAndOnlyShowsDelayedSyncs() {
        func status(live: Bool = true, network: Bool? = true, account: Bool? = true, showSync: Bool = false) -> GroupListSyncStatus {
            GroupListSyncStatus.of(live: live, networkAvailable: network, accountConnectionAvailable: account, showSync: showSync)
        }

        XCTAssertEqual(status(), .idle)
        XCTAssertEqual(status(network: nil, account: nil), .idle)
        XCTAssertEqual(status(showSync: true), .receiving)
        XCTAssertEqual(status(account: nil, showSync: true), .receiving)
        XCTAssertEqual(status(network: false, showSync: true), .notConnected)
        XCTAssertEqual(status(account: false), .notConnected)
        XCTAssertEqual(status(account: false, showSync: true), .notConnected)
        XCTAssertEqual(status(live: false, network: false, account: false), .idle)
    }

    func testCatchUpSyncFreshnessAndPillTiming() {
        let start = ContinuousClock.now
        let show = start + .milliseconds(600)
        let hide = show + .seconds(1)
        var freshness = MainChatSyncFreshness()
        var timing = CatchUpSyncTiming()

        XCTAssertTrue(freshness.needsCatchUp(at: start))
        XCTAssertEqual(timing.update(startedAt: start, now: show - .milliseconds(1)), show)
        XCTAssertNil(timing.shownAt)
        XCTAssertNil(timing.update(startedAt: nil, now: show - .milliseconds(1)))
        XCTAssertNil(timing.shownAt)

        XCTAssertNil(timing.update(startedAt: start, now: show))
        XCTAssertEqual(timing.shownAt, show)
        let end = show + .milliseconds(100)
        freshness.succeeded(startedAt: start, endedAt: end)
        XCTAssertFalse(freshness.needsCatchUp(at: end))
        XCTAssertEqual(timing.update(startedAt: nil, now: end), hide)
        XCTAssertEqual(timing.shownAt, show)
        XCTAssertNil(timing.update(startedAt: nil, now: hide))
        XCTAssertNil(timing.shownAt)

        XCTAssertFalse(freshness.needsCatchUp(at: end + .seconds(299)))
        XCTAssertTrue(freshness.needsCatchUp(at: end + .seconds(300)))

        let offline = end + .seconds(2)
        freshness.interrupted(at: offline)
        freshness.succeeded(startedAt: end, endedAt: offline + .seconds(1))
        let resumed = offline + .seconds(2)
        XCTAssertTrue(freshness.needsCatchUp(at: resumed))
        freshness.succeeded(startedAt: resumed, endedAt: resumed + .seconds(1))
        XCTAssertFalse(freshness.needsCatchUp(at: resumed + .seconds(2)))
        freshness.interrupted(at: resumed + .seconds(3))
        XCTAssertTrue(freshness.needsCatchUp(at: resumed + .seconds(4)))
    }

    func testPersonalAndCircleUseTheSameChatRootWithAnOptionalDetailsPage() {
        for owner in [nil, "group"] as [String?] {
            let root = GroupRoute.path(owner: owner)
            XCTAssertEqual(root, [.entry(for: owner)])
            for tab in GroupTab.tabs(inFamily: owner != nil) {
                let path = GroupRoute.path(owner: owner, tab: tab)
                XCTAssertEqual(path, root + [.details])
                XCTAssertEqual(IPadNavigationState.pageBack(from: GroupBackState(path: path, split: true)), root)
            }
        }
        for tab in [GroupTab.members, .locations, .toymix] {
            XCTAssertEqual(GroupRoute.path(owner: nil, tab: tab), GroupRoute.path(owner: nil))
        }
        XCTAssertEqual(GroupRoute.path(owner: "group", tab: .rewind), GroupRoute.path(owner: "group"))
    }

    func testStatusNeverShowsOnlineWhenOfflineOrPending() {
        XCTAssertEqual(ChatAgentStatus.current(connected: false, access: .available, working: true), .disconnected)
        XCTAssertEqual(ChatAgentStatus.current(connected: true, access: .inviteRequired, working: false), .unavailable)
        XCTAssertEqual(ChatAgentStatus.current(connected: nil, access: .available, working: false), .unknown)
        XCTAssertEqual(ChatAgentStatus.current(connected: true, access: .available, working: true), .working)
        XCTAssertEqual(ChatAgentStatus.current(connected: true, access: .available, working: false), .ready)
    }

    func testCircleBoostOpensDirectlyAndReturnsToTheSameConversation() {
        let root = GroupRoute.path(owner: "circle")
        XCTAssertTrue(GroupRoute.canPush(.boost, from: root, owner: "circle", tab: .chat))
        XCTAssertFalse(GroupRoute.canPush(.boost, from: root, owner: "other", tab: .chat))
        XCTAssertFalse(GroupRoute.canPush(.boost, from: GroupRoute.path(owner: nil), owner: nil, tab: .chat))
        let boost = GroupRoute.path(owner: "circle", page: .boost)
        XCTAssertEqual(boost, root + [.boost])
        XCTAssertEqual(IPadNavigationState.pageBack(from: GroupBackState(path: boost, split: true)), root)
        let settings = GroupRoute.path(owner: "circle", tab: .tasks)
        XCTAssertEqual(settings, root + [.details])
        XCTAssertTrue(GroupRoute.canPush(.boost, from: settings, owner: "circle", tab: .tasks))
    }

    func testGroupAgentIntroAppearsOnlyInAnUnlockedGroupChat() {
        let visit = GroupAgentIntroVisit()
        XCTAssertTrue(visit.shouldShow(seen: false, inGroupChat: true, access: .available))
        XCTAssertFalse(visit.shouldShow(seen: true, inGroupChat: true, access: .available))
        XCTAssertFalse(visit.shouldShow(seen: false, inGroupChat: false, access: .available))
        XCTAssertFalse(visit.shouldShow(seen: false, inGroupChat: true, access: GroupWorkAccess(role: "owner", activeCount: 1)))
    }

    func testAcknowledgingGroupAgentIntroSuppressesHintUntilNextVisit() {
        var visit = GroupAgentIntroVisit()
        var seen = false
        visit.acknowledge(seen: &seen)
        XCTAssertTrue(seen)
        XCTAssertFalse(visit.shouldShow(seen: seen, inGroupChat: true, access: .available))
        XCTAssertFalse(visit.allowsHintAfterTurningOn(seen: &seen))
        visit = GroupAgentIntroVisit()
        XCTAssertFalse(visit.shouldShow(seen: seen, inGroupChat: true, access: .available))
        XCTAssertTrue(visit.allowsHintAfterTurningOn(seen: &seen))
    }

    func testTurningOnAskImpoCompletesUnseenIntroAndSkipsHint() {
        var visit = GroupAgentIntroVisit()
        var seen = false
        XCTAssertFalse(visit.allowsHintAfterTurningOn(seen: &seen))
        XCTAssertTrue(seen)
        XCTAssertFalse(visit.shouldShow(seen: seen, inGroupChat: true, access: .available))
        XCTAssertFalse(visit.allowsHintAfterTurningOn(seen: &seen))
    }

    func testAskImpoStartsOffAndOneShotDoesNotChangeTheSwitch() {
        let now = Date(timeIntervalSince1970: 1_000)
        var state = GroupAskAgentState()
        XCTAssertFalse(state.addressesAgent(now: now))
        XCTAssertTrue(state.addressesAgent(once: true, now: now))
        state.sent(now: now)
        XCTAssertFalse(state.isOn)
        state.set(true, now: now)
        XCTAssertTrue(state.addressesAgent(once: true, now: now))
        state.sent(now: now)
        XCTAssertTrue(state.addressesAgent(now: now))
        state.set(false, now: now)
        XCTAssertFalse(state.addressesAgent(now: now))
    }

    func testPersonalComposerUsesAgentStyleWhileAnUnsummonedGroupStaysPlain() {
        XCTAssertTrue(MainChatComposerMode(inGroup: false).usesAgentStyle(summoned: false))
        XCTAssertFalse(MainChatComposerMode(inGroup: true).usesAgentStyle(summoned: false))
    }

    func testComposerSummonMarkMapsEachStateAndAccessibilityValue() {
        let group = MainChatComposerMode(inGroup: true)
        let off = group.summonMarkState(summoned: false)
        let on = group.summonMarkState(summoned: true)
        let fixed = MainChatComposerMode(inGroup: false).summonMarkState(summoned: false)

        XCTAssertEqual(off, .off)
        XCTAssertEqual(on, .on)
        XCTAssertEqual(fixed, .personal)
        XCTAssertEqual(off.accessibilityValue?.key, "summon.accessibility.off")
        XCTAssertEqual(on.accessibilityValue?.key, "summon.accessibility.on")
        XCTAssertNil(fixed.accessibilityValue)
    }

    func testOwnerAloneSummonsImpoOnlyWhenTheSwitchIsOn() {
        let solo = GroupWorkAccess(role: "owner", activeCount: 1)
        XCTAssertTrue(solo.invitesFirstMember)
        var state = GroupAskAgentState()
        XCTAssertFalse(state.addressesAgent())
        XCTAssertEqual(GroupAskAgentState.route(family: true, explicit: state.addressesAgent(), text: "Hello", hasGadget: false), .members)
        state.set(true)
        let route = GroupAskAgentState.route(family: true, explicit: state.addressesAgent(), text: "Hello", hasGadget: false)
        XCTAssertEqual(route, .familyAskAgent)
        XCTAssertEqual(route.addressedTo, "agent")
        XCTAssertFalse(solo.allowsWork)
    }

    func testUnknownMemberCountOrRoleDoesNotAskForAnInvite() {
        for access in [GroupWorkAccess(role: "owner", activeCount: nil), GroupWorkAccess(role: nil, activeCount: 1)] {
            XCTAssertFalse(access.invitesFirstMember)
        }
    }

    func testSendingExtendsAskImpoAndInactivityExpiresIt() {
        let now = Date(timeIntervalSince1970: 1_000)
        var state = GroupAskAgentState()
        state.set(true, now: now)
        state.sent(now: now.addingTimeInterval(300))
        XCTAssertEqual(state.deadline, now.addingTimeInterval(900))
        XCTAssertTrue(state.addressesAgent(now: now.addingTimeInterval(899)))
        XCTAssertFalse(state.addressesAgent(now: now.addingTimeInterval(900)))
        XCTAssertNil(state.deadline)
    }

    func testAskImpoExpiresAfterTheConfiguredIdleIntervalWithoutSending() {
        let now = Date(timeIntervalSince1970: 1_000)
        var state = GroupAskAgentState(idleTimeout: 10)
        state.set(true, now: now)
        state.expire(now: now.addingTimeInterval(9))
        XCTAssertTrue(state.isOn)
        state.expire(now: now.addingTimeInterval(10))
        XCTAssertFalse(state.isOn)
    }

    func testAskImpoSurvivesNavigationWithinTheGroupAndResetsOnLeave() {
        let entry = GroupRoute.entry(for: "group")
        var state = GroupAskAgentState()
        state.set(true)
        state.changeGroup(from: entry, to: entry)
        XCTAssertTrue(state.isOn)
        state.changeGroup(from: entry, to: nil)
        state.changeGroup(from: nil, to: entry)
        XCTAssertFalse(state.isOn)
        state.set(true)
        state.changeGroup(from: entry, to: .entry(for: "other"))
        XCTAssertFalse(state.isOn)
    }

    func testAskImpoRoutesWithoutEditingAReplyOrPersonMention() {
        let draft = replyDraft(quote: "@impo had an idea", draft: "What about Friday, @Mia?")
        XCTAssertEqual(QuotedDraft(draft).body, "What about Friday, @Mia?")
        XCTAssertEqual(GroupAskAgentState.route(family: true, explicit: true, text: draft, hasGadget: false), .familyAskAgent)
        XCTAssertEqual(GroupAskAgentState.route(family: true, explicit: false, text: draft, hasGadget: false), .members)
        XCTAssertEqual(GroupAskAgentState.route(family: true, explicit: false, text: "@impo What about Friday?", hasGadget: false), .familyAgent)
        XCTAssertEqual(GroupAskAgentState.route(family: true, explicit: false, text: "Turn the light on", hasGadget: true), .familyAgent)
        XCTAssertEqual(GroupAskAgentState.route(family: false, explicit: false, text: draft, hasGadget: false), .agent)
    }

    func testQuestionBadgesUseHistory() throws {
        let history = try JSONDecoder().decode(ConversationMessage.self, from: Data("""
        {"id":"question","role":"user","sequence":1,"status":"completed","text":"What about Friday?","addressedTo":"agent"}
        """.utf8))
        let question = ChatMessage(StoreMessage(history))
        let legacy = ChatMessage(id: "legacy", role: "user", text: "@ENO Saturday?", sequence: 3)
        let member = ChatMessage(id: "member", role: "user", text: "> @impo Saturday?\n\nSounds good", sequence: 4)
        XCTAssertTrue(question.isAgentQuestion)
        XCTAssertTrue(legacy.isAgentQuestion)
        XCTAssertFalse(member.isAgentQuestion)
    }

    func testReplyQuotesAKnownQuestionOnlyWhenAnOutgoingRowSeparatesThem() throws {
        var question = ChatMessage(id: "question", role: "user", text: "> Dinner?\n\nWhat about Friday?", sequence: 4)
        question.addressedTo = "agent"
        let outgoing = ChatMessage(id: "local", role: "user", text: "See you there")
        let reply = ChatMessage(id: "reply", role: "assistant", text: "Friday works", sequence: 5)
        XCTAssertTrue(GroupAskAgentState.replyQuestions(in: [question, reply]).isEmpty)
        XCTAssertTrue(GroupAskAgentState.replyQuestions(in: [reply]).isEmpty)
        XCTAssertTrue(GroupAskAgentState.replyQuestions(in: [outgoing, reply]).isEmpty)
        XCTAssertEqual(GroupAskAgentState.replyQuestions(in: [question, outgoing, reply]), ["reply": "What about Friday?"])
        let result = ChatMessage(try JSONDecoder().decode(ConversationMessage.self, from: Data("""
        {"id":"posted","role":"assistant","sequence":5,"status":"completed","text":"Report",
         "parts":[{"type":"data-impo-task-result","data":{"taskId":"\(UUID().uuidString)","title":"Evening"}}]}
        """.utf8)))
        XCTAssertNotNil(result.taskResult)
        XCTAssertTrue(GroupAskAgentState.replyQuestions(in: [question, outgoing, result]).isEmpty)
        XCTAssertFalse(ReplyParts.offersMainChatLinks(result))
        XCTAssertNil(ReplyParts.oneShotMessageID(in: [reply, result], running: false))
        XCTAssertEqual(ConversationUnreadMessages([reply, result], othersCount: true).agentReplies, ["reply"])

        question.sequence = 3
        XCTAssertTrue(GroupAskAgentState.replyQuestions(in: [question, outgoing, reply]).isEmpty)
    }

    func testAGroupStartedWithSomeoneIsNamedAfterBothPeopleWithinTheLimit() {
        XCTAssertEqual(PersonCardText.groupName("Ann", "Bo"), String(localized: "\("Ann") & \("Bo")"))
        XCTAssertEqual(PersonCardText.groupName(String(repeating: "x", count: 80), "Bo"), "Bo")
        XCTAssertEqual(PersonCardText.groupName("Ann", String(repeating: "y", count: 80)).count, FamilyRules.nameLimit)
    }

    func testCircleMembersKeepManagementAndFilesOwnPhotosAndLinks() {
        let path = GroupRoute.path(owner: "group", tab: .members)
        for route in [GroupRoute.create, .boost] {
            XCTAssertTrue(GroupRoute.canPush(route, from: path, owner: "group", tab: .members))
            XCTAssertEqual(IPadNavigationState.pageBack(from: GroupBackState(path: path + [route], split: true)), path)
        }
        for route in [GroupRoute.sharedLinks, .model, .photos] {
            XCTAssertFalse(GroupRoute.canPush(route, from: path, owner: "group", tab: .members))
        }
        XCTAssertEqual(GroupRoute.path(owner: "group", tab: .locations), [.group("group"), .details])
        XCTAssertTrue(GroupRoute.canPush(.photos, from: path, owner: "group", tab: .files))
        XCTAssertTrue(GroupRoute.canPush(.sharedLinks, from: path, owner: "group", tab: .files))
        XCTAssertFalse(GroupRoute.canPush(.sharedLinks, from: path, owner: "other", tab: .files))
        XCTAssertFalse(GroupRoute.canPush(.sharedLinks, from: GroupRoute.path(owner: nil, tab: .files), owner: nil, tab: .files))
    }

    func testAgentSettingsOpenEditorsInTheCurrentSpace() {
        let group = GroupRoute.path(owner: "group", tab: .agent)
        let personal = GroupRoute.path(owner: nil, tab: .agent)
        for route in [GroupRoute.memory, .model, .instructions, .connections, .browser, .logins, .usage] {
            XCTAssertTrue(GroupRoute.canPush(route, from: group, owner: "group", tab: .agent))
            XCTAssertTrue(GroupRoute.canPush(route, from: personal, owner: nil, tab: .agent))
        }
        XCTAssertTrue(GroupRoute.canPush(.sharedLinks, from: personal, owner: nil, tab: .agent))
        XCTAssertFalse(GroupRoute.canPush(.sharedLinks, from: group, owner: "group", tab: .agent))
        XCTAssertFalse(GroupRoute.canPush(.model, from: group + [.memory], owner: "group", tab: .agent))
    }

    func testTextInvitationAddressesOnlyOneExplicitPhone() {
        let phone = InviteCandidate.typed(.phone("+14155550101"))
        let other = InviteCandidate.typed(.phone("+14155550102"))
        let email = InviteCandidate.typed(.email("a@example.org"))
        XCTAssertNil(InviteText.recipient(typed: nil, query: "", selection: []))
        XCTAssertNil(InviteText.recipient(typed: nil, query: "Ada", selection: [phone]))
        XCTAssertNil(InviteText.recipient(typed: email, query: "a@example.org", selection: [phone]))
        XCTAssertNil(InviteText.recipient(typed: nil, query: "", selection: [phone, other]))
        XCTAssertEqual(InviteText.recipient(typed: phone, query: "+14155550101", selection: [other]), "+14155550101")
        XCTAssertEqual(InviteText.recipient(typed: nil, query: "", selection: [phone]), "+14155550101")
    }

    func testTextAndCopyUseTheSameInvite() {
        let code = GroupCode(value: "ABCD-EF23", link: "https://impo.ai/join/ABCD-EF23", expiresAt: "2027-12-10T10:00:00Z")
        let body = InviteText.short(group: "The Lins", code: code)
        XCTAssertTrue(body.contains(code.link))
        XCTAssertTrue(body.replacingOccurrences(of: code.link, with: "").contains(code.value))
        XCTAssertEqual(FamilyEverydayRules.copiedInvite(body), code.value)
    }

    func testKeptInviteCodeIsScopedExpiresAndSurvivesAStaleRefresh() throws {
        let scope = UUID().uuidString + "|owner:group"
        defer { ConversationStore.dropKept(scope: scope) }
        let now = Date()
        let older = GroupCode(value: "ABCD-EF23", link: "https://impo.ai/join/ABCD-EF23",
                              expiresAt: now.addingTimeInterval(600).ISO8601Format())
        let newer = GroupCode(value: "EF23-ABCD", link: "https://impo.ai/join/EF23-ABCD",
                              expiresAt: now.addingTimeInterval(1200).ISO8601Format())
        let mismatched = GroupCode(value: older.value, link: newer.link, expiresAt: older.expiresAt)
        XCTAssertFalse(KeptInviteCode.isCurrent(mismatched, at: now))
        XCTAssertEqual(KeptInviteCode.keep(older, scope: scope), older)
        XCTAssertEqual(KeptInviteCode.keep(newer, scope: scope), newer)
        XCTAssertEqual(KeptInviteCode.keep(older, scope: scope), newer)
        XCTAssertEqual(KeptInviteCode.read(scope, at: now), newer)
        XCTAssertNil(KeptInviteCode.read(scope + "2", at: now))
        XCTAssertNil(KeptInviteCode.read(scope, at: now.addingTimeInterval(1200)))
    }

    @MainActor func testKeptSpaceListsOpenImmediatelyAndFollowTheOwnerAndAccount() throws {
        let account = UUID().uuidString, scope = account + "|owner:group"
        defer { ConversationStore.dropKept(scope: scope) }
        let task = task("Group task", "completed", at: Date())
        let schedule = try trigger("Group trigger")
        let gadget = try JSONDecoder().decode(Gadget.self, from: Data(#"{"pairingId":"p1","nodeId":"n1","name":"Group gadget","online":true,"share":{"role":"member","owner":{"name":"Rae"},"membershipId":"m1"}}"#.utf8))
        let memory = try JSONDecoder().decode(MemorySummary.self, from: Data(#"{"total":2,"categories":{"people":2}}"#.utf8))
        ConversationStore.keep([task], named: "tasks", scope: scope)
        ConversationStore.keep([schedule], named: "triggers", scope: scope)
        ConversationStore.keep([gadget], named: "gadgets", scope: scope)
        ConversationStore.keep(TodayModel.KeptFeed(briefs: TodayPreview.briefs, cursor: "next"), named: "moments", scope: scope)
        ConversationStore.keep(MemoriesModel.KeptMemories(summary: memory, pages: [:], cursors: [:]), named: "memories", scope: scope)

        let tasks = ConversationsModel(), gadgets = GadgetsModel(), today = TodayModel(), memories = MemoriesModel()
        func configure(_ scope: String?) {
            tasks.configure(scope: scope); gadgets.configure(scope: scope)
            today.configure(scope: scope, client: nil); memories.configure(scope: scope, client: nil)
        }

        configure(scope)
        XCTAssertEqual(tasks.tasks, [task])
        XCTAssertEqual(tasks.schedules, [schedule])
        XCTAssertEqual(gadgets.gadgets, [gadget])
        XCTAssertEqual(today.briefs, TodayPreview.briefs)
        XCTAssertTrue(today.hasMore)
        XCTAssertEqual(memories.summary, memory)

        for other in [account + "|owner:another", "another|" + scope, nil] {
            configure(other)
            XCTAssertTrue(tasks.tasks.isEmpty)
            XCTAssertTrue(tasks.schedules.isEmpty)
            XCTAssertTrue(gadgets.gadgets.isEmpty)
            XCTAssertTrue(today.briefs.isEmpty)
            XCTAssertNil(memories.summary)
        }
        configure(scope)
        XCTAssertEqual(tasks.tasks, [task])
        XCTAssertEqual(today.briefs, TodayPreview.briefs)
    }

    func testFirstInviteRequiresAKnownPersonalOnlyListAndPermissionToCreate() {
        let personal = ShareSpaceRules.spaces(personal: true, families: [], activeOwner: nil)
        let groups = ShareSpaceRules.spaces(personal: true, families: [("group", "The Smiths")], activeOwner: nil)
        XCTAssertTrue(GroupListRules.showsInvite(personal, known: true, canCreate: true))
        XCTAssertFalse(GroupListRules.showsInvite(personal, known: false, canCreate: true))
        XCTAssertFalse(GroupListRules.showsInvite(personal, known: true, canCreate: false))
        XCTAssertFalse(GroupListRules.showsInvite(groups, known: true, canCreate: true))
        XCTAssertFalse(GroupListRules.showsInvite([], known: true, canCreate: true))
    }

    @MainActor
    func testSaveFeedbackClearsOnAnEditAndSurvivesAnIdenticalValue() {
        var draft = "Original"
        var feedback: SettingsSaveFeedback? = .saved
        let status = Binding(get: { feedback }, set: { feedback = $0 })
        let field = status.clearingOnEdit(Binding(get: { draft }, set: { draft = $0 }))
        field.wrappedValue = "Original"
        XCTAssertEqual(feedback, .saved)
        field.wrappedValue = "Edited"
        XCTAssertEqual(draft, "Edited")
        XCTAssertNil(feedback)
        feedback = .error("Retry")
        field.wrappedValue = "Edit again"
        XCTAssertNil(feedback)
    }

    func testCircleSettingsStartWithMembersAndLocationsAndEndWithToymix() {
        XCTAssertEqual(GroupTab.tabs(inFamily: false), [.tasks, .files, .rewind, .gadgets, .agent])
        var circle: [GroupTab] = [.members, .locations, .tasks, .files, .gadgets, .agent]
        #if os(iOS) && !targetEnvironment(macCatalyst)
        circle.append(.toymix)
        #endif
        XCTAssertEqual(GroupTab.tabs(inFamily: true), circle)
    }

    func testDestinationPathsUseTheRequestedOwnerAndKeepTheListAtTheRoot() {
        XCTAssertEqual(GroupRoute.path(owner: "ABC", page: .photos), [.group("abc"), .photos])
        XCTAssertEqual(GroupRoute.path(owner: nil), [.group(ShareSpaceRules.personal)])
    }

    @MainActor func testOpeningAnAcceptedInviteReplacesTheInboxWithGroupChat() throws {
        let suite = "GroupNavigationTests.invite.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let model = AppModel(defaults: defaults, appliesLaunchServerOverrides: false)
        model.useLiveBackend = false
        model.switchContext(to: "smiths")
        model.selectedTab = GroupTab.agent.rawValue
        model.family.offeredSwitch = OwnerContext(ownerId: "CHENS", kind: "family", name: "The Chens", role: "member")

        var path = GroupRoute.path(owner: model.activeOwnerID, page: .invitations("invite"))
        if let destination = model.family.switchToOffered(using: model) { path = destination }

        XCTAssertEqual(model.activeOwnerID, "chens")
        XCTAssertEqual(model.selectedTab, GroupTab.chat.rawValue)
        XCTAssertEqual(path, [.group("chens")])
        for layout in [IPadLayout.phone, .columns] {
            XCTAssertEqual(IPadNavigationState().detailPath(path, layout: layout, hasTask: false), [.group("chens")])
        }
        XCTAssertNil(model.family.offeredSwitch)
        XCTAssertNil(model.family.switchToOffered(using: model))
    }

    func testExternalNavigationOnlyOpensInItsAccountAndGroup() {
        let request = GroupNavigationRequest(owner: "ABC", account: "account", tab: .agent, page: .browser)
        XCTAssertEqual(request.path(forAccount: "account", owner: "abc"), [.group("abc"), .details, .browser])
        XCTAssertNil(request.path(forAccount: "different account", owner: "abc"))
        XCTAssertNil(request.path(forAccount: "account", owner: nil))
    }

    func testInteractivePopStopsAtTheListAndSplitDetailRoot() {
        let group = GroupRoute.path(owner: "ABC")
        XCTAssertFalse(GroupRoute.allowsInteractivePop([], split: false, inPlace: nil))
        XCTAssertFalse(GroupRoute.allowsInteractivePop([], split: true, inPlace: nil))
        XCTAssertTrue(GroupRoute.allowsInteractivePop(group, split: false, inPlace: nil))
        XCTAssertFalse(GroupRoute.allowsInteractivePop(group, split: true, inPlace: nil))
        XCTAssertTrue(GroupRoute.allowsInteractivePop(group + [.photos], split: true, inPlace: nil))
        XCTAssertFalse(GroupRoute.allowsInteractivePop([.me], split: true, inPlace: nil))
    }

    func testInteractivePopYieldsToTheCurrentInPlaceBackAction() {
        let group = GroupRoute.path(owner: "ABC")
        XCTAssertFalse(GroupRoute.allowsInteractivePop(group + [.details], split: false, inPlace: .details))
        XCTAssertTrue(GroupRoute.allowsInteractivePop(group + [.photos], split: false, inPlace: .details))
    }

    func testBackGateRequiresAnIdleStackWithAViewControllerToPop() {
        let state = GroupBackState(path: GroupRoute.path(owner: "ABC"))
        XCTAssertTrue(state.allowsPop(stackDepth: 2, transitioning: false, presenting: false))
        XCTAssertFalse(state.allowsPop(stackDepth: 1, transitioning: false, presenting: false))
        XCTAssertFalse(state.allowsPop(stackDepth: 2, transitioning: true, presenting: false))
        XCTAssertFalse(state.allowsPop(stackDepth: 2, transitioning: false, presenting: true))
    }

    func testBackGateYieldsToMemorySubpageAndRewindStart() {
        var state = GroupBackState(path: GroupRoute.path(owner: "ABC", page: .memory), inPlace: .memory)
        XCTAssertFalse(state.allowsPop(stackDepth: 3, transitioning: false, presenting: false))
        state.inPlace = nil
        XCTAssertTrue(state.allowsPop(stackDepth: 3, transitioning: false, presenting: false))
        state.showsRewindStart = true
        XCTAssertFalse(state.allowsPop(stackDepth: 3, transitioning: false, presenting: false))
    }

    func testTriggersFoldAboveThreeAndShowTheNextTwoRuns() throws {
        let later = try trigger("Later", next: "2026-12-07T09:00:00Z")
        let paused = try trigger("Paused", next: "2026-12-04T09:00:00Z", enabled: false)
        let completed = try trigger("Completed")
        let next = try trigger("Next", next: "2026-12-05T09:00:00.000Z")
        let second = try trigger("Second", next: "2026-12-06T09:00:00Z")

        let three = GroupTriggerList([later, paused, completed, next, second])
        XCTAssertFalse(three.canFold)
        XCTAssertEqual(three.count, 3)
        XCTAssertEqual(three.rows(expanded: false).map(\.title), ["Next", "Second", "Later"])
        XCTAssertEqual(three.paused.map(\.title), ["Paused", "Completed"])

        let fourth = try trigger("Fourth", next: "2026-12-08T09:00:00Z")
        let four = GroupTriggerList([later, paused, completed, next, fourth, second])
        XCTAssertTrue(four.canFold)
        XCTAssertEqual(four.rows(expanded: false).map(\.title), ["Next", "Second"])
        XCTAssertEqual(four.rows(expanded: true).map(\.title), ["Next", "Second", "Later", "Fourth"])
        XCTAssertEqual(four.paused.map(\.title), ["Paused", "Completed"])
    }

    func testTaskActivityUsesRelativeUnitsThenLocalCalendarDates() throws {
        let locale = Locale(identifier: "en-US")
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = try XCTUnwrap(TimeZone(secondsFromGMT: 8 * 3600))
        let now = try XCTUnwrap(ServerDate.parse("2026-12-04T06:00:00Z"))
        func time(_ date: Date) -> String { TaskActivityLabel.text(for: date, now: now, calendar: calendar, locale: locale) }

        XCTAssertEqual(time(now.addingTimeInterval(15)), String(localized: "Just now", locale: locale))
        XCTAssertEqual(time(now.addingTimeInterval(-359)), Duration.seconds(300).formatted(.units(allowed: [.minutes], width: .abbreviated).locale(locale)))
        XCTAssertEqual(time(now.addingTimeInterval(-7500)), Duration.seconds(7200).formatted(.units(allowed: [.hours], width: .abbreviated).locale(locale)))
        XCTAssertEqual(time(now.addingTimeInterval(-86_400)), String(localized: "Yesterday", locale: locale))
        XCTAssertEqual(time(now.addingTimeInterval(-172_800)), "Dec 2")
        XCTAssertEqual(time(try XCTUnwrap(ServerDate.parse("2025-12-31T12:00:00Z"))), "Dec 31, 2025")
    }

    func testChineseModeHasNoPickerEvenWithACachedAdminCatalog() {
        let western = AgentModelChoice(id: "western", name: "Western", maker: "anthropic")
        let kimi = AgentModelChoice(id: "kimi-k3.1-pro", name: "Catalog name", maker: "moonshot")
        let catalog = ModelCatalog(power: [western, kimi], catalog: [western, kimi], admin: true)

        XCTAssertEqual(ModelCatalogPresentation.visible(catalog, language: "en-US"), catalog)
        for language in ["zh-CN", "zh-TW", "zh-Hant-HK"] {
            XCTAssertNil(ModelCatalogPresentation.visible(catalog, language: language))
            for id in [nil, kimi.id, western.id] {
                for admin in [false, true] {
                    XCTAssertFalse(ModelCatalogPresentation.canSelect(id, in: catalog, language: language, adminChoice: admin, inGroup: false))
                }
                XCTAssertFalse(ModelCatalogPresentation.isCurrentDefault(id, mode: "Power", in: catalog, language: language))
            }
        }
    }

    func testEnglishOnlyTreatsThePublicDefaultAsCurrentWhenSelected() {
        let first = AgentModelChoice(id: "first", name: "First", maker: "openai")
        let second = AgentModelChoice(id: "second", name: "Second", maker: "google")
        let catalog = ModelCatalog(power: [first, second], catalog: [first, second], admin: true)
        XCTAssertTrue(ModelCatalogPresentation.canSelect(second.id, in: catalog, language: "en-US", adminChoice: true, inGroup: false))
        XCTAssertTrue(ModelCatalogPresentation.isCurrentDefault(nil, mode: "Power", in: catalog, language: "en-US"))
        XCTAssertTrue(ModelCatalogPresentation.isCurrentDefault(first.id, mode: "Power", in: catalog, language: "en-US"))
        XCTAssertFalse(ModelCatalogPresentation.isCurrentDefault(second.id, mode: "Power", in: catalog, language: "en-US"))
        XCTAssertFalse(ModelCatalogPresentation.isCurrentDefault(nil, mode: "Balanced", in: catalog, language: "en-US"))
    }

    func testTriggerDatesAndRewindDurationsFollowBothChineseLocales() {
        let start = Date(timeIntervalSince1970: 0)
        for language in ["zh-CN", "zh-TW"] {
            let locale = Locale(identifier: language)
            let date = TriggerPresentation.dateLabel("2026-12-04T08:08:00Z", zone: "Asia/Shanghai", locale: locale)
            XCTAssertTrue(date.contains("12月4日"), date)
            XCTAssertTrue(date.contains("16:08") || date.contains("4:08"), date)
            XCTAssertFalse(date.contains("PM"), date)
            let duration = RewindReading.duration(start, start.addingTimeInterval(30), locale: locale)
            XCTAssertTrue(duration?.contains("秒") == true, duration ?? "")
        }
    }

    func testAVisitAndReadKeepGroupOrderUntilNewActivityArrives() {
        let contexts = [
            OwnerContext(ownerId: "a", kind: "family", name: "Older", lastActivityAt: "2026-12-05T07:00:00Z"),
            OwnerContext(ownerId: "b", kind: "family", name: "Newer", lastActivityAt: "2026-12-05T08:00:00Z"),
        ]
        func order(_ spaces: KeptSpaces, active: String?) -> [String] {
            let groups = ShareSpaceRules.spaces(personal: true, families: contexts.map { ($0.ownerId, $0.name) }, activeOwner: active)
            return GroupListRules.sort(groups, activity: spaces.activity ?? [:]).map(\.key)
        }
        let kept = SpaceLookRules.updated(KeptSpaces(account: "account"), contexts: contexts, read: nil, switchShown: true)
        let expected = [ShareSpaceRules.personal, "b", "a"]
        XCTAssertEqual(order(kept, active: nil), expected)
        XCTAssertEqual(order(kept, active: "a"), expected)

        let unread = [SpaceReadState(ownerId: "u1", lastActivityAt: "2026-12-05T10:00:00Z"),
                      SpaceReadState(ownerId: "A", todayNew: true, lastActivityAt: "2026-12-05T07:00:00Z"),
                      SpaceReadState(ownerId: "b", lastActivityAt: "2026-12-05T06:00:00Z")]
        let read = ReadStateRules.updating(unread, owner: "a", todayNew: false)
        let afterVisit = SpaceLookRules.withReadActivity(kept, read: read)
        XCTAssertEqual(order(afterVisit, active: nil), expected)
        XCTAssertNil(afterVisit.activity?["u1"])

        let fresh = [read[0], SpaceReadState(ownerId: "A", lastActivityAt: "2026-12-05T09:00:00.001Z")]
        let afterActivity = SpaceLookRules.withReadActivity(afterVisit, read: fresh)
        XCTAssertEqual(order(afterActivity, active: nil), [ShareSpaceRules.personal, "a", "b"])
        let afterRefresh = SpaceLookRules.updated(afterActivity, contexts: contexts, read: nil, switchShown: true)
        XCTAssertEqual(order(SpaceLookRules.withReadActivity(afterRefresh, read: read), active: "b"),
                       [ShareSpaceRules.personal, "a", "b"])
    }

    func testInvitationsFollowPersonalBeforeGroupsInServerOrderWhenActivityIsMissing() {
        let spaces = ShareSpaceRules.spaces(personal: true, families: [("first", "First"), ("active", "Active")], activeOwner: "active")
        let ordered = GroupListRules.sort(spaces, activity: [:])
        let rows = GroupListRules.rows(ordered, invitations: true)
        XCTAssertEqual(rows, [.space(spaces[0]), .invitations, .space(spaces[1]), .space(spaces[2])])
        XCTAssertEqual(GroupListRules.rows([spaces[0]], invitations: true), [.space(spaces[0]), .invitations])
    }

    func testCircleListShowsAllSpacesWithOrWithoutPersonalImpo() {
        let spaces = ShareSpaceRules.spaces(personal: true, families: [("first", "First"), ("second", "Second")], activeOwner: "second")
        let circles = Array(spaces.dropFirst())
        XCTAssertEqual(GroupListRules.rows(circles + [spaces[0]], invitations: false), spaces.map(GroupListRules.Row.space))
        XCTAssertEqual(GroupListRules.rows(circles, invitations: true), [.invitations] + circles.map(GroupListRules.Row.space))
    }

    func testPreviewUsesOnlyKnownMessageData() {
        XCTAssertNil(GroupPreview(nil))
        XCTAssertNil(GroupPreview(ChatMessage(role: "user", text: " \n ", createdAt: nil)))
        let date = Date(timeIntervalSince1970: 42)
        let preview = GroupPreview(ChatMessage(role: "user", text: "First line\nsecond line", createdAt: date))
        XCTAssertEqual(preview?.text, "First line second line")
        XCTAssertEqual(preview?.date, date)
        XCTAssertNil(GroupPreview(ChatMessage(role: "user", text: "", createdAt: date))?.text)
    }

    func testAReplyPreviewsAsTheWordsUnderItsQuote() throws {
        let date = Date(timeIntervalSince1970: 42)
        let reply = "> Men are too rational.\n> Too animal.\n\nHi, friend"
        XCTAssertEqual(GroupPreview(ChatMessage(role: "user", text: reply, createdAt: date))?.text, "Hi, friend")
        XCTAssertEqual(GroupPreview(ChatMessage(role: "user", text: "> Dinner at **seven**\n\n", createdAt: date))?.text, "Dinner at seven")
        XCTAssertEqual(GroupPreview(ChatMessage(role: "assistant", text: "> Quoted by Impo\n\nIts answer", createdAt: date))?.text, "Quoted by Impo Its answer")

        var local = ChatMessage(id: "local", role: "user", text: reply, createdAt: date)
        local.delivery = OutgoingDelivery(scope: "group", clientId: "local", text: local.text)
        let pending = try XCTUnwrap(GroupPreview.Outgoing(local))
        XCTAssertEqual(GroupPreview.projected(.empty, outgoing: [pending], personal: false, viewerID: "me")?.text, "You: Hi, friend")
    }

    func testPreviewShowsFormattedLinkLabelsWithoutDestinations() {
        let reply = ChatMessage(role: "assistant",
            text: "Try [**Boba cat**](ai.impo://sticker/made/00112233445566778899aabb) or [this page](https://example.com/hidden).")
        XCTAssertEqual(GroupPreview(reply)?.text, "Try Boba cat or this page.")
    }

    func testPreviewLabelsAStickerMessage() {
        var sticker = ChatMessage(role: "user", text: "🐱")
        sticker.sticker = "made/00112233445566778899aabb"
        XCTAssertEqual(GroupPreview(sticker)?.text, "[Sticker]")
    }

    func testServerPreviewDistinguishesMissingFromEmptyAndUsesReadState() throws {
        let decoder = JSONDecoder()
        let missing = Data(#"{"ownerId":"group","kind":"family","name":"Home"}"#.utf8)
        let empty = Data(#"{"ownerId":"group","kind":"family","name":"Home","lastMessage":null}"#.utf8)
        XCTAssertNil(try decoder.decode(OwnerContext.self, from: missing).lastMessage)
        XCTAssertNil(try decoder.decode(SpaceReadState.self, from: missing).lastMessage)
        XCTAssertEqual(try decoder.decode(OwnerContext.self, from: empty).lastMessage, .empty)
        let readEmpty = try decoder.decode(SpaceReadState.self, from: empty)
        XCTAssertEqual(try decoder.decode(SpaceReadState.self, from: JSONEncoder().encode(readEmpty)).lastMessage, .empty)

        let context = OwnerContext(ownerId: "group", kind: "family", name: "Home", lastMessage: .message(lastMessage()))
        XCTAssertEqual(GroupPreview.state(read: nil, context: context, kept: .empty), context.lastMessage)
        XCTAssertEqual(GroupPreview.state(read: readEmpty, context: context, kept: context.lastMessage), .empty)
        XCTAssertNil(GroupPreview.state(read: SpaceReadState(ownerId: "group"), context: nil, kept: context.lastMessage))
        XCTAssertNil(GroupPreview.projected(.empty, outgoing: [], personal: false, viewerID: "me"))
    }

    func testGroupPreviewUsesServerSenderKindAndMessageTime() {
        let item = lastMessage(kind: "image", text: "")
        let expected = ReadStateRules.date(item.createdAt)
        let group = GroupPreview.projected(.message(item), outgoing: [], personal: false, viewerID: "me")
        XCTAssertEqual(group?.text, "Ada: [Photo]")
        XCTAssertEqual(group?.date, expected)
        XCTAssertEqual(GroupPreview.projected(.message(item), outgoing: [], personal: true, viewerID: "me")?.text, "[Photo]")
        XCTAssertEqual(GroupPreview.projected(.message(item), outgoing: [], personal: false, viewerID: "ada")?.text, "You: [Photo]")
        let agent = lastMessage(sender: .init(kind: "agent", name: "应诺"), text: "Plain preview")
        XCTAssertEqual(GroupPreview.projected(.message(agent), outgoing: [], personal: false, viewerID: "me")?.text, "应诺: Plain preview")
    }

    func testEveryKindReadsAsOneLineLikeWeChat() {
        let lines = [("video", ""), ("voice", "Dinner at seven"), ("voice", ""), ("sticker", "🐱"), ("file", "Quote.pdf, Notes.txt"),
                     ("call", ""), ("failed", ""), ("stopped", ""), ("other", ""), ("text", ""), ("a later kind", "")]
            .map { GroupPreview.line(kind: $0.0, text: $0.1) }
        XCTAssertEqual(lines, ["[Video]", "[Voice] Dinner at seven", "[Voice]", "[Sticker]", "[File] Quote.pdf, Notes.txt",
                               "[Call]", "[Reply failed]", "[Reply stopped]", "[Message]", "[Message]", "[Message]"])
        let date = Date(timeIntervalSince1970: 42)
        var file = ChatMessage(role: "user", text: "", createdAt: date)
        file.files = [DeliveredFile(fileId: "f", name: "Quote.pdf", mediaType: "application/pdf", sizeBytes: 3)]
        XCTAssertEqual(GroupPreview(file)?.text, "[File] Quote.pdf")
        var voice = ChatMessage(role: "user", text: "Dinner at seven", createdAt: date)
        voice.spoken = true
        XCTAssertEqual(GroupPreview(voice)?.text, "[Voice] Dinner at seven")
        var failed = ChatMessage(role: "assistant", text: "", createdAt: date)
        failed.status = "failed"
        XCTAssertEqual(GroupPreview(failed)?.text, "[Reply failed]")
    }

    func testOwnNewerPreviewYieldsWhenServerReachesItsIDOrSequence() throws {
        let original = lastMessage()
        let date = try XCTUnwrap(ReadStateRules.date(original.createdAt))
        var local = ChatMessage(id: "local", role: "user", text: "**My** new message", createdAt: date.addingTimeInterval(20))
        local.delivery = OutgoingDelivery(scope: "group", clientId: "local", text: local.text)
        local.outboxPosition = ChatOutboxPosition(afterSequence: original.seq)
        let pending = try XCTUnwrap(GroupPreview.Outgoing(local))
        XCTAssertEqual(GroupPreview.projected(.message(original), outgoing: [pending], personal: false, viewerID: "me")?.text, "You: My new message")

        local.delivery?.apply(.receiptAccepted, receiptKey: "posted", serverMessageId: "posted")
        let awaitingEcho = try XCTUnwrap(GroupPreview.Outgoing(local))
        let sent = try XCTUnwrap(GroupPreview.Outgoing(local, sequence: 12))
        let matching = lastMessage(id: "posted", seq: 12, sender: .init(kind: "person", id: "me", name: "Mei"), text: "Canonical")
        XCTAssertEqual(GroupPreview.projected(.message(matching), outgoing: [awaitingEcho], personal: false, viewerID: "me")?.text, "You: Canonical")
        let newer = lastMessage(id: "other", seq: 13, text: "A newer reply")
        XCTAssertEqual(GroupPreview.projected(.message(newer), outgoing: [sent], personal: false, viewerID: "me")?.text, "Ada: A newer reply")

        let kept = KeptSpaces(account: "me", reconciledSends: ["group": sent])
        let state = [SpaceReadState(ownerId: "me"), SpaceReadState(ownerId: "group", todayNew: true, lastMessage: .message(newer))]
        let updated = SpaceLookRules.withReadMessages(kept, read: state, includesFamilies: true)
        XCTAssertNil(updated.reconciledSends?["group"])
        XCTAssertEqual(updated.lastMessages?["group"], .message(newer))
        XCTAssertEqual(updated.viewerID, "me")
        let reopened = try JSONDecoder().decode(KeptSpaces.self, from: JSONEncoder().encode(updated))
        XCTAssertEqual(GroupPreview.state(read: nil, context: nil, kept: reopened.lastMessages?["group"]), .message(newer))
    }

    func testOlderPendingSendDoesNotCoverANewerServerMessage() throws {
        let item = lastMessage()
        let date = try XCTUnwrap(ReadStateRules.date(item.createdAt))
        var local = ChatMessage(id: "local", role: "user", text: "Old draft", createdAt: date.addingTimeInterval(-10))
        local.delivery = OutgoingDelivery(scope: "group", clientId: "local", text: local.text)
        local.outboxPosition = ChatOutboxPosition(afterSequence: item.seq - 1)
        let pending = try XCTUnwrap(GroupPreview.Outgoing(local))
        XCTAssertEqual(GroupPreview.projected(.message(item), outgoing: [pending], personal: true, viewerID: "me")?.text, item.text)
        XCTAssertEqual(GroupPreview.projected(.empty, outgoing: [pending], personal: true, viewerID: "me")?.text, "Old draft")
    }

    private func lastMessage(id: String = "message", seq: Int = 10, sender: SpaceLastMessage.Sender = .init(kind: "person", id: "ada", name: "Ada"),
                             kind: String = "text", text: String = "Server preview") -> SpaceLastMessage {
        SpaceLastMessage(id: id, seq: seq, sender: sender, kind: kind, text: text, createdAt: "2026-12-05T07:40:00.125Z")
    }

    func testAgentActivityUsesRunningTasksOnlyAndExcludesGadgets() {
        let start = Date(timeIntervalSince1970: 10)
        let running = task("running", "queued", at: start)
        let newer = task("newer", "in_progress", at: start.addingTimeInterval(1))
        let done = task("done", "completed", at: start)
        let gadget = task("gadget", "in_progress", at: start.addingTimeInterval(2))
        let activity = GroupTaskActivity(tasks: [done, running, newer, gadget], gadgetTasks: ["gadget"])
        XCTAssertEqual(activity?.title, "newer")
        XCTAssertEqual(activity?.running, 2)
        XCTAssertNil(GroupTaskActivity(tasks: [done, gadget], gadgetTasks: ["gadget"]))
    }

    private func task(_ id: String, _ status: String, at date: Date) -> ConversationItem {
        ConversationItem(id: id, title: id, status: status, createdAt: date)
    }

    private func trigger(_ title: String, next: String? = nil, enabled: Bool = true) throws -> ScheduledTask {
        let timestamp = "2026-12-04T00:00:00Z"
        let payload: [String: Any] = ["id": title, "title": title, "goal": title, "enabled": enabled, "revision": "1",
            "schedule": ["frequency": "daily", "timeZone": "UTC", "time": "09:00", "weekdays": [] as [Int]],
            "nextRunAt": next.map { $0 as Any } ?? NSNull(), "createdAt": timestamp, "updatedAt": timestamp]
        return try JSONDecoder().decode(ScheduledTask.self, from: JSONSerialization.data(withJSONObject: payload))
    }
}
