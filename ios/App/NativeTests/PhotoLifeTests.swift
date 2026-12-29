import Foundation
import InstantClient
import PhotoIntelligence
import os
import XCTest
@testable import Instant

/// A server for the photo life routes, with the source rules of contracts/photo-life.md (epochs, the sequence
/// watermark, erase by epoch), a connection that can be cut, and calls that can be held.
private final class FakeLifeServer: PhotoLifeTransport, @unchecked Sendable {
    struct Stored { var id: String; var deviceID: String; var open = false; var epoch = 0; var sequence = 0; var revision: String?; var items: [PhotoLifeEvidence.Item] = []; var command: String? }
    private let lock = NSLock()
    private var sources: [Stored] = []
    private var profile = PhotoLife.Profile()
    private var evidence: [String: [String: PhotoLife.Item]] = [:]
    private var _calls: [String] = []
    private var _online = true
    private var _questions: [PhotoQuestionCommand] = []
    var viewGate: Gate?, putGate: Gate?, openGate: Gate?
    var answer: [PhotoLifeAnswerUpdate] = []

    var calls: [String] { lock.withLock { _calls } }
    var questions: [PhotoQuestionCommand] { lock.withLock { _questions } }
    var online: Bool { get { lock.withLock { _online } } set { lock.withLock { _online = newValue } } }
    func stored(_ deviceID: String) -> Stored? { lock.withLock { sources.first { $0.deviceID == deviceID } } }
    /// Another device's source, open with evidence, and a profile that cites it.
    func add(source id: String, device: String, epoch: Int) { lock.withLock { sources.append(Stored(id: id, deviceID: device, open: true, epoch: epoch, sequence: 1, revision: "r")) } }
    func set(profile next: PhotoLife.Profile, evidence items: [String: [String: PhotoLife.Item]]) { lock.withLock { profile = next; evidence = items } }

    private func reach(_ call: String) throws {
        try lock.withLock {
            guard _online else { throw URLError(.notConnectedToInternet) }
            _calls.append(call)
        }
    }
    private func snapshot() -> PhotoLife {
        lock.withLock {
            PhotoLife(sources: sources.map { PhotoLife.Source(id: $0.id, deviceId: $0.deviceID, status: $0.open ? "open" : "withdrawn", epoch: $0.epoch, sequence: $0.sequence, revision: $0.revision) },
                      profile: sources.contains { $0.open } ? profile : PhotoLife.Profile(), evidence: evidence)
        }
    }
    private func view(of source: Stored) -> PhotoLife.Source {
        PhotoLife.Source(id: source.id, deviceId: source.deviceID, status: source.open ? "open" : "withdrawn", epoch: source.epoch, sequence: source.sequence, revision: source.revision)
    }

    func view() async throws -> PhotoLife {
        await viewGate?.wait()
        try reach("view")
        return snapshot()
    }
    func open(deviceID: String, expectedEpoch: Int, commandID: String) async throws -> PhotoLifeSourceResult {
        await openGate?.wait()
        try reach("open \(expectedEpoch)")
        return lock.withLock {
            let index = sources.firstIndex { $0.deviceID == deviceID }
            let current = index.map { sources[$0] }
            if let current, current.command == commandID { return PhotoLifeSourceResult(outcome: current.open ? "opened" : "evidence_withdrawn", source: view(of: current)) }
            guard (current?.epoch ?? 0) == expectedEpoch else { return PhotoLifeSourceResult(outcome: "stale_epoch", source: current.map(view)) }
            var next = current ?? Stored(id: "source-\(deviceID)", deviceID: deviceID)
            next.open = true; next.epoch = expectedEpoch + 1; next.command = commandID; next.revision = nil; next.items = []
            if let index { sources[index] = next } else { sources.append(next) }
            return PhotoLifeSourceResult(outcome: "opened", source: view(of: next))
        }
    }
    func put(deviceID: String, _ upload: PhotoLifeEvidence) async throws -> PhotoLifeSourceResult {
        await putGate?.wait()
        try reach("put \(upload.epoch).\(upload.sequence)")
        return lock.withLock {
            guard let index = sources.firstIndex(where: { $0.deviceID == deviceID }), sources[index].open, sources[index].epoch == upload.epoch else {
                return PhotoLifeSourceResult(outcome: "evidence_withdrawn", source: sources.first { $0.deviceID == deviceID }.map(view))
            }
            if sources[index].sequence == upload.sequence, sources[index].revision == upload.revision { return PhotoLifeSourceResult(outcome: "unchanged", source: view(of: sources[index])) }
            guard upload.sequence > sources[index].sequence else { return PhotoLifeSourceResult(outcome: "stale_evidence", source: view(of: sources[index])) }
            sources[index].sequence = upload.sequence; sources[index].revision = upload.revision; sources[index].items = upload.items
            return PhotoLifeSourceResult(outcome: "stored", source: view(of: sources[index]))
        }
    }
    func withdraw(deviceID: String, epoch: Int) async throws -> PhotoLife {
        try reach("withdraw \(epoch)")
        lock.withLock {
            if let index = sources.firstIndex(where: { $0.deviceID == deviceID }), sources[index].open, sources[index].epoch == epoch {
                sources[index].open = false; sources[index].epoch += 1; sources[index].revision = nil; sources[index].items = []
            }
        }
        return snapshot()
    }
    func erase(_ epochs: [String: Int]) async throws -> PhotoLife {
        try reach("erase " + epochs.sorted { $0.key < $1.key }.map { "\($0.key)@\($0.value)" }.joined(separator: ","))
        lock.withLock {
            for index in sources.indices where sources[index].open && epochs[sources[index].id] == sources[index].epoch {
                sources[index].open = false; sources[index].epoch += 1; sources[index].revision = nil; sources[index].items = []
            }
        }
        return snapshot()
    }
    func requestProfile() async throws -> PhotoLife { try reach("request"); return snapshot() }
    func ask(_ command: PhotoQuestionCommand) -> AsyncThrowingStream<PhotoLifeAnswerUpdate, Error> {
        lock.withLock { _questions.append(command) }
        let updates = answer
        return AsyncThrowingStream { continuation in
            continuation.yield(PhotoLifeAnswerUpdate(text: "", toolCalls: [], toolsRunning: false, sent: true,
                receipt: MessageReceipt(messageId: command.id + "/user", submissionId: command.id + "/run")))
            for update in updates { continuation.yield(update) }
            continuation.finish()
        }
    }
    func ask(_ question: String, deviceID: String) -> AsyncThrowingStream<PhotoLifeAnswerUpdate, Error> {
        let updates = answer
        return AsyncThrowingStream { continuation in for update in updates { continuation.yield(update) }; continuation.finish() }
    }
}

/// contracts/photo-life.md on the iPhone: the evidence, the visibility rule, and the model's order of things.
@MainActor final class PhotoLifeTests: XCTestCase {
    private let device = "0f8fad5b-d9cb-469f-a165-70867728950e"

    /// The index as the package reports it: Oakland as home, Tokyo with `tokyo` photos behind `fingerprint`, tennis, a dog.
    private func summary(tokyo: Int = 212, fingerprint: String = "t1", indexed: Int = 1840, extra: String = "") -> String {
        """
        {"library":{"indexed":\(indexed),"photos":\(indexed - 20),"videos":20,"screenshots":0,"firstDay":"2024-08-01","lastDay":"2026-11-14"},
         "home":{"city":"Oakland","countryCode":"US"},"analysisVersion":"0123456789abcdef",
         "groups":[
          {"id":"interest:sports.racket.tennis","kind":"interest","title":"Tennis","photoCount":37,"dayCount":14,"firstDay":"2025-04-12","lastDay":"2026-10-26","facts":{"status":"active","days":"14","daysLastYear":"11","path":"Sports > Racket Sports > Tennis"},"sampleAssetIDs":["TEN-1/L0/001","TEN-2/L0/001"],"membersFingerprint":"n1"},
          {"id":"city:oakland|us","kind":"city","title":"Oakland, US","photoCount":900,"dayCount":300,"firstDay":"2024-08-01","lastDay":"2026-11-14","facts":{"city":"Oakland","countryCode":"US"},"sampleAssetIDs":["OAK-1/L0/001"],"membersFingerprint":"o1"},
          {"id":"city:tokyo|jp","kind":"city","title":"Tokyo, JP","photoCount":\(tokyo),"dayCount":9,"firstDay":"2026-03-01","lastDay":"2026-03-09","facts":{"city":"Tokyo","countryCode":"JP"},"sampleAssetIDs":["TOK-1/L0/001","TOK-2/L0/001"],"membersFingerprint":"\(fingerprint)"},
          {"id":"label:dog","kind":"label","title":"Dog","photoCount":80,"dayCount":30,"firstDay":"2025-01-01","lastDay":"2026-11-01","facts":{},"sampleAssetIDs":["DOG-1/L0/001"],"membersFingerprint":"d1"},
          {"id":"label:church","kind":"label","title":"Church","photoCount":12,"dayCount":6,"firstDay":"2025-01-01","lastDay":"2026-11-01","facts":{},"sampleAssetIDs":["CH-1/L0/001"],"membersFingerprint":"c1"},
          {"id":"people","kind":"people","title":"People","photoCount":400,"dayCount":200,"firstDay":"2024-08-01","lastDay":"2026-11-14","facts":{"groups":"6","photosWithTwoOrMore":"120"},"sampleAssetIDs":[],"membersFingerprint":"p1"}\(extra)
         ]}
        """
    }
    private func decoded(_ json: String) throws -> LifeSummary { try JSONDecoder().decode(LifeSummary.self, from: Data(json.utf8)) }
    private let scope = PhotoLifeEvidenceBuilder.Scope(allPhotos: false, people: false, limitedAccess: true, complete: false, total: 5400)


    func testEvidenceIsTextWithCountsAndNoPhotoLeavesInIt() throws {
        let evidence = PhotoLifeEvidenceBuilder.build(try decoded(summary()), scope: scope)
        XCTAssertEqual(evidence.items.map(\.id), ["home", "interest:sports.racket.tennis", "city:oakland|us", "city:tokyo|jp", "label:dog"], "home first; the sensitive label and, without grouping, people are left out")
        let tokyo = try XCTUnwrap(evidence.items.first { $0.id == "city:tokyo|jp" })
        XCTAssertEqual([tokyo.kind, tokyo.title, tokyo.text], ["place", "Tokyo, JP", "Tokyo, JP: 212 photos on 9 days, 2026-03-01 to 2026-03-09"])
        XCTAssertEqual(evidence.items.first?.text, "Home: most everyday photos are taken in Oakland, US")
        XCTAssertEqual(evidence.items[1].text, "Tennis (Sports > Racket Sports > Tennis): 14 days with photos, 11 in the last year, 2025-04-12 to 2026-10-26, active now")
        XCTAssertEqual(evidence.coverage, PhotoLife.Coverage(indexed: 1840, total: 5400, photos: 1820, videos: 20, screenshots: 0, oldest: "2024-08-01", newest: "2026-11-14", scope: "recent", access: "limited", people: false, places: true, complete: false))
        var chosen = scope; chosen.chosen = true
        XCTAssertEqual(PhotoLifeEvidenceBuilder.build(try decoded(summary()), scope: chosen).coverage.scope, "chosen", "only the photos the person chose")
        XCTAssertEqual(PhotoLifeProfileLine.coverage(PhotoLifeEvidenceBuilder.build(try decoded(summary()), scope: chosen).coverage, indexedNow: nil, device: "iPhone")?.contains("only the photos you chose"), true)
        // What goes out names no photo: the identifiers stay in `photos`, on the iPhone.
        let sent = String(decoding: PhotoLifeEvidence.canonical(analysisVersion: evidence.analysisVersion, coverage: evidence.coverage, items: evidence.items), as: UTF8.self)
        for id in ["TOK-1", "TEN-1", "OAK-1", "DOG-1", "L0/001", "t1", "Church"] { XCTAssertFalse(sent.contains(id), "\(id) is in the evidence") }
        XCTAssertEqual(evidence.photos["city:tokyo|jp"], ["TOK-1/L0/001", "TOK-2/L0/001"])
        XCTAssertNil(evidence.photos["label:church"])
        XCTAssertEqual(evidence.revision.count, 64)
        // People are counted only when the person turned grouping on.
        var grouped = scope; grouped.people = true
        XCTAssertEqual(PhotoLifeEvidenceBuilder.build(try decoded(summary()), scope: grouped).items.last?.text, "People: 400 photos show faces, 120 with two or more; 6 people appear in more than one photo")
    }

    func testAnItemsHashFollowsItsCountsAndTheExactPhotosBehindIt() throws {
        let first = PhotoLifeEvidenceBuilder.build(try decoded(summary()), scope: scope)
        let same = PhotoLifeEvidenceBuilder.build(try decoded(summary()), scope: scope)
        XCTAssertEqual(first, same); XCTAssertEqual(first.revision, same.revision)
        let fewer = PhotoLifeEvidenceBuilder.build(try decoded(summary(tokyo: 1)), scope: scope)
        let swapped = PhotoLifeEvidenceBuilder.build(try decoded(summary(fingerprint: "t2")), scope: scope)
        for changed in [fewer, swapped] {
            XCTAssertNotEqual(changed.hash(of: "city:tokyo|jp"), first.hash(of: "city:tokyo|jp"))
            XCTAssertEqual(changed.hash(of: "label:dog"), first.hash(of: "label:dog"), "an item whose photos did not change keeps its version")
            XCTAssertNotEqual(changed.revision, first.revision)
            XCTAssertTrue(PhotoLifeModel.narrowed(from: first, to: changed))
        }
        XCTAssertEqual(swapped.items.first { $0.id == "city:tokyo|jp" }?.photos, 212, "the same count over other photos is another version")
        let grown = PhotoLifeEvidenceBuilder.build(try decoded(summary(tokyo: 300, fingerprint: "t3", indexed: 2000)), scope: scope)
        XCTAssertFalse(PhotoLifeModel.narrowed(from: first, to: grown), "more photos is not a narrowing")
        // The photos behind an item are given only for the version a statement cites.
        let hash = try XCTUnwrap(first.hash(of: "city:tokyo|jp"))
        XCTAssertEqual(first.photos(item: "city:tokyo|jp", hash: hash), ["TOK-1/L0/001", "TOK-2/L0/001"])
        XCTAssertNil(fewer.photos(item: "city:tokyo|jp", hash: hash), "other photos never stand behind an older statement")
    }

    func testTheRules() throws {
        let evidence = PhotoLifeEvidenceBuilder.build(try decoded(summary()), scope: scope)
        let tokyo = PhotoLife.EvidenceRef(source: "mine", item: "city:tokyo|jp", hash: evidence.hash(of: "city:tokyo|jp")!)
        let other = PhotoLife.EvidenceRef(source: "theirs", item: "city:paris|fr", hash: "00")
        let mine = PhotoLife.Statement(text: "Nine days in Tokyo.", evidence: [tokyo]), both = PhotoLife.Statement(text: "Tokyo and Paris.", evidence: [tokyo, other])
        XCTAssertTrue(PhotoLifeRules.stands(mine, sourceID: "mine", local: evidence))
        XCTAssertFalse(PhotoLifeRules.stands(mine, sourceID: "mine", local: nil), "no evidence here: nothing that rests on this iPhone stands")
        XCTAssertFalse(PhotoLifeRules.stands(mine, sourceID: "mine", local: PhotoLifeEvidenceBuilder.build(try decoded(summary(tokyo: 1)), scope: scope)))
        XCTAssertTrue(PhotoLifeRules.stands(PhotoLife.Statement(text: "Paris.", evidence: [other]), sourceID: "mine", local: nil), "another device's items are the server's to judge")
        XCTAssertEqual(PhotoLifeRules.photos(for: both, sourceID: "mine", local: evidence), ["TOK-1/L0/001", "TOK-2/L0/001"], "only this iPhone's photos")
        XCTAssertEqual(PhotoLifeRules.photos(for: both, sourceID: "mine", local: nil), [])
        // During a long run: at the first batch, then each time the indexed count doubled; after it, on any change.
        XCTAssertEqual([(100, nil, true), (150, 100, true), (200, 100, true), (0, nil, true), (150, 100, false), (100, 100, false)].map { PhotoLifeRules.uploadDue(indexed: $0.0, lastUploaded: $0.1, running: $0.2) },
                       [true, false, true, false, true, false])
    }

    func testPhotoLinksNameTheirDeviceOrNothing() {
        let answer = "You ate at two places. [2 photos from Lisbon](ai.impo://photos/\(device)/AAA/L0/001,BBB/L0/001) and [more](ai.impo://photos/) and [raw](ai.impo://photos/CCC/L0/001)."
        XCTAssertEqual(PhotoLifeRules.photoLinks(in: answer), [
            .init(label: "2 photos from Lisbon", deviceID: device, ids: ["AAA/L0/001", "BBB/L0/001"]),
            .init(label: "more", deviceID: nil, ids: []),
            .init(label: "raw", deviceID: nil, ids: []),
        ], "an address without a device opens nothing")
        XCTAssertEqual(PhotoLifeRules.withoutPhotoLinks(answer), "You ate at two places. 2 photos from Lisbon and more and raw.")
        XCTAssertNil(PhotoLifeRules.photoLinkTarget("ai.impo://reply"))
        // In a chat reply only this iPhone's own links are links; another device's, an empty one and an ungrounded one are text.
        let other = "11111111-2222-3333-4444-555555555555"
        let reply = answer + " [theirs](ai.impo://photos/\(other)/AAA/L0/001)"
        XCTAssertEqual(ReplyParts.photoLinks(in: reply, device: device.uppercased()), ["ai.impo://photos/\(device)/aaa/l0/001,bbb/l0/001": .init(label: "2 photos from Lisbon", deviceID: device, ids: ["AAA/L0/001", "BBB/L0/001"])])
        XCTAssertEqual(ReplyParts.photoLinks(in: reply, device: other).values.map(\.label), ["theirs"])
        XCTAssertEqual(ReplyParts.photoLinks(in: reply, device: nil), [:], "an iPhone that is not registered opens nothing")
        XCTAssertEqual(ReplyParts.photoLinks(in: reply, device: "22222222-2222-3333-4444-555555555555"), [:])
        XCTAssertEqual(PhotoLifeRules.photoLinkTarget("ai.impo://photos/\(device.uppercased())/X/L0/001")?.deviceID, device)
    }


    private final class Made { var fake: FakePhotoIndex? }
    private struct Fixture {
        let model: PhotoLifeModel, index: MyPhotosIndex, photos: () -> FakePhotoIndex, server: FakeLifeServer, account: MyPhotosIndex.Account, base: URL
        let make: () -> PhotoLifeModel
    }

    private final class Knobs { var consent: Bool? = true; var deviceID: String?; var prepare: (@MainActor () async -> Void)?; var rejectReceiptWrites = false; var rejectedWrites = 0 }

    private func fixture(consent: Bool? = true, summary json: String? = nil, knobs: Knobs? = nil) async throws -> Fixture {
        let base = FileManager.default.temporaryDirectory.appendingPathComponent("PhotoLifeTests-\(UUID().uuidString)")
        addTeardownBlock { try? FileManager.default.removeItem(at: base) }
        let log = EventLog(), secrets = SecretStores(), made = Made()
        let first = json ?? summary()
        let index = MyPhotosIndex(base: base, secrets: { secrets.store($0) }) { _, _, _, _ in
            let fake = FakePhotoIndex(name: "index", log: log)
            fake.enabled = true; fake.summaryJSON = first
            made.fake = fake
            return fake
        }
        let account = MyPhotosIndex.Account(scope: "https://impo.test/|clerk:alice", endpoint: URL(string: "https://impo.test")!)
        index.use(account)
        await index.continueIfNeeded()
        var ready = IndexSummary(); ready.indexedCount = 1840; ready.isSearchable = true
        made.fake?.emit(.ready(summary: ready))
        for _ in 0..<500 where !index.state.isSearchable { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertTrue(index.state.isSearchable && index.isEnabled)
        let server = FakeLifeServer(), device = self.device
        if let knobs { knobs.consent = consent; knobs.deviceID = device }
        let make = { PhotoLifeModel(index: index, services: PhotoLifeServices(transport: { server.online ? server : nil }, deviceID: { knobs.map(\.deviceID) ?? device }, aiConsent: { knobs.map(\.consent) ?? consent }, prepare: { await knobs?.prepare?() }, saveQuestion: { url, data in
            if knobs?.rejectReceiptWrites == true, (try JSONDecoder().decode(PhotoQuestionCommand.self, from: data)).receipt != nil {
                knobs?.rejectedWrites += 1
                throw CocoaError(.fileWriteNoPermission)
            }
            try data.write(to: url, options: .atomic)
        }), device: "iPhone") }
        let model = make()
        model.use(account)
        return Fixture(model: model, index: index, photos: { made.fake! }, server: server, account: account, base: base, make: make)
    }

    /// The profile the server holds: one statement on this iPhone's Tokyo item as `evidence` has it, one on another device's.
    private func profile(_ f: Fixture, tokyoHash: String, other: String? = nil) {
        var fields = ["travel": [PhotoLife.Statement(text: "You spent nine days in Tokyo.", evidence: [.init(source: "source-\(device)", item: "city:tokyo|jp", hash: tokyoHash)])]]
        if let other { fields["places"] = [PhotoLife.Statement(text: "You were in Paris.", evidence: [.init(source: other, item: "city:paris|fr", hash: "aa")])] }
        f.server.set(profile: PhotoLife.Profile(status: "ready", fields: fields), evidence: [:])
    }

    private func on(_ f: Fixture) async throws -> String {
        f.model.turnOn()
        await f.model.settle()
        XCTAssertTrue(f.model.profileOn)
        let hash = try XCTUnwrap(f.model.evidence?.hash(of: "city:tokyo|jp"))
        profile(f, tokyoHash: hash)
        f.model.refresh(); await f.model.settle()
        return hash
    }

    func testTurningOnOpensAnEpochAndSendsTheEvidenceOfNow() async throws {
        let f = try await fixture()
        XCTAssertFalse(f.model.profileOn)
        _ = try await on(f)
        XCTAssertEqual(Array(f.server.calls.prefix(2)), ["open 0", "put 1.1"])
        let stored = try XCTUnwrap(f.server.stored(device))
        XCTAssertEqual([stored.epoch, stored.sequence], [1, 1])
        XCTAssertEqual(stored.items.map(\.id), f.model.evidence?.items.map(\.id))
        XCTAssertEqual(f.model.statements.fields.map(\.key), ["travel"])
        XCTAssertEqual(f.model.photos(for: f.model.statements.fields[0].statements[0]), ["TOK-1/L0/001", "TOK-2/L0/001"])
        // The same evidence again sends nothing.
        f.model.indexChanged(.runEnded); await f.model.settle()
        XCTAssertEqual(f.server.calls.filter { $0.hasPrefix("put") }, ["put 1.1"])
        // Without AI consent nothing is opened.
        let refused = try await fixture(consent: false)
        refused.model.turnOn(); await refused.model.settle()
        XCTAssertEqual(refused.server.calls, []); XCTAssertFalse(refused.model.profileOn)
    }

    func testOffIsOffAtOnceAlsoWhileAnUploadIsUnderWay() async throws {
        let f = try await fixture()
        _ = try await on(f)
        // New evidence is on its way to the server and hangs there.
        let gate = Gate()
        f.server.putGate = gate
        f.photos().summaryJSON = summary(tokyo: 300, fingerprint: "t9", indexed: 2000)
        f.model.indexChanged(.runEnded)
        for _ in 0..<500 where await gate.waiting == 0 { try? await Task.sleep(nanoseconds: 2_000_000) }
        // The person deletes the profile: off in the same call, with the upload still hanging.
        f.model.turnOff()
        XCTAssertFalse(f.model.profileOn)
        XCTAssertNil(f.model.evidence)
        XCTAssertEqual(f.model.statements.fields.count, 0, "what rests on this iPhone is hidden before the server knows")
        XCTAssertEqual(f.model.statements.hidden, 1)
        XCTAssertEqual(f.model.pending, .withdrawal)
        XCTAssertEqual(f.model.photos(for: PhotoLife.Statement(text: "x", evidence: [.init(source: "source-\(device)", item: "city:tokyo|jp", hash: "any")])), [])
        // The index changes again: nothing more is computed for sending.
        f.model.indexChanged(.runEnded); f.model.indexChanged(.library)
        await gate.release()
        await f.model.settle()
        XCTAssertFalse(f.model.profileOn, "the late answer of the upload turns nothing back on")
        XCTAssertEqual(f.server.calls.filter { $0.hasPrefix("put") }.count, 2, "no upload after the off")
        XCTAssertEqual(f.server.calls.last, "withdraw 1")
        XCTAssertEqual(f.server.stored(device)?.open, false)
        XCTAssertNil(f.model.pending)
        XCTAssertFalse(FileManager.default.fileExists(atPath: f.index.storage(scope: f.account.scope).root.appendingPathComponent("impo-life-evidence.json").path))
    }

    func testANarrowingHidesWhatRestedOnItWithoutAConnectionAndBeforeASlowOne() async throws {
        let f = try await fixture()
        let hash = try await on(f)
        XCTAssertEqual(f.model.statements.fields.count, 1)
        // Offline. The person's selection shrinks: Tokyo is 1 photo now.
        f.server.online = false
        f.photos().summaryJSON = summary(tokyo: 1)
        f.model.indexChanged(.library)
        XCTAssertTrue(f.model.suspended, "suspended in the same call")
        XCTAssertEqual(f.model.statements.fields.count, 0, "nothing that rests on this iPhone is shown until it was read again")
        await f.model.settle()
        XCTAssertFalse(f.model.suspended)
        XCTAssertNotEqual(f.model.evidence?.hash(of: "city:tokyo|jp"), hash)
        XCTAssertEqual(f.model.statements.fields.count, 0, "the statement about 212 photos does not come back for 1 photo")
        XCTAssertEqual(f.model.pending, .upload)
        // Back online: the pending evidence goes out, one above the watermark.
        f.server.online = true
        f.model.indexChanged(.foreground); await f.model.settle()
        XCTAssertEqual(f.server.calls.last { $0.hasPrefix("put") }, "put 1.2")
        XCTAssertNil(f.model.pending)

        // A slow network does not hold the local reading back: the read of the server hangs, the narrowing still lands.
        let gate = Gate()
        f.server.viewGate = gate
        f.model.refresh()
        for _ in 0..<500 where await gate.waiting == 0 { try? await Task.sleep(nanoseconds: 2_000_000) }
        profile(f, tokyoHash: try XCTUnwrap(f.model.evidence?.hash(of: "city:tokyo|jp")))
        f.photos().summaryJSON = summary(tokyo: 1, fingerprint: "t5")
        f.model.indexChanged(.library)
        XCTAssertTrue(f.model.suspended)
        for _ in 0..<500 where f.model.suspended { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertFalse(f.model.suspended, "computed again while the network call still hangs")
        let stillWaiting = await gate.waiting
        XCTAssertEqual(stillWaiting, 1)
        await gate.release(); await f.model.settle()
        // An unchanged library restores what stood.
        profile(f, tokyoHash: try XCTUnwrap(f.model.evidence?.hash(of: "city:tokyo|jp")))
        f.model.refresh(); await f.model.settle()
        XCTAssertEqual(f.model.statements.fields.count, 1)
        f.model.indexChanged(.library)
        XCTAssertEqual(f.model.statements.fields.count, 0)
        await f.model.settle()
        XCTAssertEqual(f.model.statements.fields.count, 1)
    }

    func testDeleteProfileForEveryDeviceHidesAtOnceIsKeptOfflineAndNeverErasesAReopenedSource() async throws {
        let f = try await fixture()
        let hash = try await on(f)
        f.server.add(source: "other", device: "another-iphone", epoch: 4)
        profile(f, tokyoHash: hash, other: "other")
        f.model.refresh(); await f.model.settle()
        XCTAssertEqual(f.model.statements.fields.map(\.key), ["places", "travel"])
        // Offline, the person deletes the profile for every device.
        f.server.online = false
        f.model.eraseEverywhere()
        XCTAssertEqual(f.model.statements.fields.count, 0, "the other iPhone's statement is hidden at once too")
        XCTAssertEqual(f.model.statements.hidden, 2)
        XCTAssertEqual(f.model.local.eraseEpochs, ["source-\(device)": 1, "other": 4])
        XCTAssertNil(f.model.local.withdrawEpoch, "this iPhone's source is part of the erase")
        await f.model.settle()
        XCTAssertEqual(f.model.pending, .withdrawal)
        // The app restarts: what waits is still there, and still hides.
        let again = f.make()
        again.use(f.account)
        XCTAssertEqual(again.local.eraseEpochs, ["source-\(device)": 1, "other": 4])
        XCTAssertEqual(again.pending, .withdrawal)
        // Online again: both sources are withdrawn in the epochs the person saw.
        f.server.online = true
        again.indexChanged(.foreground); await again.settle()
        XCTAssertTrue(f.server.calls.contains("erase other@4,source-\(device)@1"))
        XCTAssertEqual([f.server.stored(device)?.open, f.server.stored("another-iphone")?.open], [false, false])
        XCTAssertNil(again.local.eraseEpochs); XCTAssertNil(again.pending)
        // The person turns the profile on again. The old erase arriving once more touches nothing.
        again.turnOn(); await again.settle()
        XCTAssertEqual(f.server.stored(device)?.epoch, 3)
        _ = try await f.server.erase(["source-\(device)": 1, "other": 4])
        XCTAssertEqual(f.server.stored(device)?.open, true)
    }

    /// What waits for the server goes out by itself when the server can be reached again: no tab switch, no return
    /// to the app, no further tap. A read of the view sends it too.
    func testWhatWaitsGoesOutWhenTheServerIsBack() async throws {
        PhotoLifeModel.retryStep = 10_000_000
        defer { PhotoLifeModel.retryStep = 1_000_000_000 }
        let f = try await fixture()
        _ = try await on(f)
        // Offline: Photos access is taken away. Off here at once; the server still holds the source.
        f.server.online = false
        f.model.indexUnavailable()
        await f.model.settle()
        XCTAssertEqual(f.model.pending, .withdrawal)
        XCTAssertEqual(f.server.stored(device)?.open, true, "the server does not know yet")
        XCTAssertEqual(f.model.pending?.text(device: f.model.device), "Your profile is hidden here and will be deleted from Impo when this iPhone is online.")
        // The server is back. Nothing else happens on the iPhone.
        f.server.online = true
        for _ in 0..<500 where f.model.pending != nil { try? await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertNil(f.model.pending)
        XCTAssertEqual(f.server.stored(device)?.open, false)
        XCTAssertEqual(f.server.calls.last { $0.hasPrefix("withdraw") }, "withdraw 1")

        // The same for evidence that waits: a read of the view sends it, without an index change.
        f.model.turnOn(); await f.model.settle()
        f.server.online = false
        f.photos().summaryJSON = summary(tokyo: 5, fingerprint: "t8")
        f.model.indexChanged(.runEnded); await f.model.settle()
        XCTAssertEqual(f.model.pending, .upload)
        PhotoLifeModel.retryStep = 60_000_000_000 // the retry is far away: only the read can send it
        f.server.online = true
        let before = f.server.calls.filter { $0.hasPrefix("put") }.count
        f.model.refresh(); await f.model.settle()
        XCTAssertEqual(f.server.calls.filter { $0.hasPrefix("put") }.count, before + 1)
        XCTAssertNil(f.model.pending)
        // A withdrawal that waits when the app starts again is sent as well.
        f.server.online = false
        f.model.turnOff(); await f.model.settle()
        PhotoLifeModel.retryStep = 10_000_000
        let relaunched = f.make()
        relaunched.use(f.account)
        XCTAssertEqual(relaunched.pending, .withdrawal)
        f.server.online = true
        for _ in 0..<500 where relaunched.pending != nil { try? await Task.sleep(nanoseconds: 10_000_000) }
        XCTAssertEqual(f.server.stored(device)?.open, false)
    }

    func testAnAccountThatComesBackGetsNoAnswerOfItsEarlierSignIn() async throws {
        let f = try await fixture()
        let bob = MyPhotosIndex.Account(scope: "https://impo.test/|clerk:bob", endpoint: URL(string: "https://impo.test")!)
        // Alice's first sign-in asks to open; the answer hangs.
        let gate = Gate()
        f.server.openGate = gate
        f.model.turnOn()
        for _ in 0..<500 where await gate.waiting == 0 { try? await Task.sleep(nanoseconds: 2_000_000) }
        f.model.use(bob)
        f.model.use(f.account)
        XCTAssertFalse(f.model.profileOn)
        await gate.release()
        try? await Task.sleep(nanoseconds: 50_000_000)
        await f.model.settle()
        XCTAssertFalse(f.model.profileOn, "the open of the earlier sign-in turns nothing on in this one")
        XCTAssertNil(f.model.evidence)
        XCTAssertEqual(f.server.calls.filter { $0.hasPrefix("put") }, [])
        XCTAssertEqual(f.model.phase, .idle)
        // The server did open the source for that command; this sign-in holds nothing behind it and withdraws it.
        f.model.refresh(); await f.model.settle()
        XCTAssertEqual(f.server.stored(device)?.open, false)
    }

    func testTheServerIsTheRecord() async throws {
        let f = try await fixture()
        _ = try await on(f)
        // Deleted from another client: off here, with nothing to withdraw.
        _ = try await f.server.erase(["source-\(device)": 1])
        f.model.refresh(); await f.model.settle()
        XCTAssertFalse(f.model.profileOn); XCTAssertNil(f.model.pending)
        XCTAssertEqual(f.model.local.epoch, 2)
        // An upload for an epoch the server no longer has open turns the profile off here.
        f.model.turnOn(); await f.model.settle()
        XCTAssertEqual(f.server.stored(device)?.epoch, 3)
        _ = try await f.server.withdraw(deviceID: device, epoch: 3)
        f.photos().summaryJSON = summary(tokyo: 250, fingerprint: "t7")
        f.model.indexChanged(.runEnded); await f.model.settle()
        XCTAssertFalse(f.model.profileOn)
        XCTAssertEqual(f.server.stored(device)?.open, false)
        // A higher watermark than this iPhone remembers: the evidence goes out one above it.
        f.model.turnOn(); await f.model.settle()
        XCTAssertEqual(f.server.calls.last { $0.hasPrefix("put") }, "put 5.3")
    }

    func testAnAnswersPhotosOpenOnlyForThisIPhoneAndTheToolCallsOfItsTurn() async throws {
        let f = try await fixture()
        _ = await f.index.runTool("search_photos", arguments: [:], timeZone: .current, toolCallID: "call-1") { true }
        XCTAssertEqual(f.index.photos(returnedTo: ["call-1"], among: ["x"]), [], "the fake tool result names no photo")
        f.photos().toolJSON = #"{"total":2,"photos":[{"asset_id":"AAA/L0/001"},{"asset_id":"BBB/L0/001"}],"groups":[{"sample_asset_ids":["CCC/L0/001"]}]}"#
        _ = await f.index.runTool("search_photos", arguments: [:], timeZone: .current, toolCallID: "call-2") { true }
        XCTAssertEqual(f.index.photos(returnedTo: ["call-2"], among: ["BBB/L0/001", "ZZZ/L0/001", "CCC/L0/001"]), ["BBB/L0/001", "CCC/L0/001"])
        let other = "11111111-2222-3333-4444-555555555555"
        let text = "Two places. [Lisbon](ai.impo://photos/\(device)/AAA/L0/001,ZZZ/L0/001) [other phone](ai.impo://photos/\(other)/AAA/L0/001) [none](ai.impo://photos/)"
        f.server.answer = [.init(text: "Two", toolCalls: ["call-2"], toolsRunning: true), .init(text: text, toolCalls: ["call-2"], toolsRunning: false)]
        f.model.ask("Where did I eat in Lisbon?")
        for _ in 0..<500 where f.model.asked?.working != false { try? await Task.sleep(nanoseconds: 2_000_000) }
        let asked = try XCTUnwrap(f.model.asked)
        XCTAssertTrue(asked.sent, "the recap opens Main Chat only after the transport accepted the command")
        XCTAssertEqual(asked.answer, "Two places. Lisbon other phone none")
        XCTAssertEqual(asked.photos, [.init(id: 0, label: "Lisbon", ids: ["AAA/L0/001"])], "this iPhone's link, and only the photos it returned in this turn")
        // The same answer for a turn whose tool calls this iPhone did not serve opens nothing.
        f.server.answer = [.init(text: text, toolCalls: ["call-9"], toolsRunning: false)]
        f.model.ask("Again?")
        for _ in 0..<500 where f.model.asked?.working != false { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertEqual(f.model.asked?.photos, [])
    }

    /// Nothing is refused silently: a question or the profile that cannot start says why, and works on the next try
    /// once the reason is gone. The question is not thrown away.
    func testAQuestionOrTheProfileThatCannotStartSaysWhy() async throws {
        let knobs = Knobs()
        let f = try await fixture(knobs: knobs)
        f.server.answer = [.init(text: "Two cats.", toolCalls: [], toolsRunning: false)]
        // The account's profile was not read yet (the app started without a connection): consent is unknown.
        knobs.consent = nil
        XCTAssertEqual(f.model.block, .consentUnknown)
        XCTAssertFalse(f.model.ask("How many cats?"))
        XCTAssertEqual(f.model.asked, .init(question: "How many cats?", working: false, failed: "Couldn't check your account yet. Check your connection and try again."))
        XCTAssertEqual(f.model.asked?.answered, false, "nothing was sent: there is no answer in the chat to point at")
        XCTAssertEqual(f.model.asked?.sent, false, "a blocked question stays in Photo Recap for retry")
        f.model.turnOn()
        XCTAssertEqual(f.model.phase, .failed("Couldn't check your account yet. Check your connection and try again."))
        XCTAssertEqual(f.server.calls, [], "and nothing was sent")
        // AI processing is off, the iPhone is offline, or it is not registered yet: each has its own words.
        knobs.consent = false
        XCTAssertFalse(f.model.ask("How many cats?"))
        XCTAssertEqual(f.model.asked?.failed, "Allow AI processing in Settings > Privacy & AI data first.")
        knobs.consent = true; f.server.online = false
        XCTAssertFalse(f.model.ask("How many cats?"))
        XCTAssertEqual(f.model.asked?.failed, "Impo isn't connected to your account right now. Try again in a moment.")
        f.server.online = true; knobs.deviceID = nil
        XCTAssertFalse(f.model.ask("How many cats?"))
        XCTAssertEqual(f.model.asked?.failed, "This iPhone isn't connected to Impo yet. Try again in a moment.")
        f.model.turnOn()
        XCTAssertEqual(f.model.phase, .failed("This iPhone isn't connected to Impo yet. Try again in a moment."))
        // The reason is gone: the same question goes out, and the profile turns on.
        knobs.deviceID = device
        XCTAssertNil(f.model.block)
        XCTAssertTrue(f.model.ask("How many cats?"))
        for _ in 0..<500 where f.model.asked?.working != false { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertEqual(f.model.asked?.answer, "Two cats."); XCTAssertNil(f.model.asked?.failed)
        XCTAssertEqual(f.model.asked?.answered, true)
        // While it is being written, and when it failed half way, there is no answer to point at either.
        XCTAssertFalse(PhotoLifeModel.Asked(question: "q", answer: "Two", working: true).answered)
        XCTAssertFalse(PhotoLifeModel.Asked(question: "q", answer: "Two", working: false, failed: "Couldn't get an answer. Check your connection and try again.").answered)
        XCTAssertFalse(PhotoLifeModel.Asked(question: "q", working: false).answered)
        f.model.turnOn(); await f.model.settle()
        XCTAssertTrue(f.model.profileOn)
        XCTAssertFalse(f.model.ask("   "), "an empty question is no question")
    }

    func testUnreadablePhotoQuestionKeepsOriginalFileAndBlocksReplacementUntilReload() async throws {
        let f = try await fixture()
        let file = f.index.storage(scope: f.account.scope).root.appendingPathComponent("impo-photo-question.json")
        try FileManager.default.createDirectory(at: file.deletingLastPathComponent(), withIntermediateDirectories: true)
        let raw = Data("{unreadable".utf8); try raw.write(to: file)
        let reopened = f.make(); reopened.use(f.account)
        XCTAssertNotNil(reopened.questionRecovery)
        XCTAssertFalse(reopened.ask("Keep draft")); XCTAssertEqual(try Data(contentsOf: file), raw)
        XCTAssertTrue(f.server.questions.isEmpty)
        let command = PhotoQuestionCommand(scope: f.account.scope, id: "photos-ask:original", text: "Original", deviceID: device,
            context: .current(), delivery: OutgoingDelivery(scope: f.account.scope, clientId: "photos-ask:original", text: "Original"))
        try JSONEncoder().encode(command).write(to: file)
        reopened.reloadSavedQuestion()
        XCTAssertNil(reopened.questionRecovery); XCTAssertEqual(reopened.outgoingMessage?.id, command.id)
        XCTAssertTrue(f.server.questions.isEmpty)
    }

    func testAcceptedPhotoQuestionStillReadsAndResumesWhenReceiptPersistenceFails() async throws {
        let knobs = Knobs()
        let f = try await fixture(knobs: knobs)
        knobs.rejectReceiptWrites = true
        f.server.answer = [.init(text: "The accepted reply", toolCalls: [], toolsRunning: false)]
        XCTAssertTrue(f.model.ask("What happened?"))
        for _ in 0..<500 where f.model.asked?.working != false { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertGreaterThan(knobs.rejectedWrites, 0)
        XCTAssertEqual(f.model.outgoingMessage?.delivery?.phase, .accepted)
        XCTAssertEqual(f.model.asked?.answer, "The accepted reply"); XCTAssertNil(f.model.asked?.failed)
        XCTAssertTrue(f.model.retryAsk())
        for _ in 0..<500 where f.model.asked?.working != false { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertEqual(f.server.questions.count, 2)
        XCTAssertEqual(f.server.questions.first?.id, f.server.questions.last?.id)
        XCTAssertNotNil(f.server.questions.last?.receipt)
        XCTAssertEqual(f.model.outgoingMessage?.delivery?.phase, .accepted); XCTAssertNil(f.model.asked?.failed)
    }

    /// After a launch without a connection the app does not know the account's AI consent, and this iPhone may not
    /// be registered yet. A tap reads both again, says so meanwhile, and then the question goes out.
    func testATapReadsAgainWhatIsNotKnownYetAndSaysSoMeanwhile() async throws {
        let knobs = Knobs()
        let f = try await fixture(knobs: knobs)
        f.server.answer = [.init(text: "Two cats.", toolCalls: [], toolsRunning: false)]
        knobs.consent = nil; knobs.deviceID = nil
        var shownWhileChecking = false, reads = 0
        knobs.prepare = { [device] in
            reads += 1
            shownWhileChecking = f.model.checking
            // The connection is back: the profile is read, and the registration answers a little later.
            knobs.consent = true
            Task { @MainActor in try? await Task.sleep(nanoseconds: 120_000_000); knobs.deviceID = device }
        }
        XCTAssertEqual(f.model.block, .consentUnknown)
        await f.model.prepare()
        XCTAssertTrue(shownWhileChecking, "the wait is visible"); XCTAssertFalse(f.model.checking)
        XCTAssertNil(f.model.block, "it waited for the registration")
        XCTAssertTrue(f.model.ask("How many cats?"))
        for _ in 0..<500 where f.model.asked?.working != false { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertEqual(f.model.asked?.answer, "Two cats.")
        // Nothing to read again when nothing stands in the way.
        await f.model.prepare()
        XCTAssertEqual(reads, 1)
        // Still no connection: the read changes nothing, the wait ends, and the reason is shown, with the question kept.
        knobs.consent = nil; knobs.prepare = { reads += 1 }
        await f.model.prepare()
        XCTAssertEqual(reads, 2); XCTAssertFalse(f.model.checking)
        XCTAssertFalse(f.model.ask("And dogs?"))
        XCTAssertEqual(f.model.asked, .init(question: "And dogs?", working: false, failed: "Couldn't check your account yet. Check your connection and try again."))
        // An iPhone that does not get registered is not waited for without end.
        knobs.consent = true; knobs.deviceID = nil
        let wait = PhotoLifeModel.registrationWait
        PhotoLifeModel.registrationWait = 100_000_000; defer { PhotoLifeModel.registrationWait = wait }
        await f.model.prepare()
        XCTAssertFalse(f.model.checking); XCTAssertEqual(f.model.block, .notConnected)
        // Nobody signed in: said, not ignored.
        f.model.use(nil)
        XCTAssertEqual(f.model.block, .noAccount)
        XCTAssertFalse(f.model.ask("And dogs?"))
        XCTAssertEqual(f.model.asked?.failed, "Impo isn't connected to your account right now. Try again in a moment.")
    }


    /// The profile read at launch said the server has no photo models; they were turned on afterwards. Photo Recap
    /// reads the profile again when it opens, when the app comes back and on Check again, so Continue appears
    /// without closing the app. Build 270 read it only at launch.
    func testMyPhotosReadsAgainWhetherTheServerHasTheModels() async throws {
        let suite = "PhotoLifeTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        addTeardownBlock { defaults.removePersistentDomain(forName: suite) }
        PhotoModelsProfileProtocol.reset()
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [PhotoModelsProfileProtocol.self]
        let session = URLSession(configuration: config)
        addTeardownBlock { session.invalidateAndCancel() }
        let app = AppModel(defaults: defaults, session: session)
        addTeardownBlock { await app.drain() }
        app.useLiveBackend = true; app.backendURL = "http://127.0.0.1:39271"
        let read = await app.refreshProfile()
        XCTAssertTrue(read)
        XCTAssertFalse(app.photoModelsAvailable)
        // Photo Recap was never opened: nothing is read for it.
        await app.recheckPhotoModels()
        XCTAssertEqual(PhotoModelsProfileProtocol.profileReads.withLock { $0 }, 1)
        app.myPhotosShown()
        await app.recheckPhotoModels()
        XCTAssertEqual(PhotoModelsProfileProtocol.profileReads.withLock { $0 }, 2)
        XCTAssertFalse(app.photoModelsAvailable, "still off on the server")
        PhotoModelsProfileProtocol.available.withLock { $0 = true }
        await app.recheckPhotoModels()
        XCTAssertTrue(app.photoModelsAvailable, "the models are there: Continue is offered")
        // Known now: no more reads for it.
        await app.recheckPhotoModels()
        XCTAssertEqual(PhotoModelsProfileProtocol.profileReads.withLock { $0 }, 3)
        await app.region.settle()
    }

    // MARK: Search pages, progress and the device connection

    func testSearchPagesKeepTheirReasonsAndStartAgainWhenTheIndexChanged() async throws {
        let f = try await fixture()
        let fake = f.photos()
        fake.ids = (0..<130).map { "P\($0)" }
        fake.reasons = ["P0": "Shows ramen"]; fake.reading = "Tokyo · March 2026"
        let screen = MyPhotosScreen()
        screen.search("ramen in tokyo", in: f.index)
        for _ in 0..<500 where screen.searching { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertEqual([screen.matches?.count, screen.total], [60, 130])
        XCTAssertEqual(screen.matches?.first, .init(id: "P0", reason: "Shows ramen", duplicates: 0))
        XCTAssertEqual(screen.reading, "Tokyo · March 2026")
        XCTAssertTrue(screen.canLoadMore)
        screen.more(in: f.index)
        for _ in 0..<500 where screen.searching { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertEqual(screen.matches?.count, 120)
        // The index changed between two pages: the search starts again from the first.
        fake.ids = (0..<90).map { "Q\($0)" }
        screen.more(in: f.index)
        for _ in 0..<500 where screen.searching || screen.matches?.first?.id != "Q0" { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertEqual([screen.matches?.count, screen.total], [60, 90])
        XCTAssertEqual(fake.offsets, [0, 60, 120, 0])
    }

    func testProgressAndProfileWords() {
        var progress = IndexProgress(); progress.completed = 120; progress.total = 5400
        XCTAssertEqual(PhotoLifeProgress(.indexing(progress: progress), device: "iPhone"), .reading(done: 120, total: 5400, waiting: nil))
        XCTAssertTrue(PhotoLifeProgress(.indexing(progress: progress), device: "iPhone").usable, "what is read so far is usable")
        progress.waitingFor = .coolingDown
        XCTAssertEqual(PhotoLifeProgress(.indexing(progress: progress), device: "iPhone"), .reading(done: 120, total: 5400, waiting: "Waiting for the iPhone to cool down"))
        XCTAssertEqual(PhotoLifeProgress(.indexing(progress: progress), device: "iPad"), .reading(done: 120, total: 5400, waiting: "Waiting for the iPad to cool down"))
        var summary = IndexSummary(); summary.indexedCount = 2063
        XCTAssertEqual([PhotoLifeProgress(.paused(summary: summary), device: "iPhone"), PhotoLifeProgress(.unfinished(summary: summary), device: "iPhone"), PhotoLifeProgress(.ready(summary: summary), device: "iPhone")], [.paused(count: 2063), .unfinished(count: 2063), .upToDate(count: 2063)])
        XCTAssertFalse(PhotoLifeProgress(.needsPhotoAccess, device: "iPhone").usable); XCTAssertFalse(PhotoLifeProgress(.downloadingAssets(fraction: 0.5), device: "iPhone").usable)
        XCTAssertEqual(PhotoLifeProfileLine.text(status: "running", stale: false, hasContent: false, hidden: 0, pending: nil), "Writing your profile…")
        XCTAssertEqual(PhotoLifeProfileLine.text(status: "pending", stale: true, hasContent: true, hidden: 2, pending: nil), "Updating with your newer photos…")
        XCTAssertEqual(PhotoLifeProfileLine.text(status: "ready", stale: true, hasContent: true, hidden: 0, pending: nil), "Your photos changed. An update is on its way.")
        XCTAssertEqual(PhotoLifeProfileLine.text(status: "ready", stale: false, hasContent: true, hidden: 1, pending: nil), "1 statement is hidden because the photos behind it changed.")
        XCTAssertNil(PhotoLifeProfileLine.text(status: "ready", stale: false, hasContent: true, hidden: 0, pending: nil))
        XCTAssertEqual(PhotoLifeProfileLine.text(status: "ready", stale: false, hasContent: true, hidden: 0, pending: PhotoLifeModel.Pending.withdrawal.text(device: "iPhone")), PhotoLifeModel.Pending.withdrawal.text(device: "iPhone"))
        let coverage = PhotoLife.Coverage(indexed: 1840, total: 5400, photos: 1820, videos: 20, screenshots: 0, oldest: nil, newest: nil, scope: "recent", access: "limited", people: false, places: false, complete: false)
        XCTAssertEqual(PhotoLifeProfileLine.coverage(coverage, indexedNow: 2000, device: "iPhone"), "Based on 1840 photos on this iPhone · 160 newer not included yet · recent photos only · only the photos you selected")
        XCTAssertEqual(PhotoLifeProfileLine.coverage(coverage, indexedNow: 1840, device: "iPhone"), "Based on 1840 photos on this iPhone · 3560 not read yet · recent photos only · only the photos you selected")
        XCTAssertEqual(PhotoLifeProfileLine.coverage(coverage, indexedNow: 1840, device: "iPad"), "Based on 1840 photos on this iPad · 3560 not read yet · recent photos only · only the photos you selected")
    }

    /// Someone invited to a Family, without their own Impo and without any Main Chat: opening Photo Recap registers this
    /// iPhone for their own agent, which the profile and Ask need.
    func testOpeningMyPhotosConnectsThisIPhoneWithoutAMainChat() async throws {
        let suite = "PhotoLifeTests.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        addTeardownBlock { defaults.removePersistentDomain(forName: suite) }
        let app = AppModel(defaults: defaults, session: URLSession(configuration: .ephemeral))
        addTeardownBlock { await app.drain() }
        app.useLiveBackend = true; app.backendURL = "http://127.0.0.1:39251"
        XCTAssertFalse(app.personalSetUp)
        XCTAssertFalse(app.deviceConnectionStarted, "nothing connected the iPhone yet")
        app.myPhotosShown()
        XCTAssertTrue(app.deviceConnectionStarted)
        // The local development identity never passes a Clerk sign-in: the notice of a new tool call must still wake
        // the connection, or a question hangs at "waiting for the device" after the first read.
        XCTAssertEqual(app.deviceWakes, 0)
        app.sync.receive(.version(1))
        app.sync.receive(.changed(version: 2, resources: [SyncResource.deviceInvocations], deviceId: nil))
        for _ in 0..<500 where app.deviceWakes == 0 { try? await Task.sleep(nanoseconds: 2_000_000) }
        XCTAssertEqual(app.deviceWakes, 1)
        // Registered once: opening the screen again adds no second handler.
        app.myPhotosShown()
        app.sync.receive(.changed(version: 3, resources: [SyncResource.deviceInvocations], deviceId: nil))
        for _ in 0..<500 where app.deviceWakes < 2 { try? await Task.sleep(nanoseconds: 2_000_000) }
        try? await Task.sleep(nanoseconds: 50_000_000)
        XCTAssertEqual(app.deviceWakes, 2)
    }
}


/// An API whose profile says whether the server hands out the photo models; every other route is unavailable.
private final class PhotoModelsProfileProtocol: URLProtocol, @unchecked Sendable {
    static let available = OSAllocatedUnfairLock(initialState: false)
    static let profileReads = OSAllocatedUnfairLock(initialState: 0)
    static func reset() { available.withLock { $0 = false }; profileReads.withLock { $0 = 0 } }
    override class func canInit(with request: URLRequest) -> Bool { true }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func startLoading() {
        let profile = request.url?.path == "/api/v1/profile" && request.httpMethod == "GET"
        if profile { Self.profileReads.withLock { $0 += 1 } }
        let body = profile
            ? (Self.available.withLock { $0 } ? #"{"onboarded":true,"aiConsent":true,"photoModels":true}"# : #"{"onboarded":true,"aiConsent":true}"#)
            : #"{"error":{"code":"unavailable","message":"Unavailable","retryable":true}}"#
        let response = HTTPURLResponse(url: request.url!, statusCode: profile ? 200 : 503, httpVersion: nil, headerFields: ["Content-Type": "application/json"])!
        client?.urlProtocol(self, didReceive: response, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(body.utf8))
        client?.urlProtocolDidFinishLoading(self)
    }
    override func stopLoading() {}
}

@MainActor final class PhotoOutgoingTransportTests: XCTestCase {
    func testRetryKeepsPhotoIdentityDeviceContextAndReceiptResumesWithoutPost() async throws {
        let config = URLSessionConfiguration.ephemeral
        config.protocolClasses = [PhotoOutgoingProtocol.self]
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        PhotoOutgoingProtocol.reset()
        let client = InstantClient(baseURL: URL(string: "http://photo-outgoing.local")!, bearerToken: "test", session: session)
        let transport = LivePhotoLifeTransport(client: client)
        let id = "photos-ask:original"
        var command = PhotoQuestionCommand(scope: "alice/personal", id: id, text: "Where did I eat?", deviceID: "11111111-1111-4111-a111-111111111111",
            context: MessageClientContext(timeZone: "UTC", currentDate: "2026-11-27T10:00:00Z"), delivery: OutgoingDelivery(scope: "alice/personal", clientId: id, text: "Where did I eat?"))
        do { for try await _ in transport.ask(command) {}; XCTFail("The first admission must be uncertain") } catch {}
        PhotoOutgoingProtocol.allowAdmission()
        for try await update in transport.ask(command) { if let receipt = update.receipt { command.receipt = receipt } }
        XCTAssertNotNil(command.receipt)
        let posts = PhotoOutgoingProtocol.bodies()
        XCTAssertEqual(posts.count, 2)
        XCTAssertEqual(posts.first, posts.last)
        XCTAssertTrue(String(data: posts[0], encoding: .utf8)!.contains(id))
        for try await _ in transport.ask(command) {}
        XCTAssertEqual(PhotoOutgoingProtocol.bodies().count, 2)
    }
}
private final class PhotoOutgoingProtocol: URLProtocol, @unchecked Sendable {
    private final class State: @unchecked Sendable { let lock = NSLock(); var posts: [Data] = []; var allowed = false }
    private static let state = State()
    static func reset() { state.lock.withLock { state.posts = []; state.allowed = false } }
    static func allowAdmission() { state.lock.withLock { state.allowed = true } }
    static func bodies() -> [Data] { state.lock.withLock { state.posts } }
    override class func canInit(with request: URLRequest) -> Bool { request.url?.host == "photo-outgoing.local" }
    override class func canonicalRequest(for request: URLRequest) -> URLRequest { request }
    override func stopLoading() {}
    override func startLoading() {
        let url = request.url!
        if url.path.hasSuffix("/messages") {
            var bytes = request.httpBody ?? Data()
            if let stream = request.httpBodyStream, bytes.isEmpty {
                stream.open(); defer { stream.close() }
                var buffer = [UInt8](repeating: 0, count: 4096)
                while true { let n = stream.read(&buffer, maxLength: buffer.count); if n <= 0 { break }; bytes.append(contentsOf: buffer.prefix(n)) }
            }
            let canonical = try! JSONSerialization.data(withJSONObject: JSONSerialization.jsonObject(with: bytes), options: .sortedKeys)
            let allowed = Self.state.lock.withLock { Self.state.posts.append(canonical); return Self.state.allowed }
            respond(url, status: allowed ? 202 : 503, content: allowed ? "{\"messageId\":\"photo-user\",\"submissionId\":\"photo-run\"}" : "{\"error\":{\"code\":\"agent_unavailable\",\"message\":\"Signal failed\",\"retryable\":true}}", stream: false)
        } else {
            let chunks = ["{\"type\":\"start\",\"messageId\":\"photo-answer\"}", "{\"type\":\"finish\"}", "[DONE]"]
            respond(url, status: 200, content: chunks.map { "data: \($0)\n\n" }.joined(), stream: true)
        }
    }
    private func respond(_ url: URL, status: Int, content: String, stream: Bool) {
        var headers = ["Content-Type": stream ? "text/event-stream" : "application/json"]
        if stream { headers["x-vercel-ai-ui-message-stream"] = "v1" }
        client?.urlProtocol(self, didReceive: HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: headers)!, cacheStoragePolicy: .notAllowed)
        client?.urlProtocol(self, didLoad: Data(content.utf8)); client?.urlProtocolDidFinishLoading(self)
    }
}
