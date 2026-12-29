import Foundation
import InstantClient
import PhotoIntelligence
import XCTest
@testable import Instant

/// contracts/photo-intelligence.md as the app carries it out: one instance per account on one lifecycle chain,
/// data removal between the steps, answers for an earlier account or from before turning off dropped, and who
/// sees Photo Recap.
@MainActor final class MyPhotosTests: XCTestCase {
    private let alice = MyPhotosIndex.Account(scope: "https://api.test/|clerk:alice", endpoint: URL(string: "https://api.test")!)
    private let bob = MyPhotosIndex.Account(scope: "https://api.test/|clerk:bob", endpoint: URL(string: "https://api.test")!)
    private var base: URL!
    private var log: EventLog!
    private var secrets: SecretStores!
    private var made: [String: [FakePhotoIndex]] = [:]
    /// Applied to each instance as it is made (gates, results), by account name.
    private var prepare: [String: (FakePhotoIndex) -> Void] = [:]

    override func setUp() {
        super.setUp()
        base = FileManager.default.temporaryDirectory.appendingPathComponent("MyPhotosTests-\(UUID().uuidString)", isDirectory: true)
        log = EventLog(); secrets = SecretStores(); made = [:]; prepare = [:]
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: base)
        super.tearDown()
    }

    private func name(_ account: MyPhotosIndex.Account) -> String { account.scope.hasSuffix("alice") ? "alice" : "bob" }

    private func index() -> MyPhotosIndex {
        let log = self.log!, secrets = self.secrets!
        return MyPhotosIndex(base: base, secrets: { secrets.store($0) }) { [unowned self] account, storage, store, options in
            let name = self.name(account)
            // What is on disk when this instance starts: a removal must have finished before.
            let leftover = FileManager.default.fileExists(atPath: storage.root.appendingPathComponent("index.sqlite").path)
            log.add("make \(name)\(leftover ? " (old data present)" : "")")
            try? FileManager.default.createDirectory(at: storage.root, withIntermediateDirectories: true)
            FileManager.default.createFile(atPath: storage.root.appendingPathComponent("index.sqlite").path, contents: Data(name.utf8))
            try? store.write(Data("credential".utf8), service: SecretService.deviceCredential)
            let fake = FakePhotoIndex(name: name, log: log)
            fake.options = options.index
            self.prepare[name]?(fake)
            self.made[name, default: []].append(fake)
            return fake
        }
    }

    private func settle(_ index: MyPhotosIndex) async { await index.continueIfNeeded() }

    private func waitUntil(_ condition: @autoclosure () async -> Bool, _ message: String, file: StaticString = #filePath, line: UInt = #line) async {
        for _ in 0..<500 { if await condition() { return }; await Task.yield(); try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTFail("timed out: \(message)", file: file, line: line)
    }

    // MARK: When a run fails

    /// The old screen had one sentence for every failure. Now a failed run shows its reason, and a download that
    /// stopped for cellular data can go on with the person's permission, which stays for the account.
    func testAFailedRunShowsItsReasonAndCellularDataIsAChoiceThatStays() async throws {
        let index = index()
        index.use(alice); await settle(index)
        await index.enable()
        let fake = try XCTUnwrap(made["alice"]?.last)
        XCTAssertNil(index.failure)
        fake.fail(IndexFailure(kind: .cellularNotAllowed, code: "network.restricted.cellular", detail: "This download may not use the current connection (cellular)."))
        await waitUntil(index.failure?.kind == .cellularNotAllowed, "the reason arrives with the failed state")
        XCTAssertEqual(PhotoLifeProgress(index.state, device: "iPhone"), .failed)
        XCTAssertTrue(PhotoFailureNotice(index.failure, device: "iPhone").offersCellular)
        // The package drops its reason when a retry starts, a moment before its state changes: the words stay until then.
        fake.failure = nil
        await index.resume()
        XCTAssertEqual(index.failure?.kind, .cellularNotAllowed)
        XCTAssertFalse(fake.options.allowsCellular); XCTAssertFalse(index.options.cellular)

        await index.allowCellular()
        XCTAssertTrue(fake.options.allowsCellular, "the instance may use cellular data for the packs now")
        XCTAssertEqual(fake.enables, 2, "and the download starts again")
        XCTAssertTrue(index.options.cellular)
        await waitUntil(index.failure == nil && PhotoLifeProgress(index.state, device: "iPhone") == .downloading(percent: 50), "the reason goes when a run works again")

        // The choice is the account's: the next start of the app begins with it, and another account does not.
        let again = self.index()
        again.use(alice); await settle(again)
        XCTAssertTrue(again.options.cellular)
        XCTAssertEqual(made["alice"]?.last?.options.allowsCellular, true)
        again.use(bob); await settle(again)
        XCTAssertFalse(again.options.cellular)
        XCTAssertEqual(made["bob"]?.last?.options.allowsCellular, false)
        // Choices a build before this one saved have no such field: off, and the rest is kept.
        XCTAssertEqual(try JSONDecoder().decode(MyPhotosOptions.self, from: Data(#"{"allPhotos":true,"people":true}"#.utf8)), MyPhotosOptions(range: .all, people: true))
        XCTAssertEqual(try JSONDecoder().decode(MyPhotosOptions.self, from: Data(#"{"allPhotos":false}"#.utf8)), MyPhotosOptions(range: .recent))
        XCTAssertEqual(MyPhotosOptions(cellular: true).index.allowsCellular, true)
        // A saved choice reads back as it was, with the range and without the old field.
        let saved = try JSONEncoder().encode(MyPhotosOptions(range: .year, people: true, cellular: true))
        XCTAssertEqual(try JSONDecoder().decode(MyPhotosOptions.self, from: saved), MyPhotosOptions(range: .year, people: true, cellular: true))
        XCTAssertNil((try JSONSerialization.jsonObject(with: saved) as? [String: Any])?["allPhotos"])
        // Chosen photos read back with their ids, in the order picked; a range saves no ids.
        let chosen = try JSONEncoder().encode(MyPhotosOptions(range: .chosen, chosen: ["B/1", "A/1"]))
        XCTAssertEqual(try JSONDecoder().decode(MyPhotosOptions.self, from: chosen).chosen, ["B/1", "A/1"])
        XCTAssertNil((try JSONSerialization.jsonObject(with: saved) as? [String: Any])?["chosen"])
    }

    /// Coming back to the app tries a run again when it failed for the connection or the server, because that may
    /// be over. What trying again cannot change (a file that does not verify, a refused device) waits for the person.
    func testComingBackTriesAgainAfterAConnectionOrServerFailureOnly() async throws {
        let index = index()
        index.use(alice); await settle(index)
        await index.enable()
        let fake = try XCTUnwrap(made["alice"]?.last)
        let cases: [(IndexFailure.Kind, Bool)] = [(.offline, true), (.network, true), (.server, true), (.cellularNotAllowed, true),
                                                   (.verification, false), (.attestation, false), (.storage, false), (.models, false), (.other, false)]
        for (kind, retried) in cases {
            let before = fake.enables
            fake.fail(IndexFailure(kind: kind, code: "code", detail: "detail"))
            await waitUntil(index.failure?.kind == kind, "\(kind) is shown")
            await index.continueIfNeeded()
            XCTAssertEqual(fake.enables - before, retried ? 1 : 0, "\(kind)")
            if retried { await waitUntil(index.failure == nil, "\(kind): the new run shows no old reason") }
            else { XCTAssertEqual(index.failure?.kind, kind) }
        }
        // Search turned off: nothing starts again by itself.
        fake.fail(IndexFailure(kind: .offline, code: "network.offline", detail: "offline"))
        await waitUntil(index.failure?.kind == .offline, "offline is shown")
        await index.disable()
        let before = fake.enables
        await index.continueIfNeeded()
        XCTAssertEqual(fake.enables, before)
    }

    func testEachFailureHasItsOwnWords() {
        func notice(_ kind: IndexFailure.Kind, _ code: String = "code", device: String = "iPhone") -> PhotoFailureNotice { PhotoFailureNotice(IndexFailure(kind: kind, code: code, detail: "detail"), device: device) }
        let kinds: [IndexFailure.Kind] = [.cellularNotAllowed, .offline, .network, .server, .attestation, .verification, .storage, .models, .other]
        XCTAssertEqual(Set(kinds.map { notice($0).title }).count, kinds.count, "no two kinds share a title")
        XCTAssertEqual(kinds.filter { notice($0).offersCellular }, [.cellularNotAllowed])
        XCTAssertEqual(notice(.cellularNotAllowed).title, "Waiting for Wi‑Fi")
        XCTAssertTrue(notice(.cellularNotAllowed).detail.contains("about 160 MB"))
        XCTAssertEqual(notice(.offline).title, "This iPhone is offline")
        XCTAssertEqual(notice(.attestation).title, "This iPhone couldn't be verified")
        XCTAssertEqual(notice(.offline, device: "iPad").title, "This iPad is offline")
        XCTAssertEqual(notice(.attestation, device: "iPad").title, "This iPad couldn't be verified")
        for kind in kinds { XCTAssertFalse((notice(kind, device: "iPad").title + notice(kind, device: "iPad").detail).contains("iPhone"), "\(kind) names another device on iPad") }
        XCTAssertEqual(notice(.server, "server.503.photo_intelligence_unavailable").title, "Photo models aren't available right now")
        XCTAssertEqual(notice(.server, "server.404.unknown_asset").title, "Impo's server refused the download")
        XCTAssertEqual(notice(.network, "transport.-1001").code, "transport.-1001")
        // Without a reason (an instance that gives none) the words claim nothing about a download.
        XCTAssertEqual(PhotoFailureNotice(nil, device: "iPhone"), PhotoFailureNotice(IndexFailure(kind: .other, code: "x", detail: ""), device: "iPhone").with(code: nil))
        XCTAssertNil(PhotoFailureNotice(nil, device: "iPhone").code)
        for kind in kinds { XCTAssertFalse(notice(kind).detail.contains("Downloading the photo models or reading your photos failed"), "\(kind) still has the catch-all sentence") }
    }


    func testAnAccountChangeStopsTheOldInstanceBeforeTheNextOneExists() async throws {
        let index = index()
        let stop = Gate()
        prepare["alice"] = { $0.shutdownGate = stop }
        index.use(alice); await settle(index)
        index.use(bob)
        await waitUntil(await stop.waiting > 0, "alice's shutdown started")
        XCTAssertEqual(log.events, ["make alice", "alice shutdown"], "bob waits for alice to stop")
        await stop.release()
        await settle(index)
        XCTAssertEqual(log.events, ["make alice", "alice shutdown", "alice stopped", "make bob"])
        XCTAssertNotEqual(index.storage(scope: alice.scope), index.storage(scope: bob.scope))
        XCTAssertNotEqual(index.storage(scope: alice.scope).keychainAccount, index.storage(scope: bob.scope).keychainAccount)
    }

    func testAnEnableThatEndsAfterTheSwitchLeavesTheNextAccountAlone() async throws {
        let index = index()
        let prompt = Gate()
        prepare["alice"] = { $0.enableGate = prompt }
        index.use(alice); await settle(index)
        let enabling = Task { await index.enable() }
        await waitUntil(await prompt.waiting > 0, "alice's Photos prompt is open")
        index.use(bob); await settle(index)
        await prompt.release(); await enabling.value
        XCTAssertTrue(try XCTUnwrap(made["alice"]?.first).isEnabled, "alice's own instance turned on")
        XCTAssertFalse(index.isEnabled, "bob's screen does not show alice's answer")
        XCTAssertEqual(index.state, .notConfigured)
        XCTAssertEqual(index.account, bob)
    }

    func testLateStatesOfTheOldInstanceDoNotReachTheNextAccount() async throws {
        let index = index()
        index.use(alice); await settle(index)
        let old = try XCTUnwrap(made["alice"]?.first)
        index.use(bob); await settle(index)
        old.emit(.ready(summary: IndexSummary()))
        try await Task.sleep(nanoseconds: 20_000_000)
        XCTAssertEqual(index.state, .notConfigured)
    }


    func testASearchStartedForOneAccountIsDroppedAfterTheSwitch() async throws {
        let index = index()
        let reading = Gate()
        prepare["alice"] = { $0.enabled = true; $0.readGate = reading; $0.ids = ["alice-photo"] }
        index.use(alice); await settle(index)
        let search = Task { try await index.search("dog") }
        await waitUntil(await reading.waiting > 0, "alice's search is reading")
        index.use(bob); await settle(index)
        await reading.release()
        do { _ = try await search.value; XCTFail("alice's results reached bob's screen") } catch { XCTAssertTrue(error is CancellationError) }
    }

    func testASearchStartedWhileTheInstanceIsStillStartingIsDroppedAfterTheSwitch() async throws {
        let index = index()
        let stop = Gate()
        prepare["alice"] = { $0.shutdownGate = stop; $0.enabled = true }
        prepare["bob"] = { $0.enabled = true; $0.ids = ["bob-photo"] }
        index.use(alice); await settle(index)
        index.use(bob)            // bob's instance waits for alice's shutdown
        let search = Task { try await index.search("dog") }
        await waitUntil(await stop.waiting > 0, "alice is stopping")
        index.use(alice)          // and back: the search belongs to bob's epoch
        await stop.release(); await settle(index)
        do { _ = try await search.value; XCTFail("a search from an earlier account returned") } catch { XCTAssertTrue(error is CancellationError) }
    }

    func testSearchAndFacetsThatEndAfterTurningOffAreDropped() async throws {
        let index = index()
        let reading = Gate()
        prepare["alice"] = { $0.enabled = true; $0.readGate = reading; $0.ids = ["p1"] }
        index.use(alice); await settle(index)
        let search = Task { try await index.search("dog") }
        let facets = Task { try await index.facets() }
        await waitUntil(await reading.waiting > 1, "both read")
        await index.disable()
        await reading.release()
        do { _ = try await search.value; XCTFail("a search came back after turning off") } catch { XCTAssertTrue(error is CancellationError) }
        do { _ = try await facets.value; XCTFail("facets came back after turning off") } catch { XCTAssertTrue(error is CancellationError) }
        do { _ = try await index.search("dog"); XCTFail("search read while off") } catch { XCTAssertTrue(error is CancellationError) }
    }

    func testSearchWorksOfflineWhenItIsOn() async throws {
        let index = index()
        prepare["alice"] = { $0.enabled = true; $0.ids = ["p1", "p2"] }
        index.use(alice); await settle(index)
        let found = try await index.search("dog")
        XCTAssertEqual(found, ["p1", "p2"], "no server, no profile: the index on the iPhone answers")
        XCTAssertTrue(index.isEnabled)
    }


    func testRemoveThenUseTheSameAccountStartsOnlyAfterTheDataIsGone() async throws {
        let index = index()
        let stop = Gate()
        prepare["alice"] = { $0.shutdownGate = stop }
        index.use(alice); await settle(index)
        let removing = Task { await index.remove(scope: alice.scope) }
        await waitUntil(await stop.waiting > 0, "alice is stopping")
        prepare["alice"] = nil
        index.use(alice)          // signed straight back in
        await stop.release()
        await removing.value; await settle(index)
        XCTAssertEqual(log.events, ["make alice", "alice shutdown", "alice stopped", "make alice"], "no old data when the new instance starts")
        let root = index.storage(scope: alice.scope).root
        XCTAssertEqual(try Data(contentsOf: root.appendingPathComponent("index.sqlite")), Data("alice".utf8), "the old removal did not erase the new instance's data")
        XCTAssertNotNil(try secrets.store(index.storage(scope: alice.scope).keychainAccount).read(service: SecretService.deviceCredential))
    }

    func testRemoveThenAnotherAccountKeepsTheOtherAccountsData() async throws {
        let index = index()
        let stop = Gate()
        prepare["alice"] = { $0.shutdownGate = stop }
        index.use(alice); await settle(index)
        let removing = Task { await index.remove(scope: alice.scope) }
        await waitUntil(await stop.waiting > 0, "alice is stopping")
        index.use(bob)
        await stop.release()
        await removing.value; await settle(index)
        XCTAssertEqual(log.events, ["make alice", "alice shutdown", "alice stopped", "make bob"])
        XCTAssertFalse(FileManager.default.fileExists(atPath: index.storage(scope: alice.scope).root.path), "alice's index and models are gone")
        XCTAssertNil(try secrets.store(index.storage(scope: alice.scope).keychainAccount).read(service: SecretService.deviceCredential), "and her device credential")
        XCTAssertTrue(FileManager.default.fileExists(atPath: index.storage(scope: bob.scope).root.appendingPathComponent("index.sqlite").path))
        XCTAssertNotNil(try secrets.store(index.storage(scope: bob.scope).keychainAccount).read(service: SecretService.deviceCredential))
    }

    func testRemovingAnotherAccountKeepsTheCurrentInstance() async throws {
        let index = index()
        index.use(alice); await settle(index)
        index.use(bob); await settle(index)
        prepare["bob"] = nil
        await index.remove(scope: alice.scope)
        XCTAssertEqual(index.account, bob)
        XCTAssertEqual(made["bob"]?.count, 1, "bob's instance stays; nothing restarts")
        XCTAssertFalse(made["bob"]?.first?.stopped ?? true)
        XCTAssertFalse(FileManager.default.fileExists(atPath: index.storage(scope: alice.scope).root.path))
    }


    func testOptionsArePerAccountAndApplyAtOnce() async throws {
        let index = index()
        index.use(alice); await settle(index)
        XCTAssertEqual(index.options, MyPhotosOptions(), "people off and the last 3 months by default")
        let alices = try XCTUnwrap(made["alice"]?.first)
        XCTAssertEqual(alices.options.window, .growing(from: .months(3)))
        XCTAssertFalse(alices.options.people); XCTAssertTrue(alices.options.places, "venues from the POI cells"); XCTAssertFalse(alices.options.events)

        await index.setOptions(MyPhotosOptions(range: .all, people: true))
        XCTAssertEqual(alices.options.window, .everything, "applied to the running instance")
        XCTAssertTrue(alices.options.people); XCTAssertTrue(alices.options.places)
        XCTAssertTrue(log.events.contains("alice configure people=true all=true"))

        index.use(bob); await settle(index)
        XCTAssertEqual(index.options, MyPhotosOptions(), "bob has his own choices")
        XCTAssertEqual(made["bob"]?.first?.options.window, .growing(from: .months(3)))
        index.use(alice); await settle(index)
        XCTAssertEqual(index.options, MyPhotosOptions(range: .all, people: true), "alice's choices are kept on this iPhone")
        XCTAssertEqual(made["alice"]?.last?.options.window, .everything)

        await index.remove(scope: alice.scope)
        index.use(alice); await settle(index)
        XCTAssertEqual(index.options, MyPhotosOptions(), "removing her data removes her choices too")
    }

    func testChangingOptionsDropsASearchOfTheOldOptions() async throws {
        let index = index()
        let reading = Gate()
        prepare["alice"] = { $0.enabled = true; $0.readGate = reading; $0.ids = ["p1"] }
        index.use(alice); await settle(index)
        let search = Task { try await index.search("dog") }
        await waitUntil(await reading.waiting > 0, "the search reads")
        await index.setOptions(MyPhotosOptions(range: .all))
        await reading.release()
        do { _ = try await search.value; XCTFail("results of the old range came back") } catch { XCTAssertTrue(error is CancellationError) }
    }

    func testPeopleAreReadOnlyWhenGroupingIsOn() async throws {
        let index = index()
        let reading = Gate()
        prepare["alice"] = { $0.enabled = true }
        index.use(alice); await settle(index)
        made["alice"]?.first?.readGate = reading
        let off = try await index.people()
        XCTAssertEqual(off, [])
        let waiting = await reading.waiting
        XCTAssertEqual(waiting, 0, "grouping off: the index is not read for people")
    }


    func testClearEndsTheSearchStillReading() async throws {
        let index = index()
        let reading = Gate()
        prepare["alice"] = { $0.enabled = true; $0.ids = ["p1"] }
        index.use(alice); await settle(index)
        let screen = MyPhotosScreen()
        screen.search("dog", in: index)
        await waitUntil(screen.results == ["p1"], "the first search shows")
        made["alice"]?.first?.readGate = reading
        made["alice"]?.first?.ids = ["p2"]
        screen.search("cat", in: index)
        await waitUntil(await reading.waiting > 0, "the second search reads")
        screen.clear(index)
        await reading.release()
        try await Task.sleep(nanoseconds: 30_000_000)
        XCTAssertNil(screen.results, "Clear wins: the old search does not fill the screen again")
        XCTAssertEqual(screen.query, "")
    }

    func testOnlyTheLatestSearchWrites() async throws {
        let index = index()
        let slow = Gate()
        prepare["alice"] = { $0.enabled = true; $0.ids = ["old"]; $0.readGate = slow }
        index.use(alice); await settle(index)
        let screen = MyPhotosScreen()
        screen.search("dog", in: index)
        await waitUntil(await slow.waiting > 0, "the first search reads")
        made["alice"]?.first?.readGate = nil
        made["alice"]?.first?.ids = ["new"]
        screen.search("cat", in: index)
        await waitUntil(screen.results == ["new"], "the second search shows")
        await slow.release()
        try await Task.sleep(nanoseconds: 30_000_000)
        XCTAssertEqual(screen.results, ["new"], "the earlier search ended later and changed nothing")
        XCTAssertEqual(screen.title, "cat")
    }

    func testTurningOffOrAnotherAccountEndsTheScreensReads() async throws {
        let index = index()
        let reading = Gate()
        prepare["alice"] = { $0.enabled = true; $0.ids = ["p1"]; $0.readGate = reading }
        index.use(alice); await settle(index)
        let screen = MyPhotosScreen()
        screen.search("dog", in: index)
        screen.load(index)
        await waitUntil(await reading.waiting > 1, "search and topics read")
        await index.disable()
        await reading.release()
        try await Task.sleep(nanoseconds: 30_000_000)
        XCTAssertNil(screen.results, "turned off while it read: no results"); XCTAssertEqual(screen.facets, [])

        let again = Gate()
        prepare["alice"] = { $0.enabled = true; $0.ids = ["p1"]; $0.readGate = again }
        index.use(bob); await settle(index); index.use(alice); await settle(index)
        screen.reset()
        screen.search("dog", in: index)
        await waitUntil(await again.waiting > 0, "the search reads")
        index.use(bob)
        await again.release()
        try await Task.sleep(nanoseconds: 30_000_000)
        XCTAssertNil(screen.results, "alice's results never reach bob's screen")
    }

    func testNoAccessClearsWhatTheScreenShows() async throws {
        let index = index()
        prepare["alice"] = { $0.enabled = true; $0.ids = ["p1"] }
        index.use(alice); await settle(index)
        let screen = MyPhotosScreen()
        screen.query = "dog"
        screen.search("dog", in: index)
        await waitUntil(screen.results == ["p1"], "the search shows")
        screen.denied()
        XCTAssertNil(screen.results); XCTAssertEqual(screen.facets, []); XCTAssertEqual(screen.people, [])
        XCTAssertNotNil(screen.note)
        XCTAssertEqual(screen.query, "dog", "the words stay for when access is back")
        made["alice"]?.first?.ids = ["p2"]
        screen.refresh(index)
        XCTAssertNil(screen.note)
        await waitUntil(screen.results == ["p2"], "read again, not shown from before")
    }


    func testAToolResultLeavesOnlyWithSearchOnConsentAndTheSameAccount() async throws {
        let index = index()
        prepare["alice"] = { $0.enabled = true }
        index.use(alice); await settle(index)
        let consent = Flag()
        let run = { await index.runTool("count", arguments: [:], timeZone: .current) { consent.value } }
        let first = await run()
        XCTAssertEqual(first, .result(Data(#"{"total":1}"#.utf8)))

        let reading = Gate()
        made["alice"]?.first?.readGate = reading
        var running = Task { await run() }
        await waitUntil(await reading.waiting > 0, "the tool reads")
        await index.disable(); await reading.release()
        var outcome = await running.value
        XCTAssertEqual(outcome, .refused("photos_off"), "turned off while it ran: no late result")

        index.use(bob); await settle(index); index.use(alice); await settle(index)
        let again = Gate()
        made["alice"]?.last?.readGate = again
        running = Task { await run() }
        await waitUntil(await again.waiting > 0, "the tool reads")
        consent.value = false; await again.release()
        outcome = await running.value
        XCTAssertEqual(outcome, .refused("ai_consent_required"), "consent withdrawn while it ran")

        consent.value = true
        let third = Gate()
        made["alice"]?.last?.readGate = third
        running = Task { await run() }
        await waitUntil(await third.waiting > 0, "the tool reads")
        index.use(bob); await third.release()
        outcome = await running.value
        XCTAssertEqual(outcome, .cancelled, "the account changed: the call belongs to nobody")
        consent.value = false
        outcome = await run()
        XCTAssertEqual(outcome, .refused("ai_consent_required"))
    }


    /// Offline relaunch: search is on for this account, the Family has not loaded (or the person left it).
    func testSearchThatIsOnWorksWithoutTheFamilyOrTheServer() async throws {
        let index = index()
        prepare["bob"] = { $0.enabled = true }
        index.use(bob); await settle(index)
        let suite = "MyPhotosTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let app = AppModel(defaults: defaults, session: URLSession(configuration: .ephemeral))
        addTeardownBlock { await app.drain() }
        XCTAssertNil(app.family.family, "no Family loaded: the server is not reachable")
        XCTAssertTrue(index.isEnabled, "restored from this iPhone, without the server")
        let found = try await index.search("dog")
        XCTAssertEqual(found, [], "and searchable offline")
        // Turning it off keeps the page, to turn it on again; nothing changed on the account.
        app.myPhotosShown()
        await index.disable()
        XCTAssertFalse(index.isEnabled)
        XCTAssertFalse(app.isOnboarded, "and nothing changed on the account")
    }

    func testTurningOnNeedsTheModelsButSearchThatIsOnNeverDoes() {
        XCTAssertTrue(MyPhotosRules.offersTurnOn(photoModels: true, enabled: false))
        XCTAssertFalse(MyPhotosRules.offersTurnOn(photoModels: false, enabled: false), "no button that cannot work")
        XCTAssertTrue(MyPhotosRules.showsSearch(enabled: true), "offline, no profile, models unavailable: search stays")
        XCTAssertFalse(MyPhotosRules.offersTurnOn(photoModels: false, enabled: true))
        XCTAssertEqual(MyPhotosStatus(.failed(error: "transport")), .retry, "a failed update is a retry, not a lost index")
        var summary = IndexSummary(); summary.indexedCount = 18
        XCTAssertEqual(MyPhotosStatus(.ready(summary: summary)), .indexed(count: 18))
        XCTAssertEqual(MyPhotosStatus(.downloadingAssets(fraction: 0.426)), .downloading(percent: 43))
    }

    func testOpeningMyPhotosChangesNothingOnTheAccount() async throws {
        let suite = "MyPhotosTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let app = AppModel(defaults: defaults, session: URLSession(configuration: .ephemeral))
        addTeardownBlock { await app.drain() }
        app.applyProfile(AccountProfile(onboarded: false, family: true, photoModels: true))
        XCTAssertTrue(app.photoModelsAvailable)
        app.myPhotosOpened = true
        XCTAssertFalse(app.personalSetUp, "opening Photo Recap is not setting up Impo")
        XCTAssertFalse(app.isOnboarded)
        XCTAssertEqual(app.selectedTab, 0)
        app.applyProfile(AccountProfile(onboarded: false, family: true))
        XCTAssertFalse(app.photoModelsAvailable, "a later profile without the models only hides turning on")
        app.resetDemo()
        XCTAssertFalse(app.myPhotosOpened, "the next sign-in starts again")
    }

    /// The one choice is how far back; places are always on (only cell numbers leave the iPhone), events always off.
    func testRangeIsTheChoiceAndPlacesAreOn() {
        XCTAssertEqual(MyPhotosOptions().index.window, .growing(from: .months(3)))
        XCTAssertEqual(MyPhotosOptions(range: .year).index.window, .growing(from: .years(1)))
        XCTAssertEqual(MyPhotosOptions(range: .all).index.window, .everything)
        // Chosen photos are a fixed window of exactly the picked ids (photo-life D-34).
        XCTAssertEqual(MyPhotosOptions(range: .chosen, chosen: ["A/1", "B/1"]).index.window, .chosen(["A/1", "B/1"]))
        XCTAssertFalse(MyPhotosOptions(range: .chosen).allPhotos)
        for range in MyPhotosRange.allCases {
            let options = MyPhotosOptions(range: range).index
            XCTAssertTrue(options.places)
            XCTAssertFalse(options.events)
            XCTAssertFalse(options.people, "people stays the person's choice")
        }
        XCTAssertTrue(MyPhotosOptions(people: true).index.people)
        XCTAssertTrue(MyPhotosOptions(range: .all).allPhotos)
        XCTAssertFalse(MyPhotosOptions(range: .year).allPhotos)
    }
}


@MainActor final class Flag { var value = true }

final class EventLog: @unchecked Sendable {
    private let lock = NSLock()
    private var items: [String] = []
    func add(_ event: String) { lock.withLock { items.append(event) } }
    var events: [String] { lock.withLock { items } }
}

/// Holds a call until released; counts the calls waiting.
actor Gate {
    private var open = false
    private var waiters: [CheckedContinuation<Void, Never>] = []
    private(set) var waiting = 0
    func wait() async {
        if open { return }
        waiting += 1
        await withCheckedContinuation { waiters.append($0) }
    }
    func release() { open = true; waiters.forEach { $0.resume() }; waiters = [] }
}

final class SecretStores: @unchecked Sendable {
    private let lock = NSLock()
    private var stores: [String: InMemorySecretStore] = [:]
    func store(_ account: String) -> InMemorySecretStore {
        lock.withLock { if let store = stores[account] { return store }; let store = InMemorySecretStore(); stores[account] = store; return store }
    }
}

final class FakePhotoIndex: PhotoIndexInstance, @unchecked Sendable {
    let name: String
    private let log: EventLog
    private let lock = NSLock()
    private var _enabled = false
    private var _stopped = false
    var enableGate: Gate?
    var shutdownGate: Gate?
    var readGate: Gate?
    var ids: [String] = []
    let states: AsyncStream<IndexingState>
    private let continuation: AsyncStream<IndexingState>.Continuation

    init(name: String, log: EventLog) {
        self.name = name; self.log = log
        (states, continuation) = AsyncStream.makeStream(of: IndexingState.self)
    }

    var enabled: Bool { get { lock.withLock { _enabled } } set { lock.withLock { _enabled = newValue } } }
    var stopped: Bool { lock.withLock { _stopped } }
    var isEnabled: Bool { enabled }
    private var _state: IndexingState = .notConfigured
    private var _failure: IndexFailure?
    var state: IndexingState { lock.withLock { _state } }
    var failure: IndexFailure? { get { lock.withLock { _failure } } set { lock.withLock { _failure = newValue } } }
    /// How often the app turned this instance on or started it again.
    private(set) var enables = 0
    func emit(_ state: IndexingState) { lock.withLock { _state = state }; continuation.yield(state) }
    /// A run failed: the reason is there before the state, as in the package.
    func fail(_ failure: IndexFailure) { self.failure = failure; emit(.failed(error: failure.detail)) }

    func enable() async {
        await enableGate?.wait()
        enabled = true
        lock.withLock { enables += 1 }
        emit(.downloadingAssets(fraction: 0.5))
    }
    func disable() { enabled = false }
    func continueIfNeeded() {}
    var options = IndexOptions()
    func configure(_ options: IndexOptions) { self.options = options; log.add("\(name) configure people=\(options.people) all=\(options.window == .everything)") }
    func shutdown() async {
        guard !stopped else { return }
        log.add("\(name) shutdown")
        await shutdownGate?.wait()
        lock.withLock { _stopped = true }
        log.add("\(name) stopped")
    }
    func peopleGroups() async throws -> [Person] {
        await readGate?.wait()
        guard enabled else { throw PhotoIntelligenceError.networkNotPermitted }
        return []
    }
    func page(matching query: String, people: [Int], limit: Int, offset: Int) async throws -> PhotoSearchPage {
        await readGate?.wait()
        guard enabled else { throw PhotoIntelligenceError.networkNotPermitted }
        lock.withLock { offsets.append(offset) }
        return PhotoSearchPage(matches: ids.dropFirst(offset).prefix(limit).map { .init(id: $0, reason: reasons[$0], duplicates: 0) }, total: total ?? ids.count, reading: reading)
    }
    /// The offset of every page read, in order.
    private(set) var offsets: [Int] = []
    /// Why each photo matched, the total the index reports (the count of `ids` when nil) and how search read the query.
    var reasons: [String: String] = [:]
    var total: Int?
    var reading: String?
    /// The life summary the index gives, as its JSON; nil throws as an index that is not ready.
    var summaryJSON: String?
    private(set) var paused = false
    func pause() { paused = true; continuation.yield(.paused(summary: IndexSummary())) }
    func resume() { paused = false }
    var batches: AsyncStream<IndexedBatch> { AsyncStream { $0.finish() } }
    func interestGroups() async throws -> [Interest] {
        guard enabled else { throw PhotoIntelligenceError.networkNotPermitted }
        return []
    }
    func lifeSummary(samples: Int) async throws -> LifeSummary {
        await readGate?.wait()
        guard enabled else { throw PhotoIntelligenceError.networkNotPermitted }
        guard let summaryJSON else { throw PhotoIntelligenceError.notConfigured }
        return try JSONDecoder().decode(LifeSummary.self, from: Data(summaryJSON.utf8))
    }
    func topFacets(limit: Int) async throws -> [Facet] {
        await readGate?.wait()
        guard enabled else { throw PhotoIntelligenceError.networkNotPermitted }
        return []
    }
    func toolResult(_ name: String, arguments: [String: Any], timeZone: TimeZone) async throws -> Data {
        log.add("\(self.name) tool \(name)")
        await readGate?.wait()
        return Data(toolJSON.utf8)
    }
    /// What a tool returns.
    var toolJSON = #"{"total":1}"#
}

private extension PhotoFailureNotice {
    func with(code: String?) -> PhotoFailureNotice { var copy = self; copy.code = code; return copy }
}
