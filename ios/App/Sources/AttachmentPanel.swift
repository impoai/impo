import Photos
import SwiftUI
import UIKit

/// The composer's attachment panel, in place of the keyboard (docs/composer.md):
/// Camera, Photos, Files and, in Main Chat, Call and Live; then the newest photos the app may read.
/// A tap on a recent photo only selects it; `Add` attaches the selection and closes the panel.
struct AttachmentPanel: View {
    let actions: AttachmentActions
    let identifier: String
    /// False: only Call and Live; no Camera, Photos, Files or recent photos.
    var attaches = true
    var onCall: (() -> Void)?
    var onLive: (() -> Void)?
    let close: () -> Void
    @State private var photos = RecentPhotos()

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s4) {
            HStack(spacing: AppSpace.s2) {
                if attaches {
                    tile(String(localized: "Camera"), icon: "camera", id: "camera") { close(); actions.openCamera() }.disabled(actions.disabled)
                    tile(String(localized: "Photos"), icon: "image", id: "photos") { close(); actions.openPhotos() }.disabled(actions.disabled)
                    tile(String(localized: "Files"), icon: "paperclip", id: "files") { close(); actions.openFiles() }.disabled(actions.disabled)
                }
                if let onCall { tile(String(localized: "Call"), icon: "phone", id: "call", action: onCall) }
                if let onLive { tile(String(localized: "Live"), icon: "audio-lines", id: "live", action: onLive) }
            }
            if attaches { recent }
        }
        .padding(.horizontal, 4)
        .task { if attaches { photos.load() } }
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(identifier)
    }

    private func tile(_ title: String, icon: String, id: String, action: @escaping () -> Void) -> some View {
        Button { Haptics.action(); action() } label: {
            VStack(spacing: AppSpace.s2) {
                ImpoIcon(icon, size: 22).foregroundStyle(InstantStyle.iconStrong)
                Text(title).font(AppFont.meta).foregroundStyle(InstantStyle.muted).lineLimit(1).minimumScaleFactor(0.8)
            }
            .frame(maxWidth: .infinity, minHeight: 84)
            .background(InstantStyle.paperElevated, in: RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
            .overlay(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous).strokeBorder(InstantStyle.border, lineWidth: 1))
            .contentShape(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
        }
        .buttonStyle(PressStyle())
        .accessibilityIdentifier("\(identifier).\(id)")
    }

    @ViewBuilder private var recent: some View {
        switch photos.access {
        case .unknown:
            EmptyView()
        case .notDetermined, .denied:
            VStack(spacing: AppSpace.s3) {
                Text("Allow photo access to pick recent photos here.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                HStack(spacing: AppSpace.s2) {
                    if photos.access == .notDetermined {
                        Button("Allow access") { Task { await photos.request() } }.buttonStyle(SecondaryButtonStyle())
                            .accessibilityIdentifier("\(identifier).photos.allow")
                    } else {
                        Button("Open Settings") {
                            #if targetEnvironment(macCatalyst)
                            if let url = URL(string: UIApplication.openSettingsURLString) { MacLinks.open(MacLinks.systemSettings(for: url)) }
                            #else
                            if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                            #endif
                        }.buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("\(identifier).photos.settings")
                    }
                    Button("Take a photo") { close(); actions.openCamera() }.buttonStyle(SecondaryButtonStyle())
                        .disabled(actions.disabled).accessibilityIdentifier("\(identifier).photos.camera")
                }
            }
            .frame(maxWidth: .infinity).padding(.vertical, AppSpace.s2)
            .accessibilityIdentifier("\(identifier).photos.access")
        case .limited, .full:
            ScrollView(.horizontal) {
                LazyHStack(spacing: AppSpace.s2) {
                    if photos.access == .limited {
                        Button { photos.chooseMore() } label: {
                            VStack(spacing: AppSpace.s1) {
                                ImpoIcon("plus", size: 20)
                                Text("Add more photos").font(AppFont.scaled(11)).multilineTextAlignment(.center)
                            }
                            .foregroundStyle(InstantStyle.muted).frame(width: 84, height: 84)
                            .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
                        }.buttonStyle(PressStyle()).accessibilityIdentifier("\(identifier).photos.more")
                    }
                    ForEach(photos.assets, id: \.localIdentifier) { asset in
                        let order = photos.selected.firstIndex(of: asset.localIdentifier)
                        RecentPhotoThumbnail(asset: asset, manager: photos.images, order: order.map { $0 + 1 }) {
                            Haptics.tap()
                            photos.toggle(asset.localIdentifier, limit: actions.remaining)
                        }.disabled(order == nil && (actions.disabled || photos.selected.count >= actions.remaining))
                    }
                }
            }
            .scrollIndicators(.hidden).frame(height: 84)
            .accessibilityIdentifier("\(identifier).photos.recent")
            // Always in place, so choosing a photo never moves the strip under the finger.
            Group {
                Button {
                    Haptics.action()
                    let chosen = photos.chosen, photos = photos
                    close()
                    actions.addPhotos(chosen.count) {
                        var picked: [Data] = []
                        for asset in chosen { if let data = await photos.data(for: asset) { picked.append(data) } }
                        return picked
                    }
                } label: {
                    Text(photos.selected.isEmpty ? String(localized: "Tap photos to choose") : String(localized: "Add \(photos.selected.count) photos")).frame(maxWidth: .infinity)
                }
                .buttonStyle(PrimaryButtonStyle()).disabled(actions.disabled || photos.selected.isEmpty)
                .accessibilityIdentifier("\(identifier).photos.add")
            }
        }
    }
}

private struct RecentPhotoThumbnail: View {
    let asset: PHAsset
    let manager: PHCachingImageManager
    /// Position in the selection, from 1; nil when not selected.
    let order: Int?
    let action: () -> Void
    @State private var image: UIImage?

    var body: some View {
        Button(action: action) {
            ZStack(alignment: .topTrailing) {
                InstantStyle.secondary
                if let image { Image(uiImage: image).resizable().scaledToFill().frame(width: 84, height: 84).clipped() }
                if order != nil { Color.black.opacity(0.18) }
                // The selection mark: an empty ring, or the photo's number in the selection.
                ZStack {
                    if let order {
                        Circle().fill(InstantStyle.forest)
                        Text("\(order)").font(AppFont.scaled(12).weight(.semibold)).foregroundStyle(InstantStyle.onForest)
                    } else {
                        Circle().fill(.black.opacity(0.12))
                    }
                    Circle().strokeBorder(.white, lineWidth: 1.5)
                }
                .frame(width: 22, height: 22).padding(5)
            }
            .frame(width: 84, height: 84)
            .clipShape(RoundedRectangle(cornerRadius: AppRadii.md, style: .continuous))
        }
        .buttonStyle(PressStyle())
        .accessibilityLabel(asset.creationDate.map { "Photo, \($0.formatted(date: .abbreviated, time: .shortened))" } ?? String(localized: "Photo"))
        .accessibilityValue(order.map { "Selected, \($0)" } ?? "")
        .accessibilityAddTraits(order == nil ? [] : .isSelected)
        .accessibilityHint(order == nil ? String(localized: "Selects this photo") : String(localized: "Removes this photo from the selection"))
        .task(id: asset.localIdentifier) {
            let options = PHImageRequestOptions()
            options.deliveryMode = .opportunistic
            options.isNetworkAccessAllowed = true
            let scale = UITraitCollection.current.displayScale
            manager.requestImage(for: asset, targetSize: CGSize(width: 84 * scale, height: 84 * scale), contentMode: .aspectFill, options: options) { @Sendable result, _ in
                if let result { Task { @MainActor in image = result } }
            }
        }
    }
}

/// The newest photos the app may read, and the access the person gave (full, limited, none yet, or denied).
@MainActor @Observable
final class RecentPhotos {
    enum Access { case unknown, notDetermined, denied, limited, full }
    private(set) var access: Access = .unknown
    private(set) var assets: [PHAsset] = []
    /// Selected photos in the order they were tapped; nothing is attached until Add.
    private(set) var selected: [String] = []
    @ObservationIgnored let images = PHCachingImageManager()
    /// How many of the newest photos are read; Photo Recap reads more than the composer.
    @ObservationIgnored var fetchLimit = 30

    var chosen: [PHAsset] { selected.compactMap { id in assets.first { $0.localIdentifier == id } } }

    func toggle(_ id: String, limit: Int) {
        if let index = selected.firstIndex(of: id) { selected.remove(at: index) }
        else if selected.count < limit { selected.append(id) }
    }

    func load() {
        switch PHPhotoLibrary.authorizationStatus(for: .readWrite) {
        case .notDetermined: access = .notDetermined; assets = []
        case .denied, .restricted: access = .denied; assets = []
        case .limited: access = .limited; fetch()
        case .authorized: access = .full; fetch()
        @unknown default: access = .denied; assets = []
        }
    }

    func request() async {
        _ = await PHPhotoLibrary.requestAuthorization(for: .readWrite)
        load()
    }

    private func fetch() {
        let options = PHFetchOptions()
        options.sortDescriptors = [NSSortDescriptor(key: "creationDate", ascending: false)]
        options.fetchLimit = fetchLimit
        let result = PHAsset.fetchAssets(with: .image, options: options)
        var found: [PHAsset] = []
        result.enumerateObjects { asset, _, _ in found.append(asset) }
        assets = found
        selected.removeAll { id in !found.contains { $0.localIdentifier == id } }
    }

    /// Limited access: the system sheet that changes which photos Impo may read. `then` runs after the selection
    /// was read again.
    func chooseMore(then: (@MainActor () -> Void)? = nil) {
        guard let root = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.keyWindow }).first?.rootViewController else { return }
        var top = root
        while let next = top.presentedViewController { top = next }
        PHPhotoLibrary.shared().presentLimitedLibraryPicker(from: top) { @Sendable [weak self] _ in Task { @MainActor in self?.load(); then?() } }
    }

    func data(for asset: PHAsset) async -> Data? {
        let options = PHImageRequestOptions()
        options.isNetworkAccessAllowed = true
        options.deliveryMode = .highQualityFormat
        options.version = .current
        let data: Data? = await withCheckedContinuation { continuation in
            PHImageManager.default().requestImageDataAndOrientation(for: asset, options: options) { @Sendable data, _, _, _ in continuation.resume(returning: data) }
        }
        return data
    }
}
