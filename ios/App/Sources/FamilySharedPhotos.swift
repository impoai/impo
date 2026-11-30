import SwiftUI
import MapKit
import Photos
import InstantClient

/// Photos in a Family's sidebar, where Photo Recap is in the person's own space, and opened the same way
/// (contracts/family-everyday.md, Shared photos, In the iOS app). The top card is the person's own choice, started the
/// way Photo Recap is: Choose photos (the photos they pick, and no others) or how far back automatically, one clear
/// statement of what is uploaded and who sees it, then the system photo picker or Share photos; once on, it shows the
/// progress, adds or removes chosen photos, changes the choice and stops sharing. Below are the photos everyone in
/// the Family shares, on a map and as a grid.
struct FamilyPhotosPage: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @Environment(AppModel.self) private var app
    let familyName: String
    /// What to share, while sharing is off: chosen photos unless the person picks a range.
    @State private var choice = MyPhotosRange.chosen
    @State private var busy = false
    @State private var confirmStop = false
    /// A range picked while chosen photos are shared: it shares many more photos, so it asks first.
    @State private var confirmRange: MyPhotosRange?
    @State private var denied = false
    @State private var failed = false
    @State private var picking: ChosenPhotosRequest?

    /// The person's own sharing in the open Family; nil until that Family is read, so the card never shows another
    /// Family's choice or "off" for a moment.
    private var shared: FamilyPhotoSharing? { app.family.openFamily(app.activeOwnerID)?.photoSharing }
    private var current: FamilyPhotoSharing { shared ?? .off }
    /// The queue and the sharer's work belong to the account and the Family the sharer follows.
    private var familyID: String? { app.family.family?.id }
    private var key: String? { familyID.map { FamilyLibrarySharer.key(account: app.accountScope, family: $0) } }

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: FeatureNames.photoRecap, onBack: { dismiss() })
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s5) {
                        if let shared { if shared == .off { start } else { sharing } }
                        FamilyLibraryGallery(familyName: familyName)
                    }
                    .padding(.horizontal, AppLayout.pageInset).padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s8)
                    .frame(maxWidth: 680).frame(maxWidth: .infinity)
                }.scrollIndicators(.hidden)
            }.padding(.top, AppSpace.s2)
        }
        .presentationDragIndicator(.visible)
        .chosenPhotosPicker($picking, matching: .all(of: [.images, .not(.screenshots)])) { picked in Task { await chose(picked) } }
        .confirmationDialog("Stop sharing your photos?", isPresented: $confirmStop, titleVisibility: .visible) {
            Button("Stop sharing", role: .destructive) { Task { busy = true; await app.family.setPhotoSharing(.off, using: app); busy = false } }
        } message: {
            Text("The copies of your photos are deleted from \(familyName). The photos stay on this iPhone.")
        }
        .confirmationDialog("Share photos automatically?", isPresented: Binding(get: { confirmRange != nil }, set: { if !$0 { confirmRange = nil } }), titleVisibility: .visible,
                            presenting: confirmRange) { range in
            Button(FamilyPhotoText.automaticAction(range)) { Task { await share(range) } }
        } message: { range in
            Text(FamilyPhotoText.automaticWarning(range, familyName))
        }
        .accessibilityIdentifier("family.photos.page")
    }

    /// Off: the same card as starting Photo Recap.
    private var start: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text("Share your photos with \(familyName)").font(AppFont.h2).fixedSize(horizontal: false, vertical: true)
            Text("Everyone in \(familyName) can see the photos you share, and ask the group's agent about them: where a trip went, what the kids did this week.")
                .font(AppFont.body).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            Text("Which photos").font(AppFont.rowTitle)
            picker(selection: choice) { choice = $0 }
            upload(chosen: choice == .chosen)
            Text(choice == .chosen ? "Next, iOS asks which photos Impo may read: allow all of them, or at least the ones you pick. Then you pick the photos."
                 : "Next, iOS asks which photos Impo may read: the ones you select, or all of them.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            Button(busy ? "Starting…" : choice == .chosen ? "Choose photos" : "Share photos") {
                Task { if choice == .chosen { await openPicker() } else { await share(choice) } }
            }
            .buttonStyle(PrimaryButtonStyle()).disabled(busy).accessibilityIdentifier("family.photos.share")
            access
            failure
        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
    }

    /// On: progress, which photos, what is uploaded, and stopping.
    private var sharing: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            Text("Shared with \(familyName)").font(AppFont.h2).fixedSize(horizontal: false, vertical: true)
            if let line = FamilyPhotoText.statusLine(app.family.library, chosen: current == .chosen) {
                Text(line).font(AppFont.body).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                    .accessibilityIdentifier("family.photos.status")
            }
            access
            unreadable
            Text("Which photos").font(AppFont.rowTitle)
            picker(selection: MyPhotosRange(rawValue: current.rawValue) ?? .chosen, onSelect: select)
                .disabled(busy)
            upload(chosen: current == .chosen)
            failure
            Button("Stop sharing", role: .destructive) { confirmStop = true }
                .buttonStyle(TextButtonStyle(fills: false)).fixedSize().disabled(busy).accessibilityIdentifier("family.photos.stop")
        }
        .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading).paperSurface(cornerRadius: AppRadii.lg)
    }

    private func picker(selection: MyPhotosRange, onSelect: @escaping (MyPhotosRange) -> Void) -> some View {
        PhotoChoicePicker(selection: selection, onSelect: onSelect,
                          chosenDetail: "Only the photos you pick. Nothing else is shared, and new photos aren't added.",
                          automaticTitle: "Or share automatically", detail: FamilyPhotoText.rangeDetail,
                          chosenLine: current == .chosen ? FamilyPhotoText.chosenLine(app.family.library.status) : nil,
                          onChange: current == .chosen ? { Task { await openPicker() } } : nil,
                          identifier: "family.photos.range")
    }

    /// What leaves the iPhone and who sees it, stated before anything is uploaded.
    private func upload(chosen: Bool) -> some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            ImpoIcon("share", size: 18).foregroundStyle(InstantStyle.forest).padding(.top, 2).accessibilityHidden(true)
            Text(FamilyPhotoText.upload(familyName, chosen: chosen))
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
        }
        .padding(AppSpace.s3).frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: AppRadii.md).fill(InstantStyle.secondary))
        .accessibilityElement(children: .combine).accessibilityIdentifier("family.photos.upload")
    }

    @ViewBuilder private var access: some View {
        if denied || (current != .off && app.family.library.status == .needsAccess) {
            HStack(spacing: AppSpace.s2) {
                Text("Impo can't see your photos.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                // Not asked yet (sharing was turned on on another device): ask here; refused: only Settings can change it.
                Button(PHPhotoLibrary.authorizationStatus(for: .readWrite) == .notDetermined ? "Allow" : "Settings") { Task { await allow() } }
                    .buttonStyle(TextButtonStyle(fills: false)).fixedSize()
                    .accessibilityIdentifier("family.photos.access")
            }
        }
    }

    /// Chosen photos outside a limited access: they wait until the person lets Impo read them.
    @ViewBuilder private var unreadable: some View {
        let count = app.family.library.unreadable
        if current == .chosen, count > 0 {
            HStack(spacing: AppSpace.s2) {
                Text(count == 1 ? "Impo can't read 1 photo you chose yet." : "Impo can't read \(count) photos you chose yet.")
                    .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                Spacer()
                Button("Allow") { RecentPhotos().chooseMore { app.family.library.sync() } }
                    .buttonStyle(TextButtonStyle(fills: false)).fixedSize().accessibilityIdentifier("family.photos.unreadable")
            }
        }
    }

    @ViewBuilder private var failure: some View {
        if failed {
            Text("Couldn't change your photos. Check the connection and try again.")
                .font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
                .accessibilityIdentifier("family.photos.failed")
        }
    }

    /// The choice while sharing: chosen photos open the picker first; a range after chosen photos asks first.
    private func select(_ range: MyPhotosRange) {
        guard range.rawValue != current.rawValue else { return }
        if range == .chosen { Task { await openPicker() } }
        else if current == .chosen { confirmRange = range }
        else { Task { await share(range) } }
    }

    /// Photos access first (the picker shows every photo, but Impo reads the picked ones through Photos), then the
    /// picker with this iPhone's shared and waiting photos selected.
    private func openPicker() async {
        guard await allowed(), let familyID, let key, let client = app.accountClient() else { return }
        busy = true
        defer { busy = false }
        do {
            let preselected = current == .off ? ChosenQueue.read(key) : try await FamilyLibrarySharer.picked(client: client, familyID: familyID, key: key)
            failed = false
            picking = ChosenPhotosRequest(preselected: preselected)
        } catch { failed = true }
    }

    /// The picker's Done. Off: the picked photos are queued, then chosen photos turn on and the sharer uploads them.
    /// On: chosen photos (switching from a range keeps what stays picked), the new ones queued and the others removed.
    private func chose(_ picked: [String]) async {
        guard let familyID, let key, let client = app.accountClient() else { return }
        busy = true
        defer { busy = false }
        if current == .off {
            guard !picked.isEmpty else { return }
            ChosenQueue.write(picked, key)
            failed = !(await app.family.setPhotoSharing(.chosen, using: app))
            if failed { ChosenQueue.write([], key) }
            return
        }
        if current != .chosen { guard await app.family.setPhotoSharing(.chosen, using: app) else { failed = true; return } }
        do { try await app.family.library.choose(picked, client: client, familyID: familyID, key: key); failed = false }
        catch { failed = true }
    }

    private func share(_ range: MyPhotosRange) async {
        busy = true
        defer { busy = false }
        guard await allowed() else { return }
        failed = !(await app.family.setPhotoSharing(FamilyPhotoSharing(rawValue: range.rawValue) ?? .recent, using: app))
    }

    /// Asks for Photos access when it was never asked; false when Impo may read no photos.
    private func allowed() async -> Bool {
        var status = PHPhotoLibrary.authorizationStatus(for: .readWrite)
        if status == .notDetermined { status = await PHPhotoLibrary.requestAuthorization(for: .readWrite) }
        denied = !(status == .authorized || status == .limited)
        return !denied
    }

    private func allow() async {
        guard PHPhotoLibrary.authorizationStatus(for: .readWrite) == .notDetermined else {
            if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) }
            return
        }
        let status = await PHPhotoLibrary.requestAuthorization(for: .readWrite)
        denied = !(status == .authorized || status == .limited)
        if !denied { app.family.library.sync() }
    }
}

/// A Family photo's thumbnail, read with the viewer's own access (`GET /files/upload_<id>` in the Family) and kept in
/// memory while the app runs.
struct FamilyThumbnail: View {
    @Environment(AppModel.self) private var app
    let image: FamilyImage
    @State private var loaded: UIImage?
    @State private var failed = false

    private static let cache = NSCache<NSString, UIImage>()

    var body: some View {
        ZStack {
            InstantStyle.secondary
            if let loaded {
                Image(uiImage: loaded).resizable().scaledToFill()
            } else if failed {
                ImpoIcon("photo", size: 20).foregroundStyle(InstantStyle.muted)
            }
        }
        .clipped()
        .task(id: image.fileId) { await load() }
    }

    private func load() async {
        if let cached = Self.cache.object(forKey: image.fileId as NSString) { loaded = cached; return }
        // The open Family's file, read in that Family (`Impo-Owner`), whichever Family was read last.
        guard let client = app.familyClient() else { failed = true; return }
        do {
            let data = try await client.familyFile(image.fileId)
            guard let picture = UIImage(data: data) else { failed = true; return }
            Self.cache.setObject(picture, forKey: image.fileId as NSString)
            loaded = picture
        } catch is CancellationError {
        } catch { failed = true }
    }
}

/// A Family photo link in a reply drawn as the photos (contracts/reply-parts.md, Family photo links): a row of
/// thumbnails under the link's label; tapping one opens them large with a map of where they were taken.
struct FamilyPhotosCard: View {
    @Environment(AppModel.self) private var app
    let label: String
    let link: FamilyPhotosLink
    @State private var state = LoadState.loading
    @State private var opened: String?

    enum LoadState: Equatable { case loading, loaded([FamilyLibraryPhoto]), failed }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text(label).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
            content
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: link) { await load() }
        .sheet(item: Binding(get: { opened.map(OpenedPhoto.init) }, set: { opened = $0?.id })) { item in
            if case .loaded(let photos) = state { FamilyPhotosSheet(label: label, photos: photos, selected: item.id).swipeToDismiss() }
        }
        .accessibilityElement(children: .contain).accessibilityIdentifier("reply.photos")
    }

    private struct OpenedPhoto: Identifiable { let id: String }

    @ViewBuilder private var content: some View {
        switch state {
        case .loading:
            RoundedRectangle(cornerRadius: AppRadii.md).fill(InstantStyle.secondary).frame(height: 96).overlay { ProgressView() }
        case .failed:
            note("Couldn't load these photos.")
        case .loaded(let photos):
            if photos.isEmpty { note("These photos are no longer shared.") }
            else {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: AppSpace.s2) {
                        ForEach(photos) { photo in
                            Button { opened = photo.id } label: {
                                FamilyThumbnail(image: photo.thumbnail).frame(width: 96, height: 96)
                                    .clipShape(RoundedRectangle(cornerRadius: AppRadii.sm))
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(FamilyPhotoText.caption(photo))
                            .accessibilityIdentifier("reply.photos.photo")
                        }
                    }
                }
                Text(FamilyPhotoText.summary(photos)).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func note(_ text: String) -> some View {
        Text(text).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
    }

    private func load() async {
        guard let api = app.familyClient() else { state = .failed; return }
        do {
            let found = try await api.familyLibrary(ids: link.ids)
            // In the order the answer named them.
            let byID = Dictionary(found.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
            state = .loaded(link.ids.compactMap { byID[$0] })
        }
        catch is CancellationError {}
        catch { state = .failed }
    }
}

enum FamilyPhotoText {
    /// What the sheet states before anything is uploaded (contracts/family-everyday.md, Shared photos).
    static func upload(_ family: String, chosen: Bool) -> String {
        chosen
        ? "Impo uploads a small copy of each photo you pick (up to 640 pixels), with when and where it was taken. The copies are stored on Impo's servers, and everyone in \(family) and the group's agent can see them. The original photos stay on this iPhone. The photos you pick upload right away. Remove a photo or stop sharing at any time, and its copy is deleted."
        : "Impo uploads a small copy of each photo (up to 640 pixels), with when and where it was taken. The copies are stored on Impo's servers, and everyone in \(family) and the group's agent can see them. The original photos stay on this iPhone. Photos upload over Wi-Fi while Impo is open. Stop sharing at any time, and the copies are deleted."
    }

    /// "12 photos shared" while chosen photos are shared; nil until the first pass knows.
    @MainActor static func chosenLine(_ status: FamilyLibrarySharer.Status) -> String? {
        if case .shared(let count) = status { return count == 1 ? "1 photo shared" : "\(count) photos shared" }
        return nil
    }

    static func automaticAction(_ range: MyPhotosRange) -> String {
        switch range {
        case .year: return "Share the last year"
        case .all: return "Share all photos"
        default: return "Share the last 3 months"
        }
    }

    /// What a range does after chosen photos: many more photos, and every new one.
    static func automaticWarning(_ range: MyPhotosRange, _ family: String) -> String {
        let back = range == .year ? "from the last year" : range == .all ? "of every photo Impo may read" : "from the last 3 months"
        let older = range == .all ? "" : " Chosen photos taken before that are removed."
        return "Impo shares a small copy \(back) with \(family), then every new photo you take.\(older)"
    }

    static func rangeDetail(_ range: MyPhotosRange) -> String {
        switch range {
        case .chosen: return "Only the photos you pick."
        case .recent: return "Photos from the last 3 months, then every new photo."
        case .year: return "Photos from the last year, then every new photo. A larger upload."
        case .all: return "Every photo Impo may read, then every new photo. A large library takes a long time to upload."
        }
    }

    /// The Settings row: "Not shared", or how far back and how far the upload is.
    static func rowDetail(_ range: FamilyPhotoSharing, _ status: FamilyLibrarySharer.Status) -> String {
        let back: String
        switch range {
        case .off: return "Not shared"
        case .chosen: back = "Chosen photos"
        case .recent: back = "Last 3 months"
        case .year: back = "Last year"
        case .all: back = "All photos"
        }
        switch status {
        case .shared(let count): return "\(back) · \(count == 1 ? "1 photo" : "\(count) photos") shared"
        case .working: return "\(back) · sharing…"
        default: return back
        }
    }

    @MainActor static func statusLine(_ library: FamilyLibrarySharer, chosen: Bool) -> String? {
        let limited = library.limited && !chosen ? " Only the photos you let Impo see are shared." : ""
        switch library.status {
        case .idle, .needsAccess: return nil
        case .working(let done, let total): return "Sharing photos… \(done) of \(total)" + limited
        case .waitingForWiFi: return "Waiting for Wi-Fi to share your photos."
        // Chosen photos say their count beside the choice.
        case .shared(let count): return chosen ? nil : (count == 1 ? "1 photo shared." : "\(count) photos shared.") + limited
        case .failed: return "Couldn't share some photos. Impo tries again next time you open it."
        }
    }

    static func name(_ person: FamilyPerson, start: Bool) -> String { person.isSelf ? (start ? "You" : "you") : person.name }

    /// "Mia · Nov 17, 3:05 PM · Olympic Park, Chaoyang"
    static func caption(_ photo: FamilyLibraryPhoto) -> String {
        var parts = [name(photo.person, start: true)]
        if let date = photo.date { parts.append(date.formatted(date: .abbreviated, time: .shortened)) }
        if let place = photo.place { parts.append(place) }
        return parts.joined(separator: " · ")
    }

    /// "Shared by Mia · Nov 15 – Nov 17": who shared them and when they were taken.
    static func summary(_ photos: [FamilyLibraryPhoto]) -> String {
        var names: [String] = []
        for photo in photos where !names.contains(name(photo.person, start: false)) { names.append(name(photo.person, start: false)) }
        var parts = ["Shared by " + names.formatted(.list(type: .and))]
        let dates = photos.compactMap(\.date).sorted()
        if let first = dates.first, let last = dates.last {
            let day = Date.FormatStyle(date: .abbreviated, time: .omitted)
            parts.append(Calendar.current.isDate(first, inSameDayAs: last) ? first.formatted(day) : "\(first.formatted(day)) – \(last.formatted(day))")
        }
        return parts.joined(separator: " · ")
    }
}

/// What everyone in the Family shares, newest first: a map of where the photos were taken and a grid, for everyone or
/// one member. Tapping a photo opens the photos large.
struct FamilyLibraryGallery: View {
    @Environment(AppModel.self) private var app
    let familyName: String
    @State private var state = LoadState.loading
    @State private var member: String?
    @State private var opened: String?

    enum LoadState: Equatable { case loading, loaded([FamilyLibraryPhoto], truncated: Bool), failed }
    /// Thumbnails on the map at most; the grid shows every photo read.
    static let mapLimit = 100

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            SectionEyebrow(text: "Shared in \(familyName)")
            switch state {
            case .loading:
                ProgressView().frame(maxWidth: .infinity, minHeight: 120)
            case .failed:
                note("Couldn't load the group's photos.")
            case .loaded(let all, let truncated):
                if all.isEmpty { note("No one in \(familyName) shares photos yet.") }
                else {
                    people(all)
                    let photos = shown(all)
                    if photos.contains(where: \.located) {
                        FamilyPhotosMap(photos: Array(photos.filter(\.located).prefix(Self.mapLimit))) { opened = $0 }
                            .frame(height: 280).clipShape(RoundedRectangle(cornerRadius: AppRadii.md))
                            .accessibilityIdentifier("family.photos.map")
                    }
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 92), spacing: 4)], spacing: 4) {
                        ForEach(photos) { photo in
                            Button { opened = photo.id } label: {
                                Color.clear.aspectRatio(1, contentMode: .fit)
                                    .overlay { FamilyThumbnail(image: photo.thumbnail) }
                                    .clipShape(RoundedRectangle(cornerRadius: 6))
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel(FamilyPhotoText.caption(photo))
                            .accessibilityIdentifier("family.photos.photo")
                        }
                    }
                    if truncated { note("The newest 500 photos.") }
                }
            }
        }
        .task { await load() }
        .syncs([SyncResource.familyLibrary]) { await load() }
        .sheet(item: Binding(get: { opened.map(Opened.init) }, set: { opened = $0?.id })) { item in
            if case .loaded(let all, _) = state {
                FamilyPhotosSheet(label: "Shared in \(familyName)", photos: shown(all), selected: item.id).swipeToDismiss()
            }
        }
    }

    private struct Opened: Identifiable { let id: String }

    private func shown(_ all: [FamilyLibraryPhoto]) -> [FamilyLibraryPhoto] {
        guard let member else { return all }
        return all.filter { $0.person.userId == member }
    }

    /// Everyone, or one member who shares.
    @ViewBuilder private func people(_ all: [FamilyLibraryPhoto]) -> some View {
        let people = all.reduce(into: [FamilyPerson]()) { list, photo in if !list.contains(where: { $0.userId == photo.person.userId }) { list.append(photo.person) } }
        if people.count > 1 {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: AppSpace.s2) {
                    chip("Everyone", selected: member == nil) { member = nil }
                    ForEach(people, id: \.userId) { person in
                        chip(person.isSelf ? "You" : person.name, selected: member == person.userId) { member = person.userId }
                    }
                }
            }
        }
    }

    private func chip(_ title: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Text(title).font(AppFont.bodySmall).foregroundStyle(selected ? Color.white : InstantStyle.ink)
                .padding(.horizontal, AppSpace.s3).frame(minHeight: 36)
                .background(Capsule().fill(selected ? InstantStyle.forest : InstantStyle.secondary))
        }
        .buttonStyle(.plain).accessibilityAddTraits(selected ? .isSelected : [])
        .accessibilityIdentifier("family.photos.person")
    }

    private func note(_ text: String) -> some View {
        Text(text).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
    }

    private func load() async {
        guard let api = app.familyClient() else { state = .failed; return }
        do {
            let read = try await api.familyLibrary()
            state = .loaded(read.photos, truncated: read.truncated)
            if let member, !read.photos.contains(where: { $0.person.userId == member }) { self.member = nil }
        }
        catch is CancellationError {}
        catch { if case .loading = state { state = .failed } }
    }
}

/// The photos large: a map of where they were taken (when any has a place) and each photo with who, when and where.
/// Tapping a pin scrolls to its photo.
struct FamilyPhotosSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Environment(AppModel.self) private var app
    let label: String
    let photos: [FamilyLibraryPhoto]
    let selected: String
    /// The person's own photos they removed here; they leave the list at once.
    @State private var removed: Set<String> = []
    @State private var removing: String?
    @State private var removeFailed: String?

    private var shown: [FamilyLibraryPhoto] { photos.filter { !removed.contains($0.id) } }
    /// Remove is offered on the person's own photos while they share chosen photos: a range would share it again.
    private var canRemove: Bool { app.family.family?.photoSharing == .chosen }

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: FeatureNames.photoRecap, onBack: { dismiss() }) { EmptyView() }
                ScrollViewReader { reader in
                    // The map stays in view; tapping a photo on it scrolls the list to that photo.
                    if shown.contains(where: \.located) {
                        FamilyPhotosMap(photos: Array(shown.filter(\.located).prefix(FamilyLibraryGallery.mapLimit))) { id in withAnimation { reader.scrollTo(id, anchor: .top) } }
                            .frame(height: 260)
                    }
                    ScrollView {
                        LazyVStack(alignment: .leading, spacing: AppSpace.s4) {
                            Text(label).font(AppFont.h3).fixedSize(horizontal: false, vertical: true)
                            ForEach(shown) { photo in
                                VStack(alignment: .leading, spacing: AppSpace.s1) {
                                    FamilyThumbnail(image: photo.thumbnail)
                                        .aspectRatio(CGFloat(photo.thumbnail.width) / CGFloat(max(1, photo.thumbnail.height)), contentMode: .fit)
                                        .frame(maxWidth: .infinity)
                                        .clipShape(RoundedRectangle(cornerRadius: AppRadii.md))
                                    HStack(alignment: .firstTextBaseline, spacing: AppSpace.s2) {
                                        Text(FamilyPhotoText.caption(photo)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                            .fixedSize(horizontal: false, vertical: true)
                                        Spacer(minLength: 0)
                                        if photo.person.isSelf, canRemove {
                                            Button(removing == photo.id ? "Removing…" : "Remove") { Task { await remove(photo) } }
                                                .buttonStyle(TextButtonStyle(fills: false)).fixedSize().disabled(removing != nil)
                                                .accessibilityLabel("Remove from the group").accessibilityIdentifier("family.photos.remove")
                                        }
                                    }
                                    if removeFailed == photo.id {
                                        Text("Couldn't remove this photo. Try again.").font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                    }
                                }
                                .id(photo.id)
                            }
                        }
                        .padding(AppLayout.pageInset)
                    }
                    .onAppear { reader.scrollTo(selected, anchor: .top) }
                }
            }
        }
        .accessibilityIdentifier("reply.photos.sheet")
    }

    /// Deletes the copy from the Family (`DELETE /family/library/{id}`); the photo stays on the iPhone.
    private func remove(_ photo: FamilyLibraryPhoto) async {
        guard let api = app.familyClient() else { return }
        removing = photo.id; removeFailed = nil
        defer { removing = nil }
        // The sharer reads its library again, so the card's count follows.
        do { try await api.removeFamilyLibraryPhoto(photo.id); removed.insert(photo.id); app.family.library.sync() }
        catch { removeFailed = photo.id }
    }
}

/// Where photos were taken: each located photo as its thumbnail on the map. Points are stored in WGS-84 and shifted
/// for drawing in mainland China (FamilyGeo.display).
struct FamilyPhotosMap: View {
    let photos: [FamilyLibraryPhoto]
    var onSelect: (String) -> Void = { _ in }

    var body: some View {
        let located = photos.compactMap { photo -> (FamilyLibraryPhoto, CLLocationCoordinate2D)? in
            guard let latitude = photo.latitude, let longitude = photo.longitude else { return nil }
            let shown = FamilyGeo.display(latitude, longitude)
            return (photo, CLLocationCoordinate2D(latitude: shown.latitude, longitude: shown.longitude))
        }
        // Each photo stands above its point, so the view leaves room above the northernmost one.
        let fit = FamilyTrailMap.fit(located.map(\.1), least: 1500)
        let room = MKMapRect(x: fit.minX - fit.width * 0.1, y: fit.minY - fit.height * 0.4, width: fit.width * 1.2, height: fit.height * 1.45)
        Map(initialPosition: .rect(room)) {
            ForEach(located, id: \.0.id) { photo, coordinate in
                Annotation(photo.place ?? FamilyPhotoText.name(photo.person, start: true), coordinate: coordinate, anchor: .bottom) {
                    Button { onSelect(photo.id) } label: {
                        FamilyThumbnail(image: photo.thumbnail).frame(width: 44, height: 44)
                            .clipShape(RoundedRectangle(cornerRadius: 8))
                            .overlay(RoundedRectangle(cornerRadius: 8).stroke(.white, lineWidth: 2))
                            .shadow(color: .black.opacity(0.25), radius: 2, y: 1)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(FamilyPhotoText.caption(photo))
                }
            }
        }
        .mapStyle(.standard(pointsOfInterest: .excludingAll))
    }
}
