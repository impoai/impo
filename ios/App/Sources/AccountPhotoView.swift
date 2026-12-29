import AVFoundation
import ClerkKit
import PhotosUI
import SwiftUI

struct AvatarCropPosition: Equatable, Sendable {
    var zoom: CGFloat = 1
    var offset: CGSize = .zero
}

struct AvatarCropGeometry: Sendable {
    static let outputLimit = 1024
    let pixels: CGSize

    init?(pixels: CGSize) {
        guard pixels.width.isFinite, pixels.height.isFinite, pixels.width >= 1, pixels.height >= 1 else { return nil }
        self.pixels = pixels
    }

    var shortSide: CGFloat { min(pixels.width, pixels.height) }
    var maximumZoom: CGFloat { max(1, min(5, shortSide / CGFloat(Self.outputLimit))) }

    func accessibilityZoomValue(for zoom: CGFloat, locale: Locale) -> String {
        Double(limitedZoom(zoom)).formatted(.percent.precision(.fractionLength(0)).locale(locale))
    }

    func clamped(_ position: AvatarCropPosition) -> AvatarCropPosition {
        let zoom = limitedZoom(position.zoom)
        let side = shortSide / zoom
        let limitX = (pixels.width / side - 1) / 2
        let limitY = (pixels.height / side - 1) / 2
        let offset = CGSize(width: min(max(position.offset.width, -limitX), limitX),
                            height: min(max(position.offset.height, -limitY), limitY))
        return AvatarCropPosition(zoom: zoom, offset: offset)
    }

    func adjusted(_ position: AvatarCropPosition, zoom: CGFloat, anchor: CGSize = .zero, drag: CGSize = .zero) -> AvatarCropPosition {
        let position = clamped(position)
        let zoom = limitedZoom(zoom)
        let ratio = zoom / position.zoom
        let offset = CGSize(width: anchor.width + (position.offset.width - anchor.width) * ratio + drag.width,
                            height: anchor.height + (position.offset.height - anchor.height) * ratio + drag.height)
        return clamped(AvatarCropPosition(zoom: zoom, offset: offset))
    }

    func sourceRect(for position: AvatarCropPosition) -> CGRect {
        let position = clamped(position)
        let side = shortSide / position.zoom
        let x = min(max(0, (pixels.width - side) / 2 - position.offset.width * side), pixels.width - side)
        let y = min(max(0, (pixels.height - side) / 2 - position.offset.height * side), pixels.height - side)
        return CGRect(x: x, y: y, width: side, height: side)
    }

    func doubleTapped(_ position: AvatarCropPosition, at location: CGPoint, canvas: CGSize, frameSide: CGFloat) -> AvatarCropPosition {
        if position.zoom > 1 { return AvatarCropPosition() }
        return adjusted(position, zoom: 2, anchor: Self.frameOffset(at: location, canvas: canvas, side: frameSide))
    }

    static func frameOffset(at point: CGPoint, canvas: CGSize, side: CGFloat) -> CGSize {
        CGSize(width: (point.x - canvas.width / 2) / side, height: (point.y - canvas.height / 2) / side)
    }

    private func limitedZoom(_ zoom: CGFloat) -> CGFloat {
        zoom.isFinite ? min(max(1, zoom), maximumZoom) : 1
    }
}

struct AvatarCropSource: Identifiable, Sendable {
    let id = UUID()
    let image: UIImage
    let geometry: AvatarCropGeometry

    init?(image: UIImage) {
        let pixels = CGSize(width: image.size.width * image.scale, height: image.size.height * image.scale)
        guard let geometry = AvatarCropGeometry(pixels: pixels) else { return nil }
        self.image = image
        self.geometry = geometry
    }

    static func load(_ item: PhotosPickerItem) async throws -> AvatarCropSource? {
        guard let bytes = try await item.loadTransferable(type: Data.self) else { return nil }
        try Task.checkCancellation()
        return UIImage(data: bytes).flatMap(AvatarCropSource.init)
    }

    func jpeg(for position: AvatarCropPosition, groupPicture: Bool = false) -> Data {
        let crop = geometry.sourceRect(for: position)
        let side = min(CGFloat(groupPicture ? 192 : AvatarCropGeometry.outputLimit), crop.width.rounded(.down))
        let scale = side / crop.width
        let pixels = geometry.pixels
        let size = CGSize(width: side, height: side)
        let bounds = CGRect(x: -crop.minX * scale, y: -crop.minY * scale,
                            width: pixels.width * scale, height: pixels.height * scale)
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        format.opaque = true
        return UIGraphicsImageRenderer(size: size, format: format).jpegData(withCompressionQuality: groupPicture ? 0.78 : 0.85) { context in
            context.cgContext.setFillColor(CGColor(gray: 1, alpha: 1))
            context.fill(CGRect(origin: .zero, size: size))
            image.draw(in: bounds)
        }
    }
}

struct AvatarCropView: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.locale) private var locale
    @State private var position = AvatarCropPosition()
    @GestureState private var manipulation: AvatarCropPosition?
    @State private var export: AvatarCropPosition?
    @State private var cancelled = false
    let source: AvatarCropSource
    var groupPicture = false
    let onDone: (Data) -> Void

    var body: some View {
        VStack(spacing: 0) {
            GeometryReader { proxy in
                let side = max(1, min(440, proxy.size.width - 40, proxy.size.height - 24))
                canvas(size: proxy.size, side: side)
            }
            controls
        }
        .background(Color(white: 0.05).ignoresSafeArea())
        .preferredColorScheme(.dark)
        .interactiveDismissDisabled()
        .accessibilityAction(.escape, cancel)
        .accessibilityIdentifier("avatar.crop")
        .task(id: export) {
            guard let export else { return }
            let source = source, groupPicture = groupPicture
            let jpeg = await Task.detached(priority: .userInitiated) { source.jpeg(for: export, groupPicture: groupPicture) }.value
            guard !Task.isCancelled, !cancelled else { return }
            onDone(jpeg)
            dismiss()
        }
    }

    private func canvas(size: CGSize, side: CGFloat) -> some View {
        let visible = manipulation ?? position
        let pixels = source.geometry.pixels
        let scale = side / source.geometry.shortSide
        let frame = CGRect(x: (size.width - side) / 2, y: (size.height - side) / 2, width: side, height: side)
        return ZStack {
            Image(uiImage: source.image).resizable()
                .frame(width: pixels.width * scale, height: pixels.height * scale)
                .scaleEffect(visible.zoom)
                .position(x: frame.midX + visible.offset.width * side, y: frame.midY + visible.offset.height * side)
            Path { path in
                path.addRect(CGRect(origin: .zero, size: size))
                path.addRect(frame)
            }.fill(.black.opacity(0.62), style: FillStyle(eoFill: true))
            Rectangle().strokeBorder(.white.opacity(0.5), lineWidth: 1)
                .overlay {
                    RoundedRectangle(cornerRadius: side * (groupPicture ? 0.25 : 0.5), style: .circular)
                        .strokeBorder(.white, lineWidth: 1.5).shadow(color: .black.opacity(0.85), radius: 2)
                }
                .frame(width: side, height: side)
                .position(x: frame.midX, y: frame.midY)
        }
        .frame(width: size.width, height: size.height).clipped()
        .contentShape(Rectangle())
        .gesture(manipulate(size: size, side: side))
        .onTapGesture(count: 2, coordinateSpace: .local) { location in
            guard export == nil else { return }
            settle(source.geometry.doubleTapped(position, at: location, canvas: size, frameSide: side))
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Crop photo")
        .accessibilityValue(Text(verbatim: source.geometry.accessibilityZoomValue(for: position.zoom, locale: locale)))
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: setZoom(position.zoom + 0.25)
            case .decrement: setZoom(position.zoom - 0.25)
            @unknown default: break
            }
        }
        .accessibilityIdentifier("avatar.crop.frame")
        .allowsHitTesting(export == nil)
    }

    private var controls: some View {
        VStack(spacing: AppSpace.s2) {
            if ProcessInfo.processInfo.isMacCatalystApp, source.geometry.maximumZoom > 1 {
                Slider(value: Binding(get: { position.zoom }, set: { setZoom($0, animated: false) }),
                       in: 1...source.geometry.maximumZoom) { Text("Zoom") }
                    .tint(InstantStyle.forest).disabled(export != nil)
            }
            HStack(spacing: AppSpace.s4) {
                Button("Cancel", role: .cancel, action: cancel)
                    .buttonStyle(SecondaryButtonStyle()).keyboardShortcut(.cancelAction)
                    .accessibilityIdentifier("avatar.crop.cancel")
                Spacer(minLength: 0)
                Button { export = manipulation ?? position } label: {
                    if export != nil { ProgressView().tint(InstantStyle.onForest).accessibilityLabel("Done") }
                    else { Text("Done") }
                }
                .buttonStyle(PrimaryButtonStyle()).frame(maxWidth: 160).keyboardShortcut(.defaultAction)
                .disabled(export != nil).accessibilityIdentifier("avatar.crop.done")
            }
        }
        .frame(maxWidth: 440)
        .padding(.horizontal, AppSpace.s4).padding(.vertical, AppSpace.s3)
        .frame(maxWidth: .infinity)
    }

    private func manipulate(size: CGSize, side: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 4).simultaneously(with: MagnifyGesture())
            .updating($manipulation) { value, state, _ in
                state = adjusted(drag: value.first, pinch: value.second, size: size, side: side)
            }
            .onEnded { value in
                settle(adjusted(drag: value.first, pinch: value.second, size: size, side: side))
            }
    }

    private func adjusted(drag: DragGesture.Value?, pinch: MagnifyGesture.Value?, size: CGSize, side: CGFloat) -> AvatarCropPosition {
        let point = pinch?.startAnchor ?? .center
        let location = CGPoint(x: point.x * size.width, y: point.y * size.height)
        let anchor = AvatarCropGeometry.frameOffset(at: location, canvas: size, side: side)
        let translation = drag?.translation ?? .zero
        return source.geometry.adjusted(position, zoom: position.zoom * (pinch?.magnification ?? 1), anchor: anchor,
                                        drag: CGSize(width: translation.width / side, height: translation.height / side))
    }

    private func setZoom(_ zoom: CGFloat, animated: Bool = true) {
        guard export == nil else { return }
        settle(source.geometry.adjusted(position, zoom: zoom), animated: animated)
    }

    private func settle(_ target: AvatarCropPosition, animated: Bool = true) {
        withAnimation(animated && !reduceMotion ? .easeOut(duration: 0.18) : nil) { position = target }
    }

    private func cancel() {
        cancelled = true
        dismiss()
    }
}

struct AccountPhotoState: Equatable {
    enum Change: Equatable {
        case upload(Data)
        case remove
    }

    enum Step: Equatable {
        case change(Change)
        case refresh(Change)
    }

    enum Phase: Equatable {
        case idle
        case running(Step)
        case failed(Step)
    }

    private(set) var phase: Phase = .idle

    var isBusy: Bool {
        if case .running = phase { return true }
        return false
    }

    var canRetry: Bool {
        if case .failed = phase { return true }
        return false
    }

    mutating func upload(_ data: Data) -> Step? {
        guard !isBusy else { return nil }
        let next = Step.change(.upload(data))
        phase = .running(next)
        return next
    }

    mutating func remove() -> Step? {
        guard !isBusy else { return nil }
        let next = Step.change(.remove)
        phase = .running(next)
        return next
    }

    mutating func refreshAfterChange() {
        if case .running(.change(let change)) = phase { phase = .running(.refresh(change)) }
    }

    mutating func failed() {
        if case .running(let step) = phase { phase = .failed(step) }
    }

    mutating func retry() -> Step? {
        guard case .failed(let step) = phase else { return nil }
        phase = .running(step)
        return step
    }

    mutating func finish() { phase = .idle }
}

@MainActor @Observable
final class AccountPhotoEditor {
    private(set) var state = AccountPhotoState()
    var feedback: SettingsSaveFeedback?
    private var authorization: String?
    private var generation = 0
    private var preview: (address: String, image: UIImage)?

    func bind(_ scope: String?) {
        guard authorization != scope else { return }
        authorization = scope
        generation += 1
        state = AccountPhotoState()
        feedback = nil
        preview = nil
    }

    func picture(at address: String, scope: String) -> UIImage? {
        guard authorization == scope, preview?.address == address else { return nil }
        return preview?.image
    }

    func upload(_ jpeg: Data, using app: AppModel) {
        guard let scope = app.accountPhotoAuthorization else { return }
        bind(scope)
        guard let step = state.upload(jpeg) else { return }
        start(step, scope: scope, app: app)
    }

    func remove(using app: AppModel) {
        guard let scope = app.accountPhotoAuthorization else { return }
        bind(scope)
        guard let step = state.remove() else { return }
        start(step, scope: scope, app: app)
    }

    func retry(using app: AppModel) {
        guard let scope = app.accountPhotoAuthorization, scope == authorization, let step = state.retry() else { return }
        start(step, scope: scope, app: app)
    }

    private func start(_ step: AccountPhotoState.Step, scope: String, app: AppModel) {
        feedback = nil
        let generation = generation
        Task { await perform(step, scope: scope, generation: generation, app: app) }
    }

    private func isCurrent(_ scope: String, generation: Int, app: AppModel) -> Bool {
        self.generation == generation && authorization == scope && app.accountPhotoAuthorization == scope
    }

    private func perform(_ step: AccountPhotoState.Step, scope: String, generation: Int, app: AppModel) async {
        guard isCurrent(scope, generation: generation, app: app), let user = app.accountPhotoUser else { return }
        do {
            let change: AccountPhotoState.Change
            switch step {
            case .change(let pending):
                change = pending
                switch change {
                case .upload(let bytes): _ = try await user.setProfileImage(imageData: bytes)
                case .remove: _ = try await user.deleteProfileImage()
                }
                guard isCurrent(scope, generation: generation, app: app) else { return }
                state.refreshAfterChange()
            case .refresh(let accepted):
                change = accepted
            }
            try await Clerk.shared.refreshClient()
            guard isCurrent(scope, generation: generation, app: app) else { return }
            switch change {
            case .upload(let bytes):
                guard let address = app.accountImageURL?.absoluteString else { throw AccountPhotoError.unconfirmed }
                preview = FaceImages.shared.prime(bytes, address: address).map { (address, $0) }
            case .remove:
                guard app.accountImageURL == nil else { throw AccountPhotoError.unconfirmed }
                preview = nil
            }
            state.finish()
            feedback = .saved
            if app.familyEnabled { await app.family.refresh(using: app) }
        } catch {
            guard isCurrent(scope, generation: generation, app: app) else { return }
            state.failed()
            feedback = .error(String(localized: "Couldn't update your photo. Try again."))
        }
    }

    private enum AccountPhotoError: Error { case unconfirmed }
}

extension AppModel {
    var accountPhotoUser: ClerkKit.User? {
        guard usesRealAuth, ClerkConfig.isConfigured, Clerk.shared.session?.status == .active else { return nil }
        return Clerk.shared.user
    }

    var accountPhotoAuthorization: String? { accountPhotoUser == nil ? nil : listeningAuthorizationID }

    func personImageAddress(_ serverAddress: String?, isSelf: Bool) -> String? {
        guard isSelf, accountPhotoUser != nil else { return serverAddress }
        return accountImageURL?.absoluteString
    }

    func ownPhotoPreview(address: String, isSelf: Bool) -> UIImage? {
        guard isSelf, let scope = accountPhotoAuthorization else { return nil }
        return accountPhoto.picture(at: address, scope: scope)
    }
}

struct AccountPhotoView: View {
    @Environment(AppModel.self) private var app
    @State private var pickingPhoto = false
    @State private var capturing = false
    @State private var pickerScope: String?
    @State private var selection: PhotosPickerItem?
    @State private var loadingPhoto = false
    @State private var capturedPhoto: UIImage?
    @State private var crop: AvatarCropSource?

    @ViewBuilder private func photoChoices(_ scope: String?) -> some View {
        Button { pickerScope = scope; pickingPhoto = true } label: {
            ImpoLabel(String(localized: "Choose a photo"), icon: "image")
        }
        if UIImagePickerController.isSourceTypeAvailable(.camera) {
            Button { openCamera(scope: scope) } label: {
                ImpoLabel(String(localized: "Take a photo"), icon: "camera")
            }
        }
    }

    var body: some View {
        @Bindable var editor = app.accountPhoto
        let scope = app.accountPhotoAuthorization
        let busy = loadingPhoto || editor.state.isBusy
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            SectionEyebrow(text: String(localized: "Your photo"))
            if scope != nil {
                Menu { photoChoices(scope) } label: {
                    PersonAvatar(name: app.accountName, imageURL: nil, size: 72, isSelf: true)
                        .overlay(alignment: .bottomTrailing) { EditPictureBadge(size: 26).offset(x: 4, y: 4) }
                }
                .disabled(busy)
                .accessibilityLabel(String(localized: "Change photo"))
                .accessibilityIdentifier("settings.account.photo.avatar")
            } else {
                PersonAvatar(name: app.accountName, imageURL: nil, size: 72, isSelf: true)
            }
            if scope != nil {
                Menu { photoChoices(scope) } label: {
                    ImpoLabel(String(localized: "Change photo"), icon: "image")
                        .frame(minHeight: 44)
                }
                .disabled(busy)
                .accessibilityIdentifier("settings.account.photo.change")
                if app.accountImageURL != nil {
                    Button("Remove photo", role: .destructive) { editor.remove(using: app) }
                        .buttonStyle(TextButtonStyle()).disabled(busy)
                        .accessibilityIdentifier("settings.account.photo.remove")
                }
            }
            if busy {
                ProgressView(progressTitle)
                    .font(AppFont.meta).accessibilityIdentifier("settings.account.photo.progress")
            }
            SettingsSaveStatus(feedback: $editor.feedback, savedIdentifier: "settings.account.photo.saved")
            if editor.state.canRetry {
                Button("Retry") { editor.retry(using: app) }.buttonStyle(SecondaryButtonStyle()).disabled(busy)
                    .accessibilityIdentifier("settings.account.photo.retry")
            }
        }
        .photosPicker(isPresented: $pickingPhoto, selection: $selection, matching: .images)
        .task(id: selection) {
            if let selection { await load(selection) }
        }
        .fullScreenCover(isPresented: $capturing, onDismiss: finishCapture) {
            CameraCapture { image in
                capturedPhoto = image
                capturing = false
            }.ignoresSafeArea()
        }
        .fullScreenCover(item: Binding(get: { pickingPhoto || capturing ? nil : crop }, set: { crop = $0 })) { source in
            AvatarCropView(source: source) { jpeg in
                guard crop?.id == source.id, let pickerScope, pickerScope == app.accountPhotoAuthorization else { return }
                editor.upload(jpeg, using: app)
            }
        }
        .onChange(of: scope, initial: true) { old, scope in
            editor.bind(scope)
            if old != scope {
                pickingPhoto = false; capturing = false; selection = nil; pickerScope = nil
                capturedPhoto = nil; crop = nil; loadingPhoto = false
            }
        }
    }

    private var progressTitle: String {
        if loadingPhoto { return String(localized: "Preparing photo…") }
        if case .running(.change(.upload)) = app.accountPhoto.state.phase { return String(localized: "Uploading…") }
        return String(localized: "Saving…")
    }

    private func load(_ item: PhotosPickerItem) async {
        guard let pickerScope, pickerScope == app.accountPhotoAuthorization else { return }
        loadingPhoto = true
        defer { if selection == item { selection = nil; loadingPhoto = false } }
        let source = try? await AvatarCropSource.load(item)
        guard !Task.isCancelled, selection == item, pickerScope == app.accountPhotoAuthorization else { return }
        openCrop(source)
    }

    private func finishCapture() {
        let image = capturedPhoto
        capturedPhoto = nil
        guard let image, let pickerScope, pickerScope == app.accountPhotoAuthorization else { return }
        openCrop(AvatarCropSource(image: image))
    }

    private func openCrop(_ source: AvatarCropSource?) {
        if let source { crop = source }
        else { app.accountPhoto.feedback = .error(String(localized: "Couldn't open that photo. Choose another and try again.")) }
    }

    private func openCamera(scope: String?) {
        guard UIImagePickerController.isSourceTypeAvailable(.camera) else { return }
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .denied, .restricted:
            app.accountPhoto.feedback = .error(String(localized: "Allow camera access for Impo in Settings to take a photo."))
        default:
            pickerScope = scope
            capturing = true
        }
    }
}
