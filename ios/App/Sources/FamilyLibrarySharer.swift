import Foundation
import Photos
import UIKit
import ImageIO
import UniformTypeIdentifiers
import CryptoKit
@preconcurrency import CoreLocation
import InstantClient

/// Keeps the Family's copy of this person's photos current (contracts/family-everyday.md, Shared photos, In the iOS
/// app), from this iPhone's library only (`PhotoLibraryID`):
/// - chosen photos: uploads the photos the person picked and has not shared yet (a queue kept per account and Family),
///   at once and on any network. It never compares them with the library: a new photo is not added, and a deleted
///   one stays shared until the person removes it.
/// - a range: while Impo is open, compares the photos taken since the chosen start (all of them for "All photos")
///   with what it shared, removes what is gone, and uploads the rest newest first, over Wi-Fi.
/// Each upload is a 640 px JPEG with no metadata, then the photo's row with its time, coordinates and place. Photos
/// only: no videos, screenshots or hidden photos. Coordinates and asset ids are never logged.
@MainActor @Observable
final class FamilyLibrarySharer: NSObject, PHPhotoLibraryChangeObserver {
    enum Status: Equatable {
        case idle
        /// Photos access is off; the person allows it in Settings.
        case needsAccess
        case working(done: Int, total: Int)
        case waitingForWiFi
        case shared(Int)
        case failed
    }
    private(set) var status = Status.idle
    /// Whether Impo sees only the photos the person picked (limited access): only those are shared.
    private(set) var limited = false
    /// Chosen photos Impo cannot read now (outside a limited access): they wait in the queue until allowed.
    private(set) var unreadable = 0

    /// The account client while sharing; nil stops.
    @ObservationIgnored private var client: InstantClient?
    @ObservationIgnored private var familyID: String?
    /// The account and Family this work is for; another one stops it.
    @ObservationIgnored private var key: String?
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var again = false
    @ObservationIgnored private var observing = false
    @ObservationIgnored private let geocoder = CLGeocoder()
    /// Places by cell of about 100 m; nil when Apple found none.
    @ObservationIgnored private var places: [String: String?] = [:]
    /// After a refused lookup (Apple limits how often an app may ask), photos go without a place until then.
    @ObservationIgnored private var namingPausedUntil = Date.distantPast
    /// The range of the last pass: only a range follows library changes.
    @ObservationIgnored private var followsLibrary = false

    static let batch = 20

    /// The work's key, which also names the chosen photos' queue: the account and the Family.
    nonisolated static func key(account: String?, family: String) -> String { "\(account ?? "")|\(family)" }

    /// Follows the app: a client while the person shares and Impo is in the foreground, or nil to stop.
    func use(_ client: InstantClient?, familyID: String?, key: String?) {
        if key != self.key { task?.cancel(); task = nil; again = false; places = [:]; self.key = key; status = .idle; unreadable = 0 }
        self.client = client; self.familyID = familyID
        guard client != nil else { task?.cancel(); task = nil; return }
        let access = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        if !observing, access == .authorized || access == .limited { PHPhotoLibrary.shared().register(self); observing = true }
        sync()
    }

    nonisolated func photoLibraryDidChange(_ changeInstance: PHChange) {
        // A new photo, a deletion or an edit: a range compares again after the library settles; chosen photos only
        // look again when the access may have grown (a photo picked outside a limited access becomes readable).
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(5))
            if self.followsLibrary || self.unreadable > 0 { self.sync() }
        }
    }

    /// Runs one pass, or one more after the running one.
    func sync() {
        guard client != nil else { return }
        if task != nil { again = true; return }
        let key = key
        task = Task { [weak self] in
            guard let self else { return }
            await self.pass(key)
            guard key == self.key else { return }
            self.task = nil
            if self.again, self.client != nil { self.again = false; self.sync() }
        }
    }


    /// The photos this iPhone shares now and those still waiting to upload: what the picker opens with.
    static func picked(client: InstantClient, familyID: String, key: String) async throws -> [String] {
        let mine = try await client.owner(familyID).myFamilyLibrary(library: PhotoLibraryID.current)
        let queued = ChosenQueue.read(key)
        return queued + mine.assetIds.subtracting(queued).sorted()
    }

    /// The person pressed Done in the picker with `picked` selected, while sharing chosen photos: the photos newly
    /// picked are queued (before anything is sent, so a stopped app keeps them), shared ones no longer picked are
    /// removed, and the queue uploads.
    func choose(_ picked: [String], client: InstantClient, familyID: String, key: String) async throws {
        let family = client.owner(familyID)
        let library = PhotoLibraryID.current
        let mine = try await family.myFamilyLibrary(library: library)
        let change = FamilyChosenPhotos.apply(picked: picked, shared: mine.assetIds, queued: ChosenQueue.read(key))
        ChosenQueue.write(change.queue, key)
        for start in stride(from: 0, to: change.remove.count, by: 200) {
            try await family.removeFamilyLibraryPhotos(Array(change.remove[start..<min(start + 200, change.remove.count)]), library: library)
        }
        if key == self.key { sync() }
    }


    private func pass(_ key: String?) async {
        let access = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        guard access == .authorized || access == .limited else { status = .needsAccess; return }
        limited = access == .limited
        guard let client, let familyID, let key else { return }
        // Every read and write names this Family: a super admin may be in several.
        let family = client.owner(familyID)
        let library = PhotoLibraryID.current
        do {
            let mine = try await family.myFamilyLibrary(library: library)
            guard key == self.key else { return }
            followsLibrary = mine.range.followsLibrary
            guard mine.range != .off else { status = .idle; return }
            let add: [PHAsset]
            var shared = mine.assetIds.count
            if mine.range == .chosen {
                add = chosenToUpload(shared: mine.assetIds, key: key, full: access == .authorized)
            } else {
                unreadable = 0
                // Only "All photos" shares without a start; a missing start never widens a narrower choice.
                guard mine.range == .all || mine.from != nil else { status = .failed; return }
                let assets = Self.photos(since: mine.from)
                let byID = Dictionary(assets.map { ($0.localIdentifier, $0) }, uniquingKeysWith: { first, _ in first })
                let plan = FamilyLibraryPlan.plan(local: assets.map { .init(id: $0.localIdentifier, date: $0.creationDate) }, shared: mine.assetIds)
                for start in stride(from: 0, to: plan.remove.count, by: 200) {
                    let chunk = Array(plan.remove[start..<min(start + 200, plan.remove.count)])
                    shared -= try await family.removeFamilyLibraryPhotos(chunk, library: library)
                    guard key == self.key else { return }
                }
                add = plan.add.compactMap { byID[$0.id] }
            }
            // The person picked chosen photos just now and waits for them: any network. A range goes over Wi-Fi.
            let anyNetwork = mine.range == .chosen
            var done = 0, ready: [FamilyLibraryUpload] = []
            if !add.isEmpty { status = .working(done: 0, total: add.count) }
            func store() async throws {
                shared += try await family.addFamilyLibraryPhotos(ready, library: library)
                if mine.range == .chosen { ChosenQueue.remove(ready.map(\.assetId), key) }
                done += ready.count; ready = []
            }
            for asset in add {
                try Task.checkCancellation()
                guard key == self.key else { return }
                // A photo that cannot be read now (an iCloud original not downloadable) is tried again next time.
                guard let thumbnail = await Self.thumbnail(asset) else { done += 1; continue }
                let thumbnailID = UUID().uuidString.lowercased()
                try await Self.upload(thumbnail.data, id: thumbnailID, using: family, anyNetwork: anyNetwork)
                let coordinate = asset.location.map(\.coordinate)
                let place = await name(coordinate)
                ready.append(FamilyLibraryUpload(assetId: asset.localIdentifier, thumbnailId: thumbnailID, thumbnailWidth: thumbnail.width, thumbnailHeight: thumbnail.height,
                                                 takenAt: asset.creationDate, latitude: coordinate?.latitude, longitude: coordinate?.longitude, place: place))
                if ready.count == Self.batch {
                    try await store()
                    guard key == self.key else { return }
                    status = .working(done: done, total: add.count)
                }
            }
            if !ready.isEmpty { try await store() }
            guard key == self.key else { return }
            status = .shared(max(0, shared))
        } catch is CancellationError {
        } catch let error as URLError where error.networkUnavailableReason == .expensive || error.networkUnavailableReason == .constrained {
            if key == self.key { status = .waitingForWiFi }
        } catch let error as InstantAPIError where error.statusCode == 409 {
            // Sharing was turned off on another device: nothing to do until it is on again.
            if key == self.key { status = .idle }
        } catch {
            if key == self.key { status = .failed }
        }
    }

    /// The queued chosen photos to upload, in the order picked. Those shared already leave the queue; a photo Photos
    /// does not have is dropped with full access (deleted) and waits with limited access (perhaps outside it).
    private func chosenToUpload(shared: Set<String>, key: String, full: Bool) -> [PHAsset] {
        let pending = FamilyChosenPhotos.pending(queued: ChosenQueue.read(key), shared: shared)
        ChosenQueue.remove(pending.done, key)
        let found = Self.assets(pending.upload)
        let missing = pending.upload.filter { found[$0] == nil }
        if full { ChosenQueue.remove(missing, key); unreadable = 0 } else { unreadable = missing.count }
        return pending.upload.compactMap { found[$0] }
    }

    /// Photos by asset id that Impo can read now: images that are not hidden.
    static func assets(_ ids: [String]) -> [String: PHAsset] {
        guard !ids.isEmpty else { return [:] }
        let options = PHFetchOptions()
        options.includeHiddenAssets = false
        var found: [String: PHAsset] = [:]
        PHAsset.fetchAssets(withLocalIdentifiers: ids, options: options).enumerateObjects { asset, _, _ in
            if asset.mediaType == .image { found[asset.localIdentifier] = asset }
        }
        return found
    }

    /// Photos taken since `start` (every photo when nil), newest first: images only, no screenshots, no hidden photos.
    static func photos(since start: Date?) -> [PHAsset] {
        let options = PHFetchOptions()
        if let start { options.predicate = NSPredicate(format: "creationDate >= %@", start as NSDate) }
        options.includeHiddenAssets = false
        options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        let result = PHAsset.fetchAssets(with: .image, options: options)
        var assets: [PHAsset] = []
        assets.reserveCapacity(result.count)
        result.enumerateObjects { asset, _, _ in
            if !asset.mediaSubtypes.contains(.photoScreenshot) { assets.append(asset) }
        }
        return assets
    }

    /// The photo upright at most 640 px per side, as a JPEG with no EXIF, GPS or other metadata, at most 1 MiB.
    static func thumbnail(_ asset: PHAsset) async -> ImageEncoder.Encoded? {
        let options = PHImageRequestOptions()
        options.deliveryMode = .highQualityFormat
        options.resizeMode = .exact
        options.isNetworkAccessAllowed = true
        let side = CGFloat(ImageEncoder.previewPixels)
        let image: UIImage? = await withCheckedContinuation { done in
            // With highQualityFormat the handler runs once.
            PHImageManager.default().requestImage(for: asset, targetSize: CGSize(width: side, height: side), contentMode: .aspectFit, options: options) { image, _ in
                done.resume(returning: image)
            }
        }
        guard let image else { return nil }
        return ImageEncoder.preview(of: image)
    }

    private static func upload(_ data: Data, id: String, using family: InstantClient, anyNetwork: Bool) async throws {
        let checksum = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        let ticket = try await family.prepareAttachment(id: id, name: "photo.jpg", mediaType: "image/jpeg", sizeBytes: data.count, sha256: checksum, purpose: "familyPhoto")
        try await AttachmentObjectUpload.put(ticket, data, expensive: anyNetwork)
        let file = try await family.completeAttachment(id)
        guard file.id == id, file.status == "ready" else { throw InstantClientError.invalidResponse }
    }

    /// The place a photo was taken, named once per cell of about 100 m.
    private func name(_ coordinate: CLLocationCoordinate2D?) async -> String? {
        guard let coordinate else { return nil }
        let cell = String(format: "%.3f,%.3f", coordinate.latitude, coordinate.longitude)
        if let known = places[cell] { return known }
        guard Date() >= namingPausedUntil else { return nil }
        do {
            let mark = try await geocoder.reverseGeocodeLocation(CLLocation(latitude: coordinate.latitude, longitude: coordinate.longitude)).first
            let place = mark.flatMap(FamilyPlaceNames.name)
            places[cell] = .some(place)
            return place
        } catch {
            namingPausedUntil = Date().addingTimeInterval(60)
            return nil
        }
    }
}

extension ImageEncoder {
    nonisolated static func sendCopy(of image: UIImage) -> Encoded? { encode(image, pixels: sendPixels, bytes: sendBytes) }
    nonisolated static func preview(of image: UIImage) -> Encoded? { encode(image, pixels: previewPixels, bytes: previewBytes) }

    nonisolated static func encode(_ image: UIImage, pixels: Int, bytes: Int) -> Encoded? {
        let width = image.size.width * image.scale, height = image.size.height * image.scale
        guard width > 0, height > 0 else { return nil }
        let scale = min(1, CGFloat(pixels) / max(width, height))
        let size = CGSize(width: max(1, (width * scale).rounded(.down)), height: max(1, (height * scale).rounded(.down)))
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1; format.opaque = true
        let drawn = UIGraphicsImageRenderer(size: size, format: format).image { context in
            UIColor.white.setFill(); context.fill(CGRect(origin: .zero, size: size))
            image.draw(in: CGRect(origin: .zero, size: size))
        }
        guard let cgImage = drawn.cgImage else { return nil }
        return jpeg(cgImage, bytes: bytes)
    }
}

/// Chosen photos the person picked on this iPhone and that are not shared yet, in the order picked, per account and
/// Family. Kept in the app's defaults, so a stopped app still uploads them; signing out removes them with the rest.
enum ChosenQueue {
    private static func name(_ key: String) -> String { "instant.familyChosen." + key }

    static func read(_ key: String, defaults: UserDefaults = .standard) -> [String] { defaults.stringArray(forKey: name(key)) ?? [] }

    static func write(_ ids: [String], _ key: String, defaults: UserDefaults = .standard) {
        if ids.isEmpty { defaults.removeObject(forKey: name(key)) } else { defaults.set(ids, forKey: name(key)) }
    }

    static func remove(_ ids: [String], _ key: String, defaults: UserDefaults = .standard) {
        guard !ids.isEmpty else { return }
        let gone = Set(ids)
        write(read(key, defaults: defaults).filter { !gone.contains($0) }, key, defaults: defaults)
    }
}
