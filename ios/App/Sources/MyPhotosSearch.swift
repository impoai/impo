import InstantClient
import Photos
import PhotoIntelligence
import SwiftUI

/// Who sees what of Photo Recap (contracts/photo-life.md, Flow). Pure, so the rules have tests.
enum MyPhotosRules {
    /// Turning search on downloads the models, so it is offered only when the server hands them out.
    static func offersTurnOn(photoModels: Bool, enabled: Bool) -> Bool { photoModels && !enabled }

    /// Search that is on works offline: it never depends on the server or on `photoModels`.
    static func showsSearch(enabled: Bool) -> Bool { enabled }
}

/// Photo Recap from the personal app's sidebar, for an account with or without a Family.
struct MyPhotosSheet: View {
    @Environment(AppModel.self) private var model
    let onBack: () -> Void
    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: FeatureNames.photoRecap, onBack: onBack, wrapsTitle: true)
                ScrollView {
                    // Photos never follow the open space: they are the person's, also while a Family is open.
                    FamilySpaceNote(text: FamilyText.photosNote).padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2)
                        .frame(maxWidth: 680).frame(maxWidth: .infinity)
                    #if targetEnvironment(macCatalyst)
                    MacPhotoSearchUnavailable()
                        .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8)
                        .frame(maxWidth: 680).frame(maxWidth: .infinity)
                    #else
                    MyPhotosView(onAskSent: {
                        model.switchContext(to: nil)
                        model.openGroupPage()
                        model.syncMainChat()
                        onBack()
                    }).environment(model.photos)
                        .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8)
                        .frame(maxWidth: 680).frame(maxWidth: .infinity)
                    #endif
                }.frame(minHeight: 0, maxHeight: .infinity).scrollIndicators(.hidden).scrollDismissesKeyboard(.interactively).clipped()
            }.padding(.top, AppSpace.s2)
        }
    }
}

/// What the search card says about the index (pure, for the tests and the card).
enum MyPhotosStatus: Equatable {
    case none
    case needsAccess
    case downloading(percent: Int)
    case indexing(done: Int, total: Int)
    case indexed(count: Int)
    /// A download, a model update or an indexing run failed; search on an existing index still works.
    case retry

    init(_ state: IndexingState) {
        switch state {
        case .notConfigured: self = .none
        case .needsPhotoAccess: self = .needsAccess
        case .downloadingAssets(let fraction): self = .downloading(percent: Int((fraction * 100).rounded()))
        case .preparing(let progress), .indexing(let progress): self = .indexing(done: progress.completed, total: progress.total)
        case .ready(let summary), .unfinished(let summary), .paused(let summary): self = .indexed(count: summary.indexedCount)
        case .failed: self = .retry
        }
    }
}

/// What Photo Recap shows from the index: search results, topics and people. Every read carries a request number
/// and the index generation it started with, and writes only when both are still current: a new search, Clear,
/// turning off, another account, an options change and a library or access change all end the reads before them.
@MainActor @Observable
final class MyPhotosScreen {
    static let pageSize = 60
    /// The matches shown, most relevant first, each with why it matched; nil shows no search.
    private(set) var matches: [PhotoSearchPage.Match]?
    /// Every match of the search, also those not loaded yet.
    private(set) var total = 0
    /// How search read the query ("Tokyo · March 2026"); nil when it read no filter.
    private(set) var reading: String?
    private(set) var title = ""
    private(set) var facets: [Facet] = []
    private(set) var people: [Person] = []
    private(set) var summary: LifeSummary?
    private(set) var readingPhoto: PhotoRecapReading?
    private(set) var note: String?
    private(set) var searching = false
    var query = ""
    /// Asset IDs of the results; nil shows no search.
    var results: [String]? { matches?.map(\.id) }
    var canLoadMore: Bool { (matches?.count ?? 0) < total && !searching }
    /// The current search and the current topics read; a read writes only while its number is current.
    private var request = 0
    private var listing = 0
    private var last: (text: String, people: [Int], title: String)?

    /// Ends every read in flight and clears what is shown; `keepQuery` keeps the text in the field.
    func reset(keepQuery: Bool = false) {
        request += 1; listing += 1
        matches = nil; total = 0; reading = nil; facets = []; people = []; summary = nil; readingPhoto = nil; note = nil; searching = false; last = nil
        if !keepQuery { query = "" }
    }

    /// Clear: back to the topics; a search still reading is dropped.
    func clear(_ index: MyPhotosIndex) { reset(); load(index) }

    func search(_ text: String, people ids: [Int] = [], title: String? = nil, in index: MyPhotosIndex) {
        let text = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty || !ids.isEmpty else { return }
        last = (text, ids, title ?? text)
        run(offset: 0, in: index)
    }

    /// The next page of the same search. When the index changed meanwhile (another total), the search starts again.
    func more(in index: MyPhotosIndex) { if canLoadMore { run(offset: matches?.count ?? 0, in: index) } }

    private func run(offset: Int, in index: MyPhotosIndex) {
        guard let last else { return }
        request += 1
        let token = request, generation = index.generation
        searching = true; note = nil
        Task {
            let outcome: Result<PhotoSearchPage, Error>
            do { outcome = .success(try await index.searchPage(last.text, people: last.people, limit: Self.pageSize, offset: offset)) } catch { outcome = .failure(error) }
            // Written only for the search that is still the current one, on the same index.
            guard token == request, generation == index.generation else { return }
            searching = false
            switch outcome {
            case .success(let page):
                if offset > 0, page.total != total { run(offset: 0, in: index); return }
                let known = Set(offset > 0 ? (matches ?? []).map(\.id) : [])
                matches = (offset > 0 ? matches ?? [] : []) + page.matches.filter { !known.contains($0.id) }
                total = page.total; reading = page.reading; title = last.title
                if matches?.isEmpty == true { note = String(localized: "No photos found for “\(last.title)”.") }
            case .failure(PhotoIntelligenceError.photoAccessDenied):
                denied()
            case .failure(is CancellationError):
                matches = nil
            case .failure:
                matches = nil; note = String(localized: "Search isn't ready yet. Try again when indexing has started.")
            }
        }
    }

    /// No access to Photos: no results, topics, people or counts from before. The search is kept, to run again
    /// when access is back.
    func denied() {
        let again = last
        reset(keepQuery: true)
        last = again
        note = String(localized: "Impo can't see your photos. Allow access in Settings.")
    }

    /// The library or the access to it changed: nothing from before stays; the same search and topics run again.
    func refresh(_ index: MyPhotosIndex) {
        let again = last
        reset(keepQuery: true)
        if let again { search(again.text, people: again.people, title: again.title, in: index) }
        load(index)
    }

    /// Topics and people, read under the same rules as a search.
    func load(_ index: MyPhotosIndex) {
        listing += 1
        let token = listing, generation = index.generation
        Task {
            let facets = (try? await index.facets()) ?? []
            let people = (try? await index.people()) ?? []
            let summary = try? await index.lifeSummary(samples: 8)
            let reading: PhotoRecapReading?
            if let id = index.recentlyIndexed.first { reading = try? await index.readingPhoto(id) } else { reading = nil }
            guard token == listing, generation == index.generation else { return }
            self.facets = facets
            self.summary = summary
            self.readingPhoto = reading
            self.people = people.filter { $0.photoCount > 1 }
        }
    }
}

/// One photo of the library by its local identifier, as a small square; empty when it is not readable.
struct AssetThumbnail: View {
    let id: String?
    /// The longest side asked for, in points.
    var side: CGFloat = 84
    @State private var image: UIImage?
    #if DEBUG
    @Environment(\.photoRecapFixturePhotos) private var fixturePhotos
    #endif
    var body: some View {
        // The color takes exactly the offered size; the image fills it as an overlay and is clipped to it, so a
        // thumbnail never grows with its photo or draws over its neighbours.
        InstantStyle.secondary
            .overlay { if let image { Image(uiImage: image).resizable().scaledToFill().allowsHitTesting(false) } }
            .clipped()
            .contentShape(Rectangle())
        .task(id: id) {
            image = nil
            guard let id else { return }
            #if DEBUG
            if let fixturePhotos { image = fixturePhotos.images[id]; return }
            #endif
            guard let asset = PHAsset.fetchAssets(withLocalIdentifiers: [id], options: nil).firstObject else { return }
            let options = PHImageRequestOptions()
            options.deliveryMode = .opportunistic; options.isNetworkAccessAllowed = false
            for await next in Self.images(asset, options: options, side: side) { image = next }
        }
    }

    private static func images(_ asset: PHAsset, options: PHImageRequestOptions, side: CGFloat) -> AsyncStream<UIImage> {
        AsyncStream { continuation in
            let request = PHImageManager.default().requestImage(for: asset, targetSize: CGSize(width: side * 2, height: side * 2), contentMode: .aspectFill, options: options) { @Sendable image, info in
                if let image { continuation.yield(image) }
                if (info?[PHImageResultIsDegradedKey] as? Bool) != true { continuation.finish() }
            }
            continuation.onTermination = { _ in PHImageManager.default().cancelImageRequest(request) }
        }
    }
}
