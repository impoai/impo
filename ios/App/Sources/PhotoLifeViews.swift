import InstantClient
import ManusUI
import Photos
import PhotoIntelligence
import PhotosUI
import SwiftUI

/// Where indexing is, in the words Photo Recap shows (pure, for the card and its tests).
enum PhotoLifeProgress: Equatable {
    case off
    case needsAccess
    case downloading(percent: Int)
    case reading(done: Int, total: Int, waiting: String?)
    case paused(count: Int)
    /// A run stopped before the index held every photo; what it finished is usable.
    case unfinished(count: Int)
    case upToDate(count: Int)
    case failed

    init(_ state: IndexingState, device: String) {
        switch state {
        case .notConfigured: self = .off
        case .needsPhotoAccess: self = .needsAccess
        case .downloadingAssets(let fraction): self = .downloading(percent: Int((fraction * 100).rounded()))
        case .preparing(let progress), .indexing(let progress):
            let waiting: String? = switch progress.waitingFor {
            case .coolingDown: String(localized: "Waiting for the \(device) to cool down")
            case .lowMemory: String(localized: "Waiting for free memory")
            case .network: String(localized: "Waiting for a connection")
            case .foreground: String(localized: "Continues when Impo is open")
            case nil: nil
            }
            self = .reading(done: progress.completed, total: progress.total, waiting: waiting)
        case .paused(let summary): self = .paused(count: summary.indexedCount)
        case .unfinished(let summary): self = .unfinished(count: summary.indexedCount)
        case .ready(let summary): self = .upToDate(count: summary.indexedCount)
        case .failed: self = .failed
        }
    }

    /// Search, the groups and Ask work on what is indexed so far.
    var usable: Bool {
        switch self {
        case .reading(let done, _, _): done > 0
        case .paused(let count), .unfinished(let count), .upToDate(let count): count > 0
        default: false
        }
    }
}

/// What Photo Recap says when a run failed, and what it offers (contracts/photo-intelligence.md, When a run fails).
/// Each kind of failure has its own words; the code under them is for support.
struct PhotoFailureNotice: Equatable {
    var title: String
    var detail: String
    /// The person may let the download use cellular data.
    var offersCellular = false
    /// `IndexFailure.code`.
    var code: String?

    init(_ failure: IndexFailure?, device: String) {
        code = failure?.code
        switch failure?.kind {
        case .cellularNotAllowed:
            title = String(localized: "Waiting for Wi‑Fi")
            detail = String(localized: "The photo models are about 160 MB, and this \(device) is on cellular data or a personal hotspot. Connect to Wi‑Fi and try again, or download with cellular data. What is downloaded stays.")
            offersCellular = true
        case .offline:
            title = String(localized: "This \(device) is offline")
            detail = String(localized: "Connect to the internet, then try again. What is downloaded stays.")
        case .network:
            title = String(localized: "The connection failed")
            detail = String(localized: "Downloading the photo models stopped. What is downloaded stays; try again.")
        case .server:
            title = failure?.code.hasPrefix("server.5") == true ? String(localized: "Photo models aren't available right now") : String(localized: "Impo's server refused the download")
            detail = String(localized: "Impo's server couldn't send the photo models. Try again in a few minutes.")
        case .attestation:
            title = String(localized: "This \(device) couldn't be verified")
            detail = String(localized: "Impo sends its photo models only to a genuine copy of the app, and this \(device) didn't pass that check. Try again; if it keeps failing, update Impo.")
        case .verification:
            title = String(localized: "The download didn't verify")
            detail = String(localized: "A photo model file was damaged or isn't the one Impo signed, so it was thrown away. Try again.")
        case .storage:
            title = String(localized: "Not enough space")
            detail = String(localized: "The photo models couldn't be saved. Free some space on this \(device), then try again.")
        case .models:
            title = String(localized: "The photo models didn't load")
            detail = String(localized: "Try again. What was read stays usable.")
        case .other, nil:
            title = String(localized: "Couldn't finish")
            detail = String(localized: "Reading your photos failed. What was read stays usable.")
        }
    }
}

/// What the profile card says about the profile's state (pure).
enum PhotoLifeProfileLine {
    static func text(status: String, stale: Bool, hasContent: Bool, hidden: Int, pending: String?) -> String? {
        if let pending { return pending }
        switch status {
        case "pending", "running": return hasContent ? String(localized: "Updating with your newer photos…") : String(localized: "Writing your profile…")
        case "failed": return hasContent ? String(localized: "Couldn't update. What you see is from before.") : String(localized: "Couldn't write your profile.")
        default:
            if stale { return String(localized: "Your photos changed. An update is on its way.") }
            if hidden > 0 { return String(localized: "\(hidden) statements are hidden because the photos behind them changed.") }
            return nil
        }
    }

    /// "Based on 1,840 photos on this iPhone · 3,560 more not included yet".
    static func coverage(_ coverage: PhotoLife.Coverage?, indexedNow: Int?, device: String) -> String? {
        guard let coverage else { return nil }
        var parts = [String(localized: "Based on \(String(describing: PhotoCount.text(coverage.indexed))) on this \(device)")]
        if let indexedNow, indexedNow > coverage.indexed { parts.append(String(localized: "\(String(describing: indexedNow - coverage.indexed)) newer not included yet")) }
        else if let total = coverage.total, total > coverage.indexed { parts.append(String(localized: "\(String(describing: total - coverage.indexed)) not read yet")) }
        if coverage.scope == "recent" { parts.append(String(localized: "recent photos only")) }
        if coverage.scope == "chosen" { parts.append(String(localized: "only the photos you chose")) }
        if coverage.access == "limited" { parts.append(String(localized: "only the photos you selected")) }
        return parts.joined(separator: " · ")
    }
}

/// Photo Recap: the person's photos on this iPhone, what they show about their life, the profile Impo writes from
/// that, search, and questions (contracts/photo-life.md). Nothing is read before the person continues; Continue
/// starts both reading the photos and the profile. What is processed where is said once, in the consent prompt
/// (contracts/client-protocol.md, Photo Recap consent).
struct MyPhotosView: View {
    var onAskSent: () -> Void = {}
    var photoLife: PhotoLifeModel?
    @State private var openingGroup: String?
    @State private var groupFailure: String?
    @State private var isVisible = false
    @State private var submittedContext: PhotoRecapAskContext?
    @Environment(AppModel.self) private var model
    @Environment(MyPhotosIndex.self) private var index
    #if DEBUG
    @Environment(\.photoRecapFixturePhotos) private var fixturePhotos
    @Environment(\.photoRecapFixtureSection) private var fixtureSection
    #endif
    @Environment(\.scenePhase) private var scenePhase
    @State private var library = RecentPhotos()
    @State private var screen = MyPhotosScreen()
    @State private var turningOn = false
    /// Check again is reading the profile.
    @State private var checking = false
    @State private var shown: PhotoSheet?
    @State private var question = ""
    @State private var questionRevision = 0
    @State private var confirmDelete = false
    /// The place data notice (Foursquare OS Places, Apache 2.0) is open.
    @State private var placeNotice = false
    /// The profile opens with five statements and unfolds to show the rest.
    @State private var profileExpanded = false
    /// The system photo picker for chosen photos is open (or about to open).
    @State private var picking: ChosenPhotosRequest?
    /// The Photo Recap consent prompt is open, and what Allow continues.
    @State private var consentStep: ConsentStep?
    /// Allow could not be saved; the prompt opened again and says so.
    @State private var consentFailed = false
    private enum ConsentStep { case look, start, profile }
    /// The keyboard leaves when a question or a search is sent, so its result is not under it.
    private enum Field { case ask, search }
    @FocusState private var focused: Field?
    private var life: PhotoLifeModel { photoLife ?? model.photoLife }
    private var reviewProfileError: String? {
        if case .failed(let message) = life.phase { return message }
        return life.view?.profile.status == "failed" ? "photoProfile" : nil
    }
    private var device: String { PhotoRecapPresentation.currentDevice }
    private var askContext: PhotoRecapAskContext { .init(account: model.accountScope, owner: model.activeOwnerID, generation: index.generation) }
    private var usesPhotoLibrary: Bool {
        #if DEBUG
        return fixturePhotos == nil
        #else
        return true
        #endif
    }
    private var canRead: Bool { !usesPhotoLibrary || library.access == .limited || library.access == .full }
    private var progress: PhotoLifeProgress { canRead || !index.isEnabled ? PhotoLifeProgress(index.state, device: device) : .needsAccess }

    private func showsSection(_ name: String) -> Bool {
        #if DEBUG
        if fixturePhotos != nil, let fixtureSection { return name == fixtureSection }
        #endif
        return true
    }

    private var showsStatus: Bool {
        if case .upToDate = progress { return screen.summary == nil }
        return true
    }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            if !index.isEnabled { connect } else {
                if showsStatus { status }
                if progress.usable {
                    if showsSection("library"), let summary = screen.summary {
                        PhotoRecapLibraryCard(summary: summary, loadingGroup: openingGroup) { openGroup($0) }.id("library")
                    }
                    if let groupFailure { Text(groupFailure).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                    if showsSection("profile") { profile.id("profile") }
                    if showsSection("groups") { groups.id("groups") }
                    if showsSection("ask") { ask.id("ask") }
                    if showsSection("search") { search.id("search") }
                }
                if showsSection("settings") { settings }
            }
        }
        .sheet(item: $shown) { sheet in PhotoEvidenceSheet(sheet: sheet).swipeToDismiss() }
        .sheet(isPresented: $placeNotice) { PlaceDataNoticeSheet().swipeToDismiss() }
        .chosenPhotosPicker($picking, matching: .any(of: [.images, .videos])) { picked in Task { await chose(picked) } }
        .alert(PhotoRecapText.consentTitle, isPresented: Binding(get: { consentStep != nil }, set: { if !$0 { consentStep = nil } }), presenting: consentStep) { step in
            Button("Allow") { Task { await allow(step) } }
            Button("Not now", role: .cancel) { consentFailed = false }
        } message: { _ in
            Text(PhotoRecapText.consentMessage(device: device) + (consentFailed ? String(localized: "\n\nCouldn't save. Try again.") : ""))
        }
        .onAppear {
            isVisible = true
            if usesPhotoLibrary { model.myPhotosShown() }
            // Until the person allows, every appearance asks (a profile without the field asks nothing).
            if usesPhotoLibrary, model.photoConsent == false, consentStep == nil { consentStep = .look }
        }
        .onDisappear { isVisible = false }
        .task { if usesPhotoLibrary { await model.recheckPhotoModels() } }
        // The account, turning off and new choices: nothing of before stays on screen.
        .task(id: index.generation) {
            if usesPhotoLibrary {
                if library.access == .unknown { library.fetchLimit = 1; library.load() }
                index.observeLibrary()
            }
            screen.reset(); shown = nil; openingGroup = nil; groupFailure = nil
            life.refresh()
            if canRead { screen.load(index); life.loadSummary() }
        }
        // The library or the access changed: reads run again under the access of now, and evidence follows at once
        // when something was taken away.
        .onChange(of: index.libraryVersion) { _, _ in
            if usesPhotoLibrary { library.load(); index.observeLibrary() }
            shown = nil; openingGroup = nil; groupFailure = nil
            if canRead { screen.refresh(index); life.loadSummary() } else { screen.denied() }
        }
        .onChange(of: scenePhase) { _, phase in if phase == .active { index.libraryChanged(); life.refresh() } }
        // Each part of a run makes more usable: the groups read again; evidence follows the doubling rule.
        .onChange(of: index.batchCount) { _, _ in if canRead { screen.load(index); life.loadSummary() } }
        .appReview(model.appReview, on: askContext, moments: [.photoRecap],
                   busy: focused != nil || turningOn || checking || shown != nil || confirmDelete
                       || placeNotice || picking != nil || consentStep != nil,
                   errors: [groupFailure, progress == .failed ? "photoRecap" : nil,
                            reviewProfileError, life.asked?.failed, life.questionRecovery])
        .onChange(of: life.view?.profile) { old, new in
            if isVisible, let old, let new, ["pending", "running"].contains(old.status), new.status == "ready",
               !new.stale, let generatedAt = new.generatedAt, generatedAt != old.generatedAt {
                model.appReview.completed(.photoRecap)
            }
        }
        .onChange(of: progress) { old, new in
            if isVisible, canRead, case .reading = old, case .upToDate(let count) = new, count > 0 {
                model.appReview.completed(.photoRecap)
            }
            if case .needsAccess = new { screen.denied(); shown = nil }
            if new.usable, !old.usable, canRead { screen.load(index); life.loadSummary() }
        }
        .onChange(of: life.outgoingMessage?.id) { _, id in
            if id != nil, submittedContext?.allowsNavigation(current: askContext, visible: isVisible) == true { onAskSent() }
        }
        .syncs([SyncResource.photoLife]) { life.refresh(); await life.settle() }
    }


    private var connect: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            ImpoIcon("smartphone", size: 24).foregroundStyle(InstantStyle.iconStrong)
            Text(PhotoRecapText.title).font(AppFont.h2).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
            Text(PhotoRecapText.intro).font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            if model.photoModelsAvailable {
                Text(String(localized: "photoRecap.whichPhotos", defaultValue: "Which photos")).font(AppFont.rowTitle)
                choices
                peopleToggle
                Text("Next, iOS asks which photos Impo may read: the ones you select, or all of them. Impo downloads any models this \(device) still needs, about 160 MB on the first download. On cellular data it asks you first.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                Button(turningOn ? String(localized: "Starting…") : index.options.range == .chosen ? String(localized: "Choose photos") : String(localized: "Continue")) {
                    if model.photoConsent == true { start() } else { consentStep = .start }
                }.buttonStyle(PrimaryButtonStyle()).disabled(turningOn).accessibilityIdentifier("mine.connect")
            } else {
                Text("Photo models aren't available from this server yet, so nothing can be indexed.")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("mine.unavailable")
                Button(checking ? String(localized: "Checking…") : String(localized: "Check again")) { Task { checking = true; await model.recheckPhotoModels(); checking = false } }
                    .buttonStyle(TextButtonStyle(fills: false)).fixedSize().disabled(checking).accessibilityIdentifier("mine.unavailable.check")
            }
        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
    }

    /// Continue after consent: chosen photos are picked first (Done with photos then turns Photo Recap on); a range
    /// turns it on at once.
    private func start() {
        if index.options.range == .chosen { picking = ChosenPhotosRequest(preselected: index.options.chosen) } else { Task { await turnOn() } }
    }

    /// Allow in the consent prompt: records it on the server, then continues what asked for it. A failed save opens
    /// the prompt again with the reason, and starts nothing.
    private func allow(_ step: ConsentStep) async {
        do { try await model.allowPhotoRecap(); consentFailed = false } catch { consentFailed = true; consentStep = step; return }
        switch step {
        case .look: break
        case .start: start()
        case .profile: await life.prepare(); life.turnOn()
        }
    }

    /// Continue: turns Photo Recap on with the choice made, and the same tap turns the profile on once iOS lets Impo read
    /// photos (a denied prompt sends nothing).
    private func turnOn() async {
        turningOn = true
        await index.enable()
        if index.isEnabled, [.authorized, .limited].contains(PHPhotoLibrary.authorizationStatus(for: .readWrite)), !life.profileOn {
            await life.prepare(); life.turnOn()
        }
        turningOn = false; library.load(); index.libraryChanged()
    }

    /// Which photos the index reads: the one choice when starting, also in the settings. Choosing photos while a
    /// range is on opens the picker first; only Done with the picked photos changes the index.
    private var choices: some View {
        PhotoChoicePicker(selection: index.options.range, onSelect: { range in
            if range == .chosen, index.isEnabled, index.options.range != .chosen { picking = ChosenPhotosRequest(preselected: index.options.chosen); return }
            var next = index.options; next.range = range; Task { await index.setOptions(next) }
        }, chosenDetail: String(localized: "Only the photos and videos you pick. New photos aren't added, and Impo reads nothing else."),
           automaticTitle: String(localized: "Or read automatically"), detail: Self.rangeDetail,
           chosenLine: index.isEnabled && index.options.range == .chosen ? PhotoCount.text(index.options.chosen.count) + " chosen" : nil,
           onChange: index.isEnabled && index.options.range == .chosen ? { picking = ChosenPhotosRequest(preselected: index.options.chosen) } : nil)
    }

    /// The picker's Done: the chosen photos become the index's choice; before Photo Recap is on, Done with photos turns it on.
    private func chose(_ picked: [String]) async {
        if !index.isEnabled && picked.isEmpty { return }
        var next = index.options; next.range = .chosen; next.chosen = picked
        await index.setOptions(next)
        if !index.isEnabled { await turnOn() }
    }

    static func rangeDetail(_ range: MyPhotosRange) -> String {
        switch range {
        case .chosen: return String(localized: "Only the photos and videos you pick.")
        case .recent: return String(localized: "Photos from the last 3 months, then every new photo. The fastest start.")
        case .year: return String(localized: "Photos from the last year, then every new photo.")
        case .all: return String(localized: "Every photo Impo may read. The most complete picture; a large library takes a while, best while charging.")
        }
    }

    /// People grouping: the person decides, off until they turn it on.
    private var peopleToggle: some View {
        Toggle(isOn: Binding(get: { index.options.people }, set: { on in
            var next = index.options; next.people = on; Task { await index.setOptions(next) }
        })) {
            VStack(alignment: .leading, spacing: 2) {
                Text("Group people").font(AppFont.body)
                Text("Impo recognizes faces on this \(device) to group photos of the same person. It downloads face models if needed (about 11 MB) and reads your photos again. Faces stay on this \(device). Your profile gets only the number of photos that show people.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
        }.accessibilityIdentifier("mine.people")
    }


    private var status: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            switch progress {
            case .off: EmptyView()
            case .needsAccess:
                line(String(localized: "Impo can't read your photos."), detail: life.pending == .withdrawal
                     ? String(localized: "Allow access in Settings to continue. What Impo wrote about your photos is hidden here, and is deleted from Impo as soon as this \(device) is online.")
                     : String(localized: "Allow access in Settings to continue. What Impo wrote about your photos is withdrawn until then."))
                Button("Open Settings") { if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) } }.buttonStyle(TextButtonStyle(fills: false)).fixedSize()
            case .downloading(let percent):
                bar(String(localized: "Downloading photo models"), detail: "\(percent)%", fraction: Double(percent) / 100)
            case .reading(let done, let total, let waiting):
                PhotoRecapReadingCard(photo: screen.readingPhoto)
                Text(total > 0 ? String(localized: "\(done.formatted()) of \(total.formatted()) read") : String(localized: "Getting ready")).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                if let waiting { Text(waiting).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                HStack {
                    if done > 0 { Text("You can already search and ask about what's read so far.").font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true) }
                    Spacer()
                    Button("Pause") { Task { await index.pause() } }.buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("mine.pause")
                }
            case .paused(let count):
                line(String(localized: "Paused"), detail: String(localized: "\(String(describing: PhotoCount.text(count))) read so far. New photos aren't read while paused."))
                Button("Resume") { Task { await index.resume() } }.buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("mine.resume")
            case .unfinished(let count):
                line(String(localized: "Not finished"), detail: String(localized: "\(String(describing: PhotoCount.text(count))) read so far. Reading stopped when Impo left the screen; it continues while Impo is open."))
                Button("Continue") { Task { await index.continueIfNeeded() } }.buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("mine.continue")
            case .upToDate(let count):
                if screen.summary == nil { line(PhotoRecapPresentation.readCount(count, device: device), detail: coverage) }
            case .failed:
                // Every failure says what it is and what helps; the code is for support.
                let notice = PhotoFailureNotice(index.failure, device: device)
                line(notice.title, detail: notice.detail)
                if let code = notice.code {
                    Text("Code: \(code)").font(AppFont.meta).foregroundStyle(InstantStyle.muted).textSelection(.enabled).accessibilityIdentifier("mine.failure.code")
                }
                if model.debugMode, let detail = index.failure?.detail {
                    Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true).textSelection(.enabled).accessibilityIdentifier("mine.failure.detail")
                }
                HStack(spacing: AppSpace.s3) {
                    if notice.offersCellular {
                        Button("Use cellular data") { Task { await index.allowCellular() } }.buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("mine.cellular")
                    }
                    Button("Try again") { Task { await index.enable() } }.buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("mine.retry")
                }
            }

        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
        .accessibilityIdentifier("mine.status")
    }

    /// "Aug 2024 to Nov 2026 · from 3 months back, then every new photo": what the index covers.
    private var coverage: String? {
        let span: String? = switch index.options.range {
        case .chosen: String(localized: "only the photos you chose"); case .recent: String(localized: "from 3 months back, then every new photo"); case .year: String(localized: "from 1 year back, then every new photo"); case .all: nil }
        guard let library = life.summary?.library, let first = library.firstDay, let last = library.lastDay else { return span.map { $0.prefix(1).uppercased() + $0.dropFirst() + "." } }
        return [first == last ? first : String(localized: "\(first) to \(last)"), span].compactMap { $0 }.joined(separator: " · ")
    }

    private func line(_ title: String, detail: String?) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title).font(AppFont.rowTitle)
            if let detail { Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true) }
        }
    }

    private func bar(_ phase: String, detail: String?, fraction: Double?) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack {
                Text(phase + "…").font(AppFont.rowTitle)
                Spacer()
                if let detail { Text(detail).font(AppFont.meta).monospacedDigit().foregroundStyle(InstantStyle.muted) }
            }
            if let fraction { ProgressView(value: min(max(fraction, 0), 1)) } else { ProgressView().controlSize(.mini) }
        }
        .accessibilityElement(children: .ignore).accessibilityLabel(phase).accessibilityValue(detail ?? "").accessibilityIdentifier("mine.progress")
    }


    private var profile: some View {
        let visible = life.statements
        let statements = PhotoRecapPresentation.statements(summary: visible.summary, fields: visible.fields.map(\.statements))
        return VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text("About you, from your photos").font(AppFont.h3)
            if !life.profileOn {
                Text("Impo isn't learning from these photos now.").font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                Button(life.phase == .working ? String(localized: "Turning on…") : life.checking ? String(localized: "Checking your account…") : String(localized: "Turn on")) {
                    if model.photoConsent == true { Task { await life.prepare(); life.turnOn() } } else { consentStep = .profile }
                }.buttonStyle(PrimaryButtonStyle()).disabled(life.phase == .working || life.checking).accessibilityIdentifier("mine.profile.on")
            } else if statements.isEmpty {
                Text(PhotoLifeProfileLine.text(status: life.view?.profile.status ?? "none", stale: false, hasContent: false, hidden: visible.hidden, pending: life.pending?.text(device: device))
                     ?? String(localized: "Your profile will appear as your photos are read.")).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                if life.view?.profile.status == "failed" {
                    Button("Try again") { life.requestProfile() }.buttonStyle(TextButtonStyle(fills: false)).fixedSize()
                }
            } else {
                ForEach(Array((profileExpanded ? statements : Array(statements.prefix(5))).enumerated()), id: \.offset) { _, item in
                    statement(item)
                }
                if statements.count > 5 {
                    Button(profileExpanded ? String(localized: "Show less") : String(localized: "Show all \(String(describing: statements.count)) statements")) { profileExpanded.toggle() }
                        .buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("mine.profile.expand")
                }
                Text("Written by AI from evidence; tap a line to see its photos.").font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
    }

    private var otherSources: [PhotoLife.Source] { (life.view?.sources ?? []).filter { $0.isOpen && $0.id != life.source?.id } }

    private static func day(_ iso: String) -> String? {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.date(from: iso).map { $0.formatted(date: .abbreviated, time: .omitted) }
    }

    /// One statement; a tap shows the evidence it rests on and, on this iPhone, the photos behind it.
    private func statement(_ item: PhotoLife.Statement) -> some View {
        PhotoRecapStatementRow(text: item.text, ids: life.photos(for: item)) {
            shown = PhotoSheet(title: item.text, lines: life.evidenceText(for: item), ids: life.photos(for: item), note: life.photos(for: item).isEmpty ? String(localized: "The photos behind this are on another device.") : nil)
        }
    }


    private var ask: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text("Ask about your life").font(AppFont.h3)
            if let recovery = life.questionRecovery { OutgoingStorageRecoveryNotice(message: recovery, reload: life.reloadSavedQuestion) }
            HStack(spacing: AppSpace.s2) {
                TextField("Where did I eat in March?", text: Binding(get: { question }, set: { question = $0; questionRevision += 1 })).submitLabel(.send).onSubmit(send).focused($focused, equals: .ask).accessibilityIdentifier("mine.ask.field")
                Button("Ask", action: send).buttonStyle(TextButtonStyle(fills: false)).fixedSize().disabled(question.trimmingCharacters(in: .whitespaces).isEmpty || life.asked?.working == true || life.checking || life.questionRecovery != nil)
            }
            .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md))
            if life.checking {
                // The account or this iPhone's registration is being read again: the tap is never left unanswered.
                HStack(spacing: AppSpace.s2) { ProgressView().controlSize(.mini); Text("Checking your account…").font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                    .accessibilityIdentifier("mine.ask.checking")
            } else if let asked = life.asked {
                VStack(alignment: .leading, spacing: AppSpace.s2) {
                    Text(asked.question).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    if !asked.answer.isEmpty { Text(.init(asked.answer)).font(AppFont.bodySmall).fixedSize(horizontal: false, vertical: true).textSelection(.enabled) }
                    if asked.working { HStack(spacing: AppSpace.s2) { ProgressView().controlSize(.mini); Text(asked.status ?? String(localized: "Thinking…")).font(AppFont.meta).foregroundStyle(InstantStyle.muted) } }
                    if let failed = asked.failed {
                        HStack {
                            Text(failed).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("mine.ask.failed")
                            Spacer()
                            Button(life.outgoingMessage?.delivery?.phase == .accepted ? String(localized: "Reload reply") : String(localized: "Retry message")) { _ = life.retryAsk() }.buttonStyle(TextButtonStyle(fills: false)).fixedSize().disabled(life.checking).accessibilityIdentifier("mine.ask.retry")
                        }
                    }
                    ForEach(asked.photos) { link in
                        Button { shown = PhotoSheet(title: link.label, lines: [], ids: link.ids, note: nil) } label: {
                            HStack(spacing: AppSpace.s2) {
                                ForEach(link.ids.prefix(4), id: \.self) { id in AssetThumbnail(id: id).frame(width: 44, height: 44).clipShape(RoundedRectangle(cornerRadius: AppRadii.sm)) }
                                Text(link.label).font(AppFont.meta).foregroundStyle(InstantStyle.ink).lineLimit(2)
                            }
                        }.buttonStyle(PressStyle()).accessibilityLabel("\(link.label), \(PhotoCount.text(link.ids.count))")
                    }
                    if asked.answered { Text("Written by AI in your own chat with Impo. The answer is there too.").font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("mine.ask.inChat") }
                }.accessibilityIdentifier("mine.ask.answer")
            } else {
                Text("The answer links to your photos in your Personal chat.").font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
    }

    /// Sends the question. What it needs and the app does not know yet (the account after a launch without a
    /// connection, this iPhone's registration) is read again first, with "Checking your account…" shown. When it
    /// still cannot start, the reason shows under it with Try again, and the text stays in the field.
    private func send() {
        focused = nil
        let text = question, context = askContext, revision = questionRevision
        guard !life.checking else { return }
        Task {
            await life.prepare()
            guard context.allowsNavigation(current: askContext, visible: isVisible) else { return }
            submittedContext = context
            if life.ask(text) {
                model.appReview.sent()
                if revision == questionRevision { question = ""; questionRevision += 1 }
            }
        }
    }


    @ViewBuilder private var groups: some View {
        if let summary = screen.summary {
            let sections: [(String, [LifeGroup])] = [
                (String(localized: "Trips"), PhotoRecapPresentation.trips(summary.groups)),
                (String(localized: "What you do"), summary.groups.filter { $0.kind == .interest }),
                (String(localized: "Where"), summary.groups.filter { $0.kind == .city || $0.kind == .country || $0.kind == .place }),
                (String(localized: "Food"), summary.groups.filter { $0.kind == .food || $0.kind == .cuisine }),
                (String(localized: "In your photos"), summary.groups.filter { $0.kind == .label }),
            ].filter { !$0.1.isEmpty }
            if !sections.isEmpty || !screen.people.isEmpty {
                VStack(alignment: .leading, spacing: AppSpace.s3) {
                    Text("What your photos show").font(AppFont.h3)
                    ForEach(sections, id: \.0) { title, list in
                        LazyVStack(alignment: .leading, spacing: 6) {
                            Text(title).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            ForEach(list) { group in
                                PhotoRecapGroupGrid(group: group, loading: openingGroup == group.id) { openGroup(group, start: $0) }
                            }
                        }
                    }
                    if !screen.people.isEmpty { people }
                    Text("From the index on this \(device). Places are cities, countries and the kinds of place you went to.").font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
                .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
                .accessibilityIdentifier("mine.groups")
            }
        }
    }

    /// Fetch the SDK's newest 64 for this exact group. A sample is never described as the full group.
    private func openGroup(_ group: LifeGroup, start: String? = nil) {
        let generation = index.generation, version = index.libraryVersion
        openingGroup = group.id; groupFailure = nil
        Task {
            do {
                let summary = try await index.lifeSummary(samples: 64)
                guard generation == index.generation, version == index.libraryVersion, openingGroup == group.id else { return }
                openingGroup = nil
                guard let current = summary.groups.first(where: { $0.id == group.id }) else {
                    groupFailure = String(localized: "These photos changed. Open the group again after it refreshes."); screen.load(index); return
                }
                let ids = PhotoRecapPresentation.distinct(current.sampleAssetIDs, limit: 64)
                shown = PhotoSheet(title: current.title, lines: [], ids: ids,
                                   note: PhotoRecapPresentation.sampleNote(total: current.photoCount, returned: ids.count), start: start)
            } catch {
                guard generation == index.generation, version == index.libraryVersion, openingGroup == group.id else { return }
                openingGroup = nil
                groupFailure = String(localized: "Couldn't read this group. Tap it to try again.")
            }
        }
    }

    private var people: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("People").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            ScrollView(.horizontal) {
                HStack(spacing: AppSpace.s3) {
                    ForEach(Array(screen.people.enumerated()), id: \.element.id) { number, person in
                        Button { screen.search("", people: [person.id], title: String(localized: "Person \(String(describing: number + 1))"), in: index) } label: {
                            VStack(spacing: 4) {
                                AssetThumbnail(id: person.bestFace?.assetID).frame(width: 56, height: 56).clipShape(Circle())
                                Text("\(person.photoCount)").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                            }
                        }.buttonStyle(PressStyle()).accessibilityLabel("Person \(String(describing: number + 1)), \(String(describing: PhotoCount.text(person.photoCount)))")
                    }
                }
            }.scrollIndicators(.hidden)
            Text("Grouped on this \(device). Impo doesn't know who they are and sends no faces.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        }
    }


    private var search: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text("Search").font(AppFont.h3)
            HStack(spacing: AppSpace.s2) {
                ImpoIcon("magnifyingglass", size: 16).foregroundStyle(InstantStyle.muted)
                TextField("Beach, birthday cake, Tokyo in March…", text: $screen.query).submitLabel(.search).onSubmit { focused = nil; screen.search(screen.query, in: index) }
                    .focused($focused, equals: .search).accessibilityIdentifier("mine.search.field")
                if screen.matches != nil || !screen.query.isEmpty {
                    Button("Clear") { focused = nil; screen.clear(index) }.accessibilityIdentifier("mine.search.clear").buttonStyle(TextButtonStyle(fills: false)).fixedSize()
                }
            }
            .padding(.horizontal, AppSpace.s3).frame(minHeight: 44).background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md))
            if screen.searching, screen.matches == nil { ProgressView().controlSize(.mini) }
            if let note = screen.note { Text(note).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
            if let matches = screen.matches, !matches.isEmpty {
                Text(["\(matches.count == screen.total ? "" : String(localized: "\(String(describing: matches.count)) of "))\(PhotoCount.text(screen.total)) for “\(screen.title)”", screen.reading.map { String(localized: "read as \($0)") }].compactMap { $0 }.joined(separator: " · "))
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("mine.search.count")
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 96), spacing: 3)], spacing: 3) {
                    ForEach(matches) { match in
                        Button {
                            shown = PhotoSheet(title: screen.title, lines: [match.reason, match.duplicates > 0 ? String(localized: "\(match.duplicates) more of the same moment") : nil].compactMap { $0 },
                                               ids: matches.map(\.id), note: nil, start: match.id)
                        } label: {
                            AssetThumbnail(id: match.id, side: 120).aspectRatio(1, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius: AppRadii.sm, style: .continuous))
                                .overlay(alignment: .bottomLeading) {
                                    if let reason = match.reason {
                                        Text(reason).font(.system(size: 10)).lineLimit(2).foregroundStyle(.white).padding(4)
                                            .frame(maxWidth: .infinity, alignment: .leading).background(.black.opacity(0.45))
                                    }
                                }.clipShape(RoundedRectangle(cornerRadius: AppRadii.sm, style: .continuous))
                        }.buttonStyle(PressStyle()).accessibilityLabel(match.reason ?? String(localized: "Photo"))
                    }
                }
                if screen.canLoadMore { Button("Show more") { screen.more(in: index) }.buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("mine.search.more") }
                else if screen.searching { ProgressView().controlSize(.mini) }
            } else if screen.matches == nil, !screen.facets.isEmpty {
                ScrollView(.horizontal) {
                    HStack(spacing: AppSpace.s2) {
                        ForEach(screen.facets.prefix(12)) { facet in
                            Button { focused = nil; screen.query = facet.title; screen.search(facet.title, in: index) } label: {
                                Text(facet.title).font(AppFont.meta).foregroundStyle(InstantStyle.ink).padding(.horizontal, AppSpace.s3).padding(.vertical, 6).background(InstantStyle.secondary, in: Capsule())
                            }.buttonStyle(PressStyle())
                        }
                    }
                }.scrollIndicators(.hidden)
            }
            Text("Search runs on this \(device) and sends nothing.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
    }

    private var profileSettings: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            if let pending = life.pending { Text(pending.text(device: device)).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
            if let text = PhotoLifeProfileLine.text(status: life.view?.profile.status ?? "none", stale: life.view?.profile.stale ?? false,
                                                   hasContent: !life.statements.fields.isEmpty, hidden: life.statements.hidden, pending: nil) {
                Text(text).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
            if life.suspended { Text("Your photos changed. Checking what still stands…").font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
            if let coverage = PhotoLifeProfileLine.coverage(life.source?.coverage, indexedNow: screen.summary?.library.indexed, device: device) {
                Text(coverage).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
            if case .failed(let message) = life.phase { Text(message).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
            ForEach(otherSources) { source in
                Text(String(localized: "Another device contributed") + (source.syncedAt.flatMap(Self.day).map { String(localized: ", last synced \($0)") } ?? "") + String(localized: ". It may have changed since."))
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted)
            }
            if life.profileOn {
                HStack {
                    Button(life.view?.profile.status == "failed" ? String(localized: "Try again") : String(localized: "Update profile")) { life.requestProfile() }
                        .buttonStyle(TextButtonStyle(fills: false)).fixedSize().disabled(life.view?.profile.isWriting == true).accessibilityIdentifier("mine.profile.update")
                    Spacer()
                    Button("Delete profile") { confirmDelete = true }.buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("mine.profile.delete")
                }
            }
        }.fixedSize(horizontal: false, vertical: true)
    }


    private var settings: some View {
        DisclosureGroup(String(localized: "Photo settings")) {
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                profileSettings
                if library.access == .limited {
                    Button("Choose more photos") { library.chooseMore { index.libraryChanged() } }.buttonStyle(TextButtonStyle(fills: false)).fixedSize()
                }
                choices
                peopleToggle
                HStack {
                    Text("Places: Foursquare OS Places, Apache 2.0.").font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                    Spacer()
                    Button("Notice") { placeNotice = true }.buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("mine.places.notice")
                }
                Button("Turn off and stop reading photos") { life.indexUnavailable(); Task { await index.disable() } }
                    .buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("mine.disable")
                Text("Turning off stops reading and deletes the profile Impo wrote. The index stays on this \(device) until you sign out.").font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }.padding(.top, AppSpace.s2)
        }
        .confirmationDialog("Delete the profile Impo wrote from your photos?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete profile", role: .destructive) { otherSources.isEmpty ? life.turnOff() : life.eraseEverywhere() }
        } message: { Text("The profile and contributed text are erased from Impo. Your photos and the index on this \(device) stay.") }
        .font(AppFont.bodySmall).tint(InstantStyle.ink).accessibilityIdentifier("mine.settings")
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
    }
}

/// What Photo Recap shows (contracts/photo-life.md, Flow) and its consent prompt (contracts/client-protocol.md,
/// Photo Recap consent), word for word.
enum PhotoRecapText {
    static let title = String(localized: "Photo Recap")
    static let intro = String(localized: "Impo learns where you go, what you do and what you like from your photos. Search them by what's in them and ask about your life.")
    static let consentTitle = String(localized: "Allow Photo Recap?")
    static func consentMessage(device: String) -> String {
        String(localized: "Impo analyzes your photos on this \(device). Your photos never leave it: Impo receives only a text description of them, such as dates and rough places.")
    }
}

/// Which photos: only the ones the person picks (a fixed choice: it changes only when they add or remove photos), or
/// how far back and then every new photo. The same choice for Photo Recap and for sharing photos with a Family
/// (contracts/photo-life.md, Flow; contracts/family-everyday.md, Shared photos). It only shows the choice: the
/// screen decides what a tap does (choosing photos opens the picker first).
struct PhotoChoicePicker: View {
    let selection: MyPhotosRange
    let onSelect: (MyPhotosRange) -> Void
    let chosenDetail: String
    let automaticTitle: String
    let detail: (MyPhotosRange) -> String
    /// "12 photos chosen", while chosen photos are in use.
    var chosenLine: String?
    /// Opens the picker again to add or remove photos, while chosen photos are in use.
    var onChange: (() -> Void)?
    var identifier = "mine.range"

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            option(selected: selection == .chosen, title: String(localized: "Choose photos"), detail: chosenDetail, id: "\(identifier).chosen") { onSelect(.chosen) }
            if selection == .chosen, chosenLine != nil || onChange != nil {
                // The count and the button share a line when both fit on one line each, else the button goes below.
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: AppSpace.s2) { chosenCount; Spacer(minLength: 0); changeButton }
                    VStack(alignment: .leading, spacing: AppSpace.s1) { chosenCount; changeButton }
                }.padding(.leading, 30)
            }
            option(selected: selection != .chosen, title: automaticTitle, detail: nil, id: "\(identifier).automatic") { if selection == .chosen { onSelect(.recent) } }
            VStack(alignment: .leading, spacing: AppSpace.s2) {
                // No segment is selected while chosen photos are: a tap on one switches to it.
                Picker("How far back", selection: Binding<MyPhotosRange?>(get: { selection == .chosen ? nil : selection }, set: { if let range = $0 { onSelect(range) } })) {
                    Text("3 months").tag(MyPhotosRange?.some(.recent))
                    Text("1 year").tag(MyPhotosRange?.some(.year))
                    Text("All photos").tag(MyPhotosRange?.some(.all))
                }.pickerStyle(.segmented).accessibilityIdentifier(identifier)
                if selection != .chosen {
                    Text(detail(selection)).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                }
            }.padding(.leading, 30)
        }
    }

    @ViewBuilder private var chosenCount: some View {
        if let chosenLine { Text(chosenLine).font(AppFont.meta).foregroundStyle(InstantStyle.ink).fixedSize().accessibilityIdentifier("\(identifier).count") }
    }

    @ViewBuilder private var changeButton: some View {
        if let onChange {
            Button("Add or remove photos", action: onChange).buttonStyle(TextButtonStyle(fills: false)).fixedSize()
                .accessibilityIdentifier("\(identifier).change")
        }
    }

    private func option(selected: Bool, title: String, detail: String?, id: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(alignment: .top, spacing: AppSpace.s2) {
                ImpoIcon(selected ? "circle-dot" : "circle", size: 20)
                    .foregroundStyle(selected ? InstantStyle.forest : InstantStyle.muted).frame(width: 22).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                    if let detail { Text(detail).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true) }
                }
                Spacer(minLength: 0)
            }.contentShape(Rectangle())
        }
        .buttonStyle(.plain).accessibilityAddTraits(selected ? .isSelected : []).accessibilityIdentifier(id)
    }
}

/// A request to open the system photo picker for chosen photos, with the photos already chosen selected.
struct ChosenPhotosRequest: Identifiable, Equatable {
    let id = UUID()
    let preselected: [String]
}

extension View {
    /// The system photo picker for chosen photos (it shows the whole library, whatever Impo may read): opens with
    /// the request's photos selected and answers the picked asset ids, in order, only on Done. Cancel answers
    /// nothing, so a choice the person did not confirm never changes what is shared or indexed.
    func chosenPhotosPicker(_ request: Binding<ChosenPhotosRequest?>, matching: PHPickerFilter, onDone: @escaping ([String]) -> Void) -> some View {
        modifier(ChosenPhotosPicker(request: request, matching: matching, onDone: onDone))
    }
}

private struct ChosenPhotosPicker: ViewModifier {
    @Binding var request: ChosenPhotosRequest?
    let matching: PHPickerFilter
    let onDone: ([String]) -> Void
    @State private var items: [PhotosPickerItem] = []
    @State private var presented = false
    @State private var done = false

    func body(content: Content) -> some View {
        content
            .photosPicker(isPresented: $presented, selection: Binding(get: { items }, set: { items = $0; done = true }), maxSelectionCount: nil,
                          selectionBehavior: .ordered, matching: matching, preferredItemEncoding: .current, photoLibrary: .shared())
            // The selection is in place before the picker opens.
            .onChange(of: request?.id) { _, id in
                guard id != nil, let request else { return }
                items = request.preselected.map { PhotosPickerItem(itemIdentifier: $0) }; done = false; presented = true
            }
            .onChange(of: presented) { _, open in
                guard !open else { return }
                if done { onDone(items.compactMap(\.itemIdentifier)) }
                request = nil; done = false
            }
    }
}

/// Photos behind a statement, a group, a search or an answer: only the ones Photos lets Impo read now.
struct PhotoSheet: Identifiable {
    let id = UUID()
    var title: String
    /// The evidence as text, or why a photo matched.
    var lines: [String]
    var ids: [String]
    var note: String?
    /// The photo to open first.
    var start: String?
}

struct PhotoEvidenceSheet: View {
    @Environment(\.dismiss) private var dismiss
    let sheet: PhotoSheet
    @State private var assets: [PHAsset] = []
    @State private var photoIDs: [String] = []
    @State private var selected: String?
    #if DEBUG
    @Environment(\.photoRecapFixturePhotos) private var fixturePhotos
    #endif

    private func ratio(_ id: String) -> CGFloat {
        #if DEBUG
        if let image = fixturePhotos?.images[id] { return image.size.width / max(1, image.size.height) }
        #endif
        guard let asset = assets.first(where: { $0.localIdentifier == id }) else { return 1 }
        return CGFloat(max(asset.pixelWidth, 1)) / CGFloat(max(asset.pixelHeight, 1))
    }

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: String(localized: "Photo Recap"), onBack: { dismiss() }, wrapsTitle: true)
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s3) {
                        Text(sheet.title).font(AppFont.h3).fixedSize(horizontal: false, vertical: true)
                        if let note = sheet.note, !sheet.ids.isEmpty {
                            Text(note).font(AppFont.meta).foregroundStyle(InstantStyle.muted).accessibilityIdentifier("evidence.sample.note")
                        }
                        ForEach(sheet.lines, id: \.self) { line in Text(line).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true) }
                        if let selected, photoIDs.contains(selected) {
                            AssetThumbnail(id: selected, side: 420).aspectRatio(ratio(selected), contentMode: .fit)
                                .clipShape(RoundedRectangle(cornerRadius: AppRadii.md))
                            if let date = assets.first(where: { $0.localIdentifier == selected })?.creationDate { Text(date.formatted(date: .long, time: .shortened)).font(AppFont.meta).foregroundStyle(InstantStyle.muted) }
                        }
                        if photoIDs.isEmpty {
                            Text(sheet.ids.isEmpty ? (sheet.note ?? String(localized: "No photos to show.")) : String(localized: "These photos are no longer on this \(PhotoRecapPresentation.currentDevice), or Impo may no longer read them."))
                                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true).accessibilityIdentifier("evidence.empty")
                        } else {
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 84), spacing: 3)], spacing: 3) {
                                ForEach(photoIDs, id: \.self) { id in
                                    Button { selected = id } label: {
                                        AssetThumbnail(id: id, side: 100).aspectRatio(1, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius: AppRadii.sm))
                                            .overlay { if selected == id { RoundedRectangle(cornerRadius: AppRadii.sm).strokeBorder(InstantStyle.forest, lineWidth: 2) } }
                                    }.buttonStyle(PressStyle()).accessibilityLabel(assets.first(where: { $0.localIdentifier == id })?.creationDate.map { "Photo, \($0.formatted(date: .abbreviated, time: .shortened))" } ?? String(localized: "Photo"))
                                }
                            }
                        }
                    }
                    .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8).frame(maxWidth: 680).frame(maxWidth: .infinity)
                }.frame(minHeight: 0, maxHeight: .infinity).scrollIndicators(.hidden).clipped()
            }.padding(.top, AppSpace.s2)
        }
        .presentationDragIndicator(.visible)
        .task {
            #if DEBUG
            if let fixturePhotos { photoIDs = fixturePhotos.readable(sheet.ids) }
            else { assets = PhotoEvidenceSheet.readable(sheet.ids); photoIDs = assets.map(\.localIdentifier) }
            #else
            assets = PhotoEvidenceSheet.readable(sheet.ids); photoIDs = assets.map(\.localIdentifier)
            #endif
            selected = sheet.start.flatMap { photoIDs.contains($0) ? $0 : nil } ?? photoIDs.first
        }
    }

    /// The photos of these IDs that Photos lets Impo read now, in the same order.
    static func readable(_ ids: [String]) -> [PHAsset] {
        guard !ids.isEmpty, [.authorized, .limited].contains(PHPhotoLibrary.authorizationStatus(for: .readWrite)) else { return [] }
        let result = PHAsset.fetchAssets(withLocalIdentifiers: ids, options: nil)
        var byID: [String: PHAsset] = [:]
        result.enumerateObjects { asset, _, _ in byID[asset.localIdentifier] = asset }
        return ids.compactMap { byID[$0] }
    }
}

/// "1 photo", "12 photos".
enum PhotoCount {
    static func text(_ count: Int) -> String { String(localized: "\(count) photos") }
}

/// The attribution, the changes and the licence of the place data (Resources/PlaceDataLicenses.txt): Foursquare OS
/// Places asks that recipients get the licence and the full NOTICE.
struct PlaceDataNoticeSheet: View {
    @Environment(\.dismiss) private var dismiss
    private let text = Bundle.main.url(forResource: "PlaceDataLicenses", withExtension: "txt").flatMap { try? String(contentsOf: $0, encoding: .utf8) }
        ?? String(localized: "Places: Foursquare OS Places, Apache License 2.0 (http://www.apache.org/licenses/LICENSE-2.0).")

    var body: some View {
        NavigationStack {
            ScrollView {
                Text(text).font(AppFont.meta).foregroundStyle(InstantStyle.ink).textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading).padding(AppSpace.s4)
            }
            .navigationTitle("Place data").navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .accessibilityIdentifier("mine.places.notice.sheet")
    }
}
