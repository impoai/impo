import SwiftUI
import MapKit
@preconcurrency import CoreLocation
import InstantClient

/// The Family's latest points (`GET /family/locations`, contracts/family-everyday.md, Map). A read that fails keeps
/// what it had; an answer for an account that is no longer signed in is dropped.
@MainActor @Observable
final class FamilyMapModel {
    private(set) var members: [FamilyMemberLocation] = []
    private(set) var loaded = false
    private(set) var error: String?
    @ObservationIgnored private(set) var scope: String?

    func refresh(using app: AppModel) async {
        guard let scope = app.listeningScope, let api = app.familyClient() else { return }
        if scope != self.scope { self.scope = scope; members = []; loaded = false; error = nil }
        do {
            let members = try await api.familyLocations()
            guard app.listeningScope == scope else { return }
            self.members = members; loaded = true; error = nil
        } catch is CancellationError {
        } catch {
            guard app.listeningScope == scope else { return }
            self.error = FamilyText.message(for: error); loaded = true
        }
    }

    /// The hand-check fixture's members.
    func show(_ members: [FamilyMemberLocation]) { self.members = members; loaded = true }
}

/// Each sharing member's last 24 hours of points (`GET /family/locations/trail`): how long they have been where they
/// are (FamilyStays), today's places and the selected member's route. A member's trail is read again only when their
/// latest point changed; a read that fails keeps what it had.
@MainActor @Observable
final class FamilyStaysModel {
    private(set) var trails: [String: FamilyTrail] = [:]
    @ObservationIgnored private var readFor: [String: String] = [:]
    @ObservationIgnored private var scope: String?
    static let window: TimeInterval = 24 * 3600

    func refresh(_ members: [FamilyMemberLocation], using app: AppModel) async {
        guard let scope = app.listeningScope, let api = app.familyClient() else { return }
        if scope != self.scope { self.scope = scope; trails = [:]; readFor = [:] }
        for member in members {
            guard member.sharing, let latest = member.location else { trails[member.id] = nil; readFor[member.id] = nil; continue }
            guard readFor[member.id] != latest.at else { continue }
            // A phone may stamp its points up to 5 minutes ahead of this one's clock.
            let now = Date(), to = now.addingTimeInterval(300)
            do {
                var trail = try await api.familyTrail(member: member.id, from: now.addingTimeInterval(-Self.window), to: to)
                // The server returns the oldest 1,000 points of a range: a busy day reads a shorter one.
                if trail.truncated { trail = try await api.familyTrail(member: member.id, from: now.addingTimeInterval(-6 * 3600), to: to) }
                guard app.listeningScope == scope else { return }
                trails[member.id] = trail; readFor[member.id] = latest.at
            } catch is CancellationError { return }
            catch { continue }
        }
    }

    /// The hand-check fixture's trails.
    func show(_ trails: [String: FamilyTrail]) { self.trails = trails }

    func since(_ member: FamilyMemberLocation) -> Date? {
        guard let latest = member.location else { return nil }
        return FamilyDayPlaces.since(trails[member.id], latest: latest)
    }
}

/// The newest photos the Family shares, for the Location tab's Photos card.
@MainActor @Observable
final class FamilyMapPhotos {
    private(set) var photos: [FamilyLibraryPhoto] = []
    private(set) var loaded = false
    @ObservationIgnored private var scope: String?
    static let shown = 6

    func refresh(using app: AppModel) async {
        guard let scope = app.listeningScope, let api = app.familyClient() else { return }
        if scope != self.scope { self.scope = scope; photos = []; loaded = false }
        do {
            let read = try await api.familyLibrary()
            guard app.listeningScope == scope else { return }
            photos = Array(read.photos.prefix(Self.shown)); loaded = true
        } catch is CancellationError {
        } catch { guard app.listeningScope == scope else { return }; loaded = true }
    }
}

/// Place names for points, read on the phone one at a time; a point within 50 m of one already named reuses its name.
@MainActor @Observable
final class FamilyPlaceNames {
    private(set) var names: [String: String] = [:]
    @ObservationIgnored private var named: [(location: FamilyLocation, name: String)] = []
    @ObservationIgnored private var waiting: [FamilyLocation] = []
    @ObservationIgnored private var running = false
    @ObservationIgnored private let geocoder = CLGeocoder()

    static func key(_ location: FamilyLocation) -> String { "\(location.latitude),\(location.longitude)" }

    func want(_ locations: [FamilyLocation]) {
        for location in locations where names[Self.key(location)] == nil {
            if let near = named.first(where: { FamilyGeo.distance($0.location.latitude, $0.location.longitude, location.latitude, location.longitude) < 50 }) {
                names[Self.key(location)] = near.name
            } else if !waiting.contains(location) { waiting.append(location) }
        }
        guard !running else { return }
        running = true
        Task {
            while let location = waiting.first {
                waiting.removeFirst()
                let place = try? await geocoder.reverseGeocodeLocation(CLLocation(latitude: location.latitude, longitude: location.longitude)).first
                if let place, let name = Self.name(place) { names[Self.key(location)] = name; named.append((location, name)) }
            }
            running = false
        }
    }

    /// "National Stadium, Chaoyang" or "Anding Road, Chaoyang": the named area or the street, then the district or
    /// city. A full address (the placemark's name) only when neither is known.
    static func name(_ place: CLPlacemark) -> String? {
        var parts: [String] = []
        for part in [place.areasOfInterest?.first ?? place.thoroughfare ?? place.name, place.subLocality ?? place.locality] {
            if let part, !part.isEmpty, !parts.contains(part) { parts.append(part) }
        }
        return parts.isEmpty ? nil : parts.joined(separator: ", ")
    }
}

struct FamilyShareLocationToggle: View {
    @Environment(AppModel.self) private var app
    let group: Family
    var offer = false
    private var workAccess: GroupWorkAccess { app.groupWorkAccess(for: group.id) }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            if offer {
                Text("Share your location with \(group.name)?").font(AppFont.rowTitle).accessibilityAddTraits(.isHeader)
                description(sharing: true)
                Button("Share my location") { changeSharing(true) }.buttonStyle(PrimaryButtonStyle())
                    .disabled(app.family.busy != nil || !workAccess.allowsWork)
            } else {
                Toggle("Share my location", isOn: Binding(get: { group.sharesLocation }, set: { changeSharing($0) }))
                    .disabled(app.family.busy != nil || (!group.sharesLocation && !workAccess.allowsWork))
                    .frame(minHeight: 44)
                    .accessibilityIdentifier("family.shareLocation")
                description(sharing: group.sharesLocation)
            }
            if !workAccess.allowsWork { GroupWorkNotice(access: workAccess) }
            if app.family.busy == "sharing" { ProgressView("Updating location sharing…") }
            if let error = app.family.locationError { errorView(error) }
        }
    }

    private func description(sharing: Bool) -> some View {
        Text(FamilyText.locationSharingDetail(sharing: sharing))
            .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
    }

    @ViewBuilder private func errorView(_ error: FamilyModel.LocationError) -> some View {
        switch error {
        case .permission:
            StatusLine(text: String(localized: "Allow location for Impo in Settings → Location, then turn on Share my location."), tone: .attention)
            if let url = URL(string: UIApplication.openSettingsURLString) {
                Link("Open Settings", destination: url).buttonStyle(TextButtonStyle())
            }
        case .save(let text):
            StatusLine(text: text, tone: .attention)
        }
    }

    private func changeSharing(_ sharing: Bool) {
        Task { await app.family.setLocationSharing(sharing, in: group.id, using: app) }
    }
}

/// What this iPhone lets the Family see: its location permission and whether it is precise. Read again whenever the
/// app comes back, since the person changes it in Settings.
@MainActor @Observable
final class FamilyMapAccess: NSObject, @preconcurrency CLLocationManagerDelegate {
    enum State { case precise, approximate, off, notAsked }
    private(set) var state = State.notAsked
    var canLocate: Bool { state == .precise || state == .approximate }
    @ObservationIgnored private let manager = CLLocationManager()
    override init() { super.init(); manager.delegate = self; read() }
    func read() {
        switch manager.authorizationStatus {
        case .authorizedWhenInUse, .authorizedAlways: state = manager.accuracyAuthorization == .fullAccuracy ? .precise : .approximate
        case .denied, .restricted: state = .off
        default: state = .notAsked
        }
    }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) { read() }
}

/// What the Location tab opens elsewhere in the app. MainView fills it; the hand-check fixture leaves it empty.
struct FamilyMapActions {
    /// The Family page in Settings: members, invites, leaving.
    var openFamily: () -> Void = {}
    /// Main Chat with this question in the composer, not sent.
    var ask: (String) -> Void = { _ in }
    var openPhotos: () -> Void = {}
    var openGadgets: () -> Void = {}
    var openGadget: (String) -> Void = { _ in }
}

/// The hand check's Family: members with points and their trails, without a server (`--family-map-fixture`).
struct FamilyMapFixture {
    var name: String
    var members: [FamilyMemberLocation]
    var trails: [String: FamilyTrail] = [:]
    var sheet = FamilySheetDetent.peek
}

/// How far the Location tab's sheet is pulled up: a peek with the Family's name and the first card, half the screen,
/// or nearly all of it (only then does its list scroll).
enum FamilySheetDetent: CaseIterable { case peek, half, full }

/// The sheet's sections, in order, and the chip that scrolls to each.
enum FamilyMapSection: String, CaseIterable, Identifiable, Hashable {
    case people, gadgets, places, photos
    var id: String { rawValue }
    var icon: String {
        switch self { case .people: "users"; case .gadgets: "waypoints"; case .places: "map-pin"; case .photos: "image" }
    }
    var chip: String {
        switch self {
        case .people: String(localized: "group.map.people", defaultValue: "People")
        case .gadgets: String(localized: "Gadgets")
        case .places: String(localized: "Places")
        case .photos: FeatureNames.photoRecap
        }
    }
}

/// The map's look, chosen in the Map type sheet and kept on this device.
enum FamilyMapKind: String, CaseIterable, Identifiable {
    case standard, satellite, hybrid
    var id: String { rawValue }
    var title: String {
        switch self { case .standard: String(localized: "Map"); case .satellite: String(localized: "Satellite"); case .hybrid: String(localized: "Hybrid") }
    }
    func style(pointsOfInterest: Bool, traffic: Bool) -> MapStyle {
        let places: PointOfInterestCategories = pointsOfInterest ? .all : .excludingAll
        switch self {
        case .standard: return .standard(pointsOfInterest: places, showsTraffic: traffic)
        case .satellite: return .imagery
        case .hybrid: return .hybrid(pointsOfInterest: places, showsTraffic: traffic)
        }
    }
}

/// The Family's Home tab (contracts/family-everyday.md, Map, In the iOS app): the map fills the page, with each
/// member's pin, and a sheet over it holds the Family. Its chips scroll to People (each member's place and since when),
/// Gadgets, today's places and the newest shared photos. Tapping a member shows their day and draws their route.
struct FamilyMapView: View {
    @Environment(AppModel.self) private var app
    @Environment(GadgetsModel.self) private var gadgets
    @Environment(\.openURL) private var openURL
    @Environment(\.scenePhase) private var scenePhase
    @State private var model = FamilyMapModel()
    @State private var access = FamilyMapAccess()
    @State private var places = FamilyPlaceNames()
    @State private var stays = FamilyStaysModel()
    @State private var photos = FamilyMapPhotos()
    @State private var openedPhoto: String?
    @State private var position: MapCameraPosition = .automatic
    @State private var region: MKCoordinateRegion?
    @State private var now = Date()
    @State private var detent = FamilySheetDetent.peek
    /// The finger's pull on the sheet, read only by `FamilySheetMover`: a moving finger redraws the sheet's place,
    /// never this page (the map and the sheet's rows).
    @State private var pull = FamilySheetPull()
    /// True while a finger is on the sheet; it resets also when the system cancels the drag, which skips onEnded.
    @GestureState private var touching = false
    @State private var headerHeight: CGFloat = 0
    @State private var controlsHeight: CGFloat = 0
    @State private var section: FamilyMapSection?
    @State private var scroll = ScrollPosition(idType: FamilyMapSection.self)
    @State private var tapped: FamilyMapSection?
    @State private var selected: String?
    @State private var showMapType = false
    @State private var editingLocation = false
    @State private var inviting: Family?
    @AppStorage("familyMap.kind") private var kind = FamilyMapKind.standard
    @AppStorage("familyMap.pointsOfInterest") private var pointsOfInterest = true
    @AppStorage("familyMap.traffic") private var traffic = false
    var actions = FamilyMapActions()
    var fixture: FamilyMapFixture?
    var embeddedInGroup = false

    private var located: [(member: FamilyMemberLocation, location: FamilyLocation)] {
        model.members.compactMap { member in member.location.map { (member, $0) } }
    }
    private var familyName: String { app.activeFamilyName ?? fixture?.name ?? FamilyText.family }
    private var selectedMember: FamilyMemberLocation? { selected.flatMap { id in model.members.first { $0.id == id } } }
    private var group: Family? { app.family.openFamily(app.activeOwnerID) }
    private var locationControl: FamilyLocationControl? {
        guard model.scope == app.listeningScope else { return nil }
        return model.members.first { $0.person.isSelf }?.locationControl
    }
    private var inviteGroup: Family? { app.activeOwnerID.flatMap(app.groupForInvite) }
    private var sheetSpring: Animation { .spring(response: 0.38, dampingFraction: 0.86) }

    var body: some View {
        GeometryReader { page in
            let top = embeddedInGroup ? 0 : Self.statusBar(page)
            let layout = FamilySheetLayout(height: page.size.height, header: headerHeight, top: top)
            ZStack(alignment: .top) {
                // The map keeps still while the sheet moves (it fits the space above the peek); what the person taps
                // to see on it lowers the sheet to the peek.
                map(top: top, cover: layout.visible(.peek) + controlsHeight)
                if !embeddedInGroup { topBar.padding(.top, top).opacity(detent == .full ? 0 : 1).allowsHitTesting(detent != .full) }
                sheetLayer(layout)
            }
            .clipped()
        }
        .background(InstantStyle.paper)
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .primaryPageTask(id: app.listeningScope) {
            if let fixture { model.show(fixture.members); stays.show(fixture.trails); detent = fixture.sheet } else { await model.refresh(using: app) }
            if !embeddedInGroup {
                gadgets.configure(scope: app.listeningScope)
                if fixture == nil, !gadgets.loaded { await gadgets.refresh(using: app) }
                if fixture == nil { await photos.refresh(using: app) }
            }
        }
        .syncs([SyncResource.familyLocations]) { if fixture == nil { await model.refresh(using: app) } }
        .syncs(embeddedInGroup ? [] : [SyncResource.familyLibrary]) { if fixture == nil { await photos.refresh(using: app) } }
        .onChange(of: group?.sharesLocation) { _, _ in
            if fixture == nil { Task { await model.refresh(using: app) } }
        }
        .task(id: model.members) { if fixture == nil { await stays.refresh(model.members, using: app) } }
        // "N min ago" and "Here for" move on while the tab is on screen; a hidden tab page does not redraw.
        .primaryPageTask(id: "clock") { now = Date(); while !Task.isCancelled { try? await Task.sleep(for: .seconds(30)); now = Date() } }
        // The phone that reported names most points; this iPhone names the rest (older points, or a failed lookup).
        .onChange(of: model.members, initial: true) { _, members in places.want(members.compactMap(\.location).filter { $0.place == nil }) }
        .onChange(of: scenePhase) { _, phase in if phase == .active { access.read(); now = Date() } }
        // Who is on the map changed: show them all, unless one is chosen. MapKit's own fit zooms to a street corner
        // around a single pin.
        .onChange(of: located.map(\.member.id), initial: true) { _, ids in
            if let selected, !ids.contains(selected) { self.selected = nil }
            guard !allMapPoints.isEmpty, selected == nil else { return }
            position = .rect(FamilyTrailMap.fit(allMapPoints, least: locatedGadgets.isEmpty ? 1500 : 100_000))
        }
        .onChange(of: locatedGadgets) { _, _ in if selected == nil { fitEveryone() } }
        .onChange(of: app.listeningScope) { editingLocation = false }
        .sheet(isPresented: $editingLocation) {
            if let control = locationControl, let api = app.familyClient(), let scope = app.listeningScope {
                FixedGroupLocationSheet(control: control, region: region) { point in
                    guard app.listeningScope == scope else { throw CancellationError() }
                    try await api.setFixedGroupLocation(point)
                    guard app.listeningScope == scope else { return }
                    await model.refresh(using: app)
                    if group?.sharesLocation == true {
                        position = .rect(FamilyTrailMap.fit([point.mapCoordinate], least: 1200))
                        withAnimation(sheetSpring) { detent = .peek }
                    }
                }
                .primaryPagePresentation()
            }
        }
        .sheet(isPresented: $showMapType) {
            FamilyMapTypeSheet(kind: $kind, pointsOfInterest: $pointsOfInterest, traffic: $traffic, region: region)
                .primaryPagePresentation()
        }
        .sheet(item: $inviting) { group in FamilyInviteSheet(group: group).primaryPagePresentation() }
    }


    /// The status bar's height when the page runs under it without a safe area of its own (a tab page in MainView,
    /// whose hosts have none); 0 when the page has one (the hand-check fixture).
    private static func statusBar(_ page: GeometryProxy) -> CGFloat {
        guard page.safeAreaInsets.top == 0, page.frame(in: .global).minY < 1 else { return 0 }
        return UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first?.safeAreaInsets.top ?? 0
    }

    /// A pin's face, tail and callout above the point it marks.
    private static let pinHeight: CGFloat = 64

    private static func gadgetCoordinate(_ location: GadgetLocation) -> CLLocationCoordinate2D {
        let shown = FamilyGeo.display(location.latitude, location.longitude)
        return CLLocationCoordinate2D(latitude: shown.latitude, longitude: shown.longitude)
    }
    private var locatedGadgets: [Gadget] { embeddedInGroup ? [] : gadgets.gadgets.filter { $0.location?.showsPin == true } }
    private var gadgetPoints: [CLLocationCoordinate2D] {
        locatedGadgets.compactMap { $0.location }.map { Self.gadgetCoordinate($0) }
    }
    private var allMapPoints: [CLLocationCoordinate2D] { located.map { Self.coordinate($0.location) } + gadgetPoints }

    private func map(top: CGFloat, cover: CGFloat) -> some View {
        Map(position: $position) {
            if access.canLocate { UserAnnotation() }
            ForEach(locatedGadgets) { gadget in
                if let location = gadget.location {
                    let point = Self.gadgetCoordinate(location)
                    MapCircle(center: point, radius: GadgetLocation.mapRadius).foregroundStyle(InstantStyle.muted.opacity(0.12))
                    Annotation(gadget.name, coordinate: point, anchor: .center) {
                        ImpoIcon("waypoints", size: 22).foregroundStyle(InstantStyle.muted)
                            .padding(10).background(InstantStyle.paper.opacity(0.9), in: Circle())
                            .overlay(Circle().strokeBorder(InstantStyle.muted.opacity(0.5), style: StrokeStyle(lineWidth: 1, dash: [3, 3])))
                            .accessibilityLabel("\(gadget.name), \(location.label ?? String(localized: "Approximate location"))")
                            .accessibilityIdentifier("familyMap.gadget.pin")
                    }
                }
            }
            if let member = selectedMember, let route = route(member), route.count > 1 {
                MapPolyline(coordinates: route)
                    .stroke(tone(member), style: StrokeStyle(lineWidth: 5, lineCap: .round, lineJoin: .round))
            }
            ForEach(located, id: \.member.id) { item in
                let point = Self.coordinate(item.location)
                if item.location.accuracy > 25 {
                    MapCircle(center: point, radius: item.location.accuracy).foregroundStyle(tone(item.member).opacity(0.14))
                }
                Annotation(item.member.person.isSelf ? String(localized: "You") : item.member.person.name, coordinate: point, anchor: .bottom) {
                    Button { select(item.member) } label: {
                        FamilyMemberPin(person: item.member.person, tone: tone(item.member), selected: selected == item.member.id,
                                        callout: callout(item.member))
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(item.member.person.isSelf ? String(localized: "You") : item.member.person.name)
                    .accessibilityIdentifier("familyMap.pin")
                }
                .annotationTitles(.hidden)
            }
        }
        .mapStyle(kind.style(pointsOfInterest: pointsOfInterest, traffic: traffic))
        .mapControls { MapCompass() }
        .onMapCameraChange(frequency: .onEnd) { region = $0.region }
        // Fits and the map's own marks stay clear of the bar above and the sheet below; a pin draws above its point,
        // so the top leaves room for one.
        .safeAreaPadding(.top, (embeddedInGroup ? 0 : AppLayout.headerHeight) + top + Self.pinHeight)
        .safeAreaPadding(.bottom, cover)
        .ignoresSafeArea(edges: .top)
        .overlay {
            if model.loaded && located.isEmpty && locatedGadgets.isEmpty && model.error == nil {
                Text("Members who share their location appear here.")
                    .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).multilineTextAlignment(.center)
                    .padding(AppSpace.s4).background(InstantStyle.paper.opacity(0.92), in: RoundedRectangle(cornerRadius: 14))
                    .padding(AppSpace.s5).padding(.bottom, cover).accessibilityIdentifier("familyMap.empty")
            }
        }
        .accessibilityIdentifier("familyMap.map")
    }

    /// The bar over the map: the sidebar, the Family (its page in Settings) and inviting someone.
    private var topBar: some View {
        HStack(spacing: AppSpace.s2) {
            Color.clear.frame(width: 44, height: 44).accessibilityHidden(true)
            Spacer(minLength: 0)
            Button(action: actions.openFamily) {
                HStack(spacing: AppSpace.s2) {
                    FacePile(names: model.members.map(\.person.name), images: model.members.map(\.person.imageUrl),
                             ownIndex: model.members.firstIndex { $0.person.isSelf }, size: 26, limit: 3)
                    Text(familyName).font(AppFont.navigationTitle).foregroundStyle(InstantStyle.ink).lineLimit(1).minimumScaleFactor(0.9).truncationMode(.tail)
                }
                .padding(.leading, model.members.isEmpty ? AppSpace.s4 : 9).padding(.trailing, AppSpace.s4)
                .frame(minHeight: 44)
            }
            .buttonStyle(PressStyle())
            .instantGlass(cornerRadius: 22)
            .accessibilityLabel("\(familyName), Group settings").accessibilityIdentifier("familyMap.family")
            Spacer(minLength: 0)
            if let inviteGroup {
                CircleButton(symbol: "user-plus", label: String(localized: "Invite people")) { inviting = inviteGroup }
                    .accessibilityIdentifier("familyMap.invite")
            } else { Color.clear.frame(width: 44, height: 44) }
        }
        .padding(.horizontal, AppSpace.s4 + 2).padding(.top, AppSpace.s2)
    }

    /// Over the map, just above the sheet: ask Impo, the map type and this phone's place.
    private var floatingControls: some View {
        HStack(alignment: .bottom) {
            if app.groupWorkAccess.allowsWork {
                Button { actions.ask(FamilyMapText.askEveryone) } label: {
                    HStack(spacing: AppSpace.s2) {
                        ImpoIcon("sparkles", size: 18).foregroundStyle(InstantStyle.forest).accessibilityHidden(true)
                        Text("Ask Impo").font(AppFont.button).foregroundStyle(InstantStyle.ink)
                    }
                    .padding(.horizontal, AppSpace.s4).frame(minHeight: 44)
                }
                .buttonStyle(PressStyle()).instantGlass(cornerRadius: 22)
                .accessibilityHint("Opens Chat with a draft question about where everyone is")
                .accessibilityIdentifier("familyMap.ask")
            } else {
                GroupWorkNotice(access: app.groupWorkAccess).padding(AppSpace.s2).instantGlass(cornerRadius: 16)
            }
            Spacer(minLength: 0)
            VStack(spacing: AppSpace.s2 + 2) {
                CircleButton(symbol: "layers", label: String(localized: "Map type")) { showMapType = true }
                    .accessibilityIdentifier("familyMap.mapType")
                if access.canLocate {
                    CircleButton(symbol: "locate-fixed", label: String(localized: "Your location")) {
                        withAnimation(.easeInOut(duration: 0.35)) { position = .userLocation(fallback: position) }
                    }.accessibilityIdentifier("familyMap.locate")
                }
            }
        }
        .padding(.horizontal, AppSpace.s4).padding(.bottom, AppSpace.s3)
    }


    private func sheetLayer(_ layout: FamilySheetLayout) -> some View {
        FamilySheetMover(layout: layout, detent: detent, pull: pull, controlsHeight: $controlsHeight,
                         controls: floatingControls, sheet: sheet(layout))
    }

    private func sheet(_ layout: FamilySheetLayout) -> some View {
        VStack(spacing: 0) {
            VStack(spacing: 0) {
                Capsule().fill(InstantStyle.borderStrong).frame(width: 36, height: 5)
                    .padding(.top, AppSpace.s2).padding(.bottom, AppSpace.s3)
                    .accessibilityHidden(true)
                if let member = selectedMember { detailHeader(member) } else { header }
            }
            .frame(maxWidth: .infinity)
            .contentShape(Rectangle())
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { headerHeight = $0 }
            // The handle and the header always move the sheet.
            .highPriorityGesture(sheetDrag(layout))
            Group { if let member = selectedMember { detail(member) } else { sections } }
                // Below full the list does not scroll, so a drag on it moves the sheet; at full the list scrolls.
                .highPriorityGesture(sheetDrag(layout), including: detent == .full ? .subviews : .all)
        }
        .frame(maxWidth: .infinity)
        // The shadow is the background shape's, so moving the sheet never shadows its rows again.
        .background {
            UnevenRoundedRectangle(topLeadingRadius: AppRadii.xxl, topTrailingRadius: AppRadii.xxl, style: .continuous)
                .fill(InstantStyle.paper).shadow(color: InstantStyle.floatShadow, radius: 18, y: -2)
        }
        .onChange(of: touching) { _, touching in
            // A cancelled drag: back to where the sheet rested. (A finished one has settled in onEnded.)
            guard !touching, pull.vertical != nil else { return }
            pull.vertical = nil
            withAnimation(sheetSpring) { pull.offset = 0 }
        }
        .accessibilityElement(children: .contain).accessibilityIdentifier("familyMap.sheet")
        .accessibilityAction(named: Text(detent == .full ? String(localized: "Show the map") : String(localized: "Show more"))) {
            withAnimation(sheetSpring) { detent = detent == .full ? .peek : .full }
        }
    }

    /// Below full, any vertical drag moves the sheet; at full its list scrolls, so only the handle and the header do.
    /// High priority, so a drag cancels the row or button under the finger: the row moves with the sheet and would
    /// otherwise take the lift as a tap (owner, 2026-11-20: pulling the sheet up opened a member). A tap still reaches it.
    private func sheetDrag(_ layout: FamilySheetLayout) -> some Gesture {
        DragGesture(minimumDistance: 8, coordinateSpace: .global)
            .updating($touching) { _, touching, _ in touching = true }
            .onChanged { value in
                if pull.vertical == nil { pull.vertical = abs(value.translation.height) > abs(value.translation.width) }
                if pull.vertical == true { pull.offset = value.translation.height }
            }
            .onEnded { value in
                defer { pull.vertical = nil }
                guard pull.vertical == true else { return }
                let target = layout.visible(detent) - value.predictedEndTranslation.height
                let next = FamilySheetDetent.allCases.min { abs(layout.visible($0) - target) < abs(layout.visible($1) - target) } ?? detent
                withAnimation(sheetSpring) { detent = next; pull.offset = 0 }
            }
    }

    /// At full, pulling the list down past its top lowers the sheet.
    private func lowersWhenPulled<Content: View>(_ scroll: Content) -> some View {
        scroll
            .scrollDisabled(detent != .full)
            .scrollIndicators(.hidden)
            .onScrollGeometryChange(for: Bool.self) { $0.contentOffset.y + $0.contentInsets.top < -56 } action: { _, pulled in
                if pulled && detent == .full { withAnimation(sheetSpring) { detent = .half } }
            }
    }

    private var header: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            accessNotice
            if let error = model.error {
                HStack {
                    StatusLine(text: error, tone: .attention)
                    Spacer()
                    Button("Try again") { Task { await model.refresh(using: app) } }.buttonStyle(SecondaryButtonStyle()).fixedSize()
                }.accessibilityIdentifier("familyMap.error")
            }
            if !embeddedInGroup {
                Text(familyName).font(AppFont.h2).foregroundStyle(InstantStyle.ink).lineLimit(1)
                    .accessibilityAddTraits(.isHeader).accessibilityIdentifier("familyMap.title")
            }
            if embeddedInGroup {
                HStack(alignment: .firstTextBaseline) {
                    FamilyMapSectionTitle(text: String(localized: "Member locations"))
                    Spacer()
                    if model.loaded {
                        Text(FamilyText.people(model.members.count)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                }
            } else {
                chips
            }
        }
        .padding(.horizontal, AppSpace.s4 + 2).padding(.bottom, AppSpace.s3)
    }

    private var chips: some View {
        let open = tapped ?? section ?? .people
        return HStack(spacing: AppSpace.s2) {
            ForEach(FamilyMapSection.allCases) { item in
                let on = item == open
                Button { choose(item) } label: {
                    VStack(spacing: AppSpace.s1) {
                        ImpoIcon(item.icon, size: 20)
                        Text(item == .photos ? String(localized: "Photos") : item.chip)
                            .font(AppFont.meta.weight(.semibold)).lineLimit(2).minimumScaleFactor(0.9)
                            .multilineTextAlignment(.center)
                    }
                    .foregroundStyle(on ? InstantStyle.paper : InstantStyle.ink)
                    .padding(.vertical, AppSpace.s2)
                    .frame(maxWidth: .infinity, minHeight: 54)
                    .background(on ? InstantStyle.ink : InstantStyle.paperElevated, in: RoundedRectangle(cornerRadius: AppRadii.lg))
                    .overlay(RoundedRectangle(cornerRadius: AppRadii.lg).strokeBorder(InstantStyle.border, lineWidth: on ? 0 : 1))
                    .contentShape(Rectangle())
                }
                .buttonStyle(PressStyle())
                .accessibilityLabel(item.chip).help(item.chip).accessibilityAddTraits(on ? .isSelected : [])
                .accessibilityIdentifier("familyMap.chip.\(item.rawValue)")
            }
        }
        .animation(.spring(response: 0.3, dampingFraction: 0.8), value: open)
    }

    /// The person's own location access, when the Family sees them only roughly or not at all.
    @ViewBuilder private var accessNotice: some View {
        let text: String? = switch access.state {
        case .approximate: String(localized: "Your group sees only your approximate location. Turn on Precise Location for Impo in Settings.")
        case .off: String(localized: "Your group can't see where you are. Allow location for Impo in Settings.")
        case .precise, .notAsked: nil
        }
        if group?.sharesLocation == true, let text {
            HStack(alignment: .center, spacing: AppSpace.s3) {
                ImpoIcon("locate-fixed", size: 22).foregroundStyle(InstantStyle.attention)
                    .frame(width: 44, height: 44).background(InstantStyle.secondary, in: Circle())
                Text(text).font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
                Button("Settings") { if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) } }
                    .buttonStyle(SecondaryButtonStyle()).fixedSize()
            }
            .padding(AppSpace.s3).paperSurface(cornerRadius: AppRadii.xl)
            .accessibilityElement(children: .contain).accessibilityIdentifier("familyMap.access")
        }
    }

    /// A chip scrolls the list (`scroll`); the open chip follows the list: the first section still on screen.
    private var sections: some View {
        lowersWhenPulled(ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(embeddedInGroup ? [.people] : FamilyMapSection.allCases) { item in
                    sectionView(item).id(item)
                }
            }
            .scrollTargetLayout()
            .padding(.horizontal, AppSpace.s4 + 2)
            // Room for the last section to reach the top, and for the dock's shadow.
            .padding(.bottom, 160)
        }
        .scrollPosition($scroll, anchor: .top)
        .onScrollTargetVisibilityChange(idType: FamilyMapSection.self, threshold: 0.2) { shown in
            section = FamilyMapSection.allCases.first { shown.contains($0) }
        }
        // A tapped chip stays open while its section cannot reach the top (the last ones), until the person scrolls.
        .onScrollPhaseChange { _, phase in if phase == .interacting { tapped = nil } })
    }

    @ViewBuilder private func sectionView(_ item: FamilyMapSection) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            switch item {
            case .people:
                if let control = locationControl {
                    Button { editingLocation = true } label: {
                        HStack(spacing: AppSpace.s2) {
                            ImpoIcon("map-pin", size: 18).accessibilityHidden(true)
                            Text(control.point == nil ? String(localized: "Set a fixed location") : String(localized: "Change fixed location"))
                        }
                    }.buttonStyle(SecondaryButtonStyle())
                }
                if let group, embeddedInGroup || !group.sharesLocation {
                    FamilyMapCard { FamilyShareLocationToggle(group: group, offer: !group.sharesLocation) }
                }
                peopleCard
            case .gadgets:
                FamilyMapSectionTitle(text: String(localized: "Gadgets"))
                gadgetsCard
            case .places:
                FamilyMapSectionTitle(text: String(localized: "Places today"))
                placesCard
            case .photos:
                FamilyMapSectionTitle(text: FeatureNames.photoRecap)
                photosCard
            }
        }
        .padding(.bottom, AppSpace.s6)
        .accessibilityElement(children: .contain).accessibilityIdentifier("familyMap.section.\(item.rawValue)")
    }

    private var peopleCard: some View {
        FamilyMapCard {
            if !model.loaded { ProgressView().frame(maxWidth: .infinity).padding(AppSpace.s4) }
            ForEach(Array(model.members.enumerated()), id: \.element.id) { index, member in
                if index > 0 { Divider().overlay(InstantStyle.border) }
                memberRow(member)
                if !embeddedInGroup, member.person.isSelf, let group, group.sharesLocation {
                    FamilyShareLocationToggle(group: group)
                }
            }
            if !embeddedInGroup, let inviteGroup {
                Button("Invite people") { inviting = inviteGroup }.buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("familyMap.people.invite")
            }
        }
    }

    private func memberRow(_ member: FamilyMemberLocation) -> some View {
        HStack(spacing: AppSpace.s2) {
            Button { select(member) } label: {
                HStack(spacing: 14) {
                    FamilyMemberFace(person: member.person, tone: tone(member), size: 56)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(member.person.isSelf ? String(localized: "\(member.person.name) (you)") : member.person.name).font(AppFont.rowTitle).lineLimit(1)
                        Text(placeLine(member)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).lineLimit(1)
                        if let since = sinceLine(member) {
                            Text(since).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).lineLimit(1)
                        }
                    }
                    Spacer(minLength: AppSpace.s2)
                    if !member.person.isSelf, let date = member.location?.date {
                        Text(FamilyGeo.ago(date, now: now)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                    }
                }
                .padding(.vertical, AppSpace.s1).contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityIdentifier("familyMap.member")
        }
    }

    private var gadgetsCard: some View {
        FamilyMapCard {
            if gadgets.gadgets.isEmpty {
                FamilyMapEmpty(icon: "waypoints", title: String(localized: "No gadgets in \(familyName) yet"),
                               detail: String(localized: "Gadgets you add to the group show here, for everyone in it."))
            }
            ForEach(Array(gadgets.gadgets.enumerated()), id: \.element.id) { index, gadget in
                if index > 0 { Divider().overlay(InstantStyle.border) }
                Button { actions.openGadget(gadget.id) } label: {
                    HStack(spacing: 14) {
                        FamilyMapTile(icon: "waypoints")
                        VStack(alignment: .leading, spacing: 2) {
                            Text(gadget.name).font(AppFont.rowTitle).lineLimit(1)
                            if let line = gadget.locationLabel { Text(line).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted) }
                            Text(gadget.online ? String(localized: "Online") : String(localized: "Offline")).font(AppFont.bodySmall)
                                .foregroundStyle(gadget.online ? InstantStyle.success : InstantStyle.muted)
                        }
                        Spacer(minLength: 0)
                    }
                    .frame(maxWidth: .infinity, minHeight: 48).contentShape(Rectangle())
                }.buttonStyle(RowPressStyle())
                    .accessibilityElement(children: .combine).accessibilityIdentifier("familyMap.gadget")
            }
            Button("Add a gadget", action: actions.openGadgets).buttonStyle(SecondaryButtonStyle())
                .accessibilityIdentifier("familyMap.gadgets.add")
            if gadgets.gadgets.isEmpty { GadgetShopOffer(inCard: true) }
        }
        .task(id: gadgets.gadgets.isEmpty) {
            if gadgets.gadgets.isEmpty { await GadgetShopStore.shared.refresh(ifOlderThan: 600) }
        }
    }

    private var placesCard: some View {
        let visits = FamilyDayPlaces.today(model.members.compactMap { stays.trails[$0.id] }, now: now)
        return FamilyMapCard {
            if visits.isEmpty {
                FamilyMapEmpty(icon: "map-pin", title: String(localized: "Places show here as your group goes about the day"),
                               detail: String(localized: "Each place someone stays today, with who was there and when."))
                if app.groupWorkAccess.allowsWork {
                    Button("Ask Impo where everyone went") { actions.ask(FamilyMapText.askToday) }.buttonStyle(SecondaryButtonStyle())
                        .accessibilityIdentifier("familyMap.places.ask")
                }
            }
            ForEach(Array(visits.prefix(8).enumerated()), id: \.element.id) { index, place in
                if index > 0 { Divider().overlay(InstantStyle.border) }
                Button { focus(place) } label: {
                    HStack(spacing: 14) {
                        FamilyMapTile(icon: "map-pin")
                        VStack(alignment: .leading, spacing: 2) {
                            Text(place.place).font(AppFont.rowTitle).lineLimit(1)
                            Text(FamilyMapText.visits(place.visits, now: now)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                                .lineLimit(2).fixedSize(horizontal: false, vertical: true)
                        }
                        Spacer(minLength: 0)
                    }.contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityElement(children: .combine).accessibilityIdentifier("familyMap.place")
            }
        }
    }

    private var photosCard: some View {
        FamilyMapCard {
            if photos.photos.isEmpty {
                FamilyMapEmpty(icon: "image", title: photos.loaded || fixture != nil ? String(localized: "No shared photos yet") : String(localized: "Loading photos…"),
                               detail: FamilyText.photosVisible)
                Button("Share your photos", action: actions.openPhotos).buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("familyMap.photos.share")
            } else {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 4), count: 3), spacing: 4) {
                    ForEach(photos.photos) { photo in
                        Button { openedPhoto = photo.id } label: {
                            Color.clear.aspectRatio(1, contentMode: .fit)
                                .overlay { FamilyThumbnail(image: photo.thumbnail) }
                                .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel(FamilyPhotoText.caption(photo))
                        .accessibilityIdentifier("familyMap.photos.photo")
                    }
                }
                Button("See all photos", action: actions.openPhotos).buttonStyle(SecondaryButtonStyle())
                    .accessibilityIdentifier("familyMap.photos.all")
            }
        }
        .sheet(item: Binding(get: { openedPhoto.map(OpenedPhoto.init) }, set: { openedPhoto = $0?.id })) { item in
            FamilyPhotosSheet(label: String(localized: "Shared in \(familyName)"), photos: photos.photos, selected: item.id).swipeToDismiss()
        }
    }

    private struct OpenedPhoto: Identifiable { let id: String }


    private func detailHeader(_ member: FamilyMemberLocation) -> some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            HStack(spacing: 14) {
                FamilyMemberFace(person: member.person, tone: tone(member), size: 56)
                VStack(alignment: .leading, spacing: 2) {
                    Text(member.person.isSelf ? String(localized: "\(member.person.name) (you)") : member.person.name).font(AppFont.h3).lineLimit(1)
                        .accessibilityAddTraits(.isHeader)
                    Text(placeLine(member)).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).lineLimit(2)
                    let times = [sinceLine(member), member.location?.date.map { String(localized: "Updated \(String(describing: FamilyGeo.ago($0, now: now).lowercased()))") }].compactMap { $0 }
                    if !times.isEmpty {
                        Text(times.joined(separator: " · ")).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).lineLimit(2)
                    }
                }
                Spacer(minLength: 0)
                CircleButton(symbol: "x", label: String(localized: "Back to everyone")) { deselect() }
                    .accessibilityIdentifier("familyMap.detail.close")
            }
        }
        .padding(.horizontal, AppSpace.s4 + 2).padding(.bottom, AppSpace.s3)
        // A container, so the close button keeps its own identifier.
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("familyMap.detail")
    }

    private func detail(_ member: FamilyMemberLocation) -> some View {
        let stops = Array(FamilyDayPlaces.stops(stays.trails[member.id], now: now).reversed())
        return lowersWhenPulled(ScrollView {
            VStack(alignment: .leading, spacing: AppSpace.s3) {
                FamilyMapSectionTitle(text: String(localized: "Today"))
                FamilyMapCard {
                    if stops.isEmpty {
                        Text(member.sharing ? String(localized: "No places reported today.") : String(localized: "\(member.person.name) doesn't share their location."))
                            .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                    }
                    ForEach(Array(stops.enumerated()), id: \.element.id) { index, stop in
                        FamilyMapStopRow(stop: stop, tone: tone(member), first: index == 0, last: index == stops.count - 1, now: now)
                    }
                }
                if member.person.isSelf {
                    if let group { FamilyMapCard { FamilyShareLocationToggle(group: group) } }
                } else if app.groupWorkAccess.allowsWork {
                    Button { actions.ask(FamilyMapText.askAbout(member.person.name)) } label: {
                        ImpoLabel(String(localized: "Ask Impo about \(String(describing: FamilyMapText.firstName(member.person)))"), icon: "sparkles")
                    }
                    .buttonStyle(SecondaryButtonStyle()).accessibilityIdentifier("familyMap.detail.ask")
                }
            }
            .padding(.horizontal, AppSpace.s4 + 2).padding(.bottom, 160)
        })
    }


    /// Each member keeps one colour on the map and in the list: their place in the Family.
    private func tone(_ member: FamilyMemberLocation) -> Color {
        InstantStyle.tone(model.members.firstIndex { $0.id == member.id } ?? 0)
    }

    private func place(_ member: FamilyMemberLocation) -> String? {
        member.location.flatMap { $0.place ?? places.names[FamilyPlaceNames.key($0)] }
    }

    private func placeLine(_ member: FamilyMemberLocation) -> String {
        let sharing = member.person.isSelf ? group?.sharesLocation ?? member.sharing : member.sharing
        if !sharing { return String(localized: "Not sharing location") }
        guard member.location != nil else { return String(localized: "No location yet") }
        return place(member).map { String(localized: "Near \($0)") } ?? String(localized: "Finding the place…")
    }

    private func sinceLine(_ member: FamilyMemberLocation) -> String? {
        guard member.sharing, let since = stays.since(member) else { return nil }
        return FamilyMapText.since(since, now: now)
    }

    /// "Here for 2 h 5 min" beside the chosen member's pin (or the only one); a point older than 30 minutes says how old.
    private func callout(_ member: FamilyMemberLocation) -> String? {
        guard selected == member.id || (selected == nil && located.count == 1), let date = member.location?.date else { return nil }
        guard now.timeIntervalSince(date) < 30 * 60, let since = stays.since(member), now.timeIntervalSince(since) >= 10 * 60 else {
            return FamilyGeo.ago(date, now: now)
        }
        return String(localized: "Here for \(String(describing: FamilyStays.duration(now.timeIntervalSince(since))))")
    }

    /// The chosen member's route today (or over the last day when nothing today), as drawn.
    private func route(_ member: FamilyMemberLocation) -> [CLLocationCoordinate2D]? {
        guard let points = stays.trails[member.id]?.points, !points.isEmpty else { return nil }
        let start = Calendar.current.startOfDay(for: now)
        let today = points.filter { ($0.date ?? .distantPast) >= start }
        return (today.count > 1 ? today : points).map(Self.coordinate)
    }

    private func choose(_ item: FamilyMapSection) {
        Haptics.tap()
        tapped = item
        withAnimation(.easeInOut(duration: 0.3)) { scroll.scrollTo(id: item, anchor: .top) }
        if detent == .peek { withAnimation(sheetSpring) { detent = .half } }
    }

    private func select(_ member: FamilyMemberLocation) {
        Haptics.tap()
        selected = member.id
        if detent != .peek { withAnimation(sheetSpring) { detent = .peek } }
        fit(member)
    }

    private func fit(_ member: FamilyMemberLocation) {
        guard let location = member.location else { return }
        let points = (route(member) ?? []) + [Self.coordinate(location)]
        withAnimation(.easeInOut(duration: 0.35)) {
            position = .rect(FamilyTrailMap.fit(points, least: max(800, location.accuracy * 4)))
        }
    }

    private func deselect() {
        selected = nil
        fitEveryone()
    }

    private func fitEveryone() {
        guard !allMapPoints.isEmpty else { return }
        withAnimation(.easeInOut(duration: 0.35)) {
            position = .rect(FamilyTrailMap.fit(allMapPoints, least: locatedGadgets.isEmpty ? 1500 : 100_000))
        }
    }

    private func focus(_ place: FamilyDayPlace) {
        let point = FamilyGeo.display(place.latitude, place.longitude)
        withAnimation(.easeInOut(duration: 0.35)) {
            position = .region(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: point.latitude, longitude: point.longitude),
                                                  latitudinalMeters: 700, longitudinalMeters: 700))
        }
        if detent != .peek { withAnimation(sheetSpring) { detent = .peek } }
    }

    /// Where a stored WGS-84 point is drawn: shifted to the map's GCJ-02 inside mainland China (FamilyGeo.display).
    private static func coordinate(_ location: FamilyLocation) -> CLLocationCoordinate2D {
        let shown = FamilyGeo.display(location.latitude, location.longitude)
        return CLLocationCoordinate2D(latitude: shown.latitude, longitude: shown.longitude)
    }
}

/// The finger's pull on the sheet. Kept out of `FamilyMapView`'s own state so that a drag, which changes it on every
/// frame, redraws only `FamilySheetMover` (owner, 2026-11-20: the frame rate dropped while the sheet was dragged,
/// because each move redrew the map's pins and every row of the sheet).
@Observable @MainActor final class FamilySheetPull {
    /// How far the finger moved the sheet down from where it rests (negative: up).
    var offset: CGFloat = 0
    /// Decided on a drag's first move: true moves the sheet, false leaves the touch to what is under it.
    @ObservationIgnored var vertical: Bool?
}

/// Places the sheet and the controls just above it where the sheet rests, less the finger's pull. Only this view reads
/// the pull, so the sheet's contents and the map are built once per change of what they show, not once per frame.
struct FamilySheetMover<Controls: View, Sheet: View>: View {
    let layout: FamilySheetLayout
    let detent: FamilySheetDetent
    let pull: FamilySheetPull
    @Binding var controlsHeight: CGFloat
    let controls: Controls
    let sheet: Sheet

    var body: some View {
        let visible = min(layout.full, max(layout.peek * 0.7, layout.visible(detent) - pull.offset))
        let top = layout.height - visible
        ZStack(alignment: .top) {
            controls
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { controlsHeight = $0 }
                .offset(y: top - controlsHeight)
                .opacity(visible > layout.half + 40 ? 0 : 1)
                .allowsHitTesting(visible <= layout.half + 40)
            sheet
                .frame(height: layout.full, alignment: .top)
                .offset(y: top)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .clipped()
    }
}

/// The sheet's three heights over a page `height` tall (above the dock): the peek shows the header and the top of the
/// first card; full stops below the status bar.
struct FamilySheetLayout {
    let height: CGFloat
    let header: CGFloat
    /// The status bar inside the page, when the page runs under it.
    var top: CGFloat = 0
    var peek: CGFloat { min(max(header + 112, 230), height * 0.5) }
    var half: CGFloat { max(peek + 80, height * 0.58) }
    var full: CGFloat { max(half, height - top - AppSpace.s2) }
    func visible(_ detent: FamilySheetDetent) -> CGFloat {
        switch detent { case .peek: peek; case .half: half; case .full: full }
    }
}


enum FamilyMapText {
    static let askEveryone = String(localized: "Where is everyone now?")
    static let askToday = String(localized: "Where did everyone go today?")
    static func askAbout(_ name: String) -> String { String(localized: "Where has \(name) been today?") }

    /// "Since 14:53" today, "Since Thu 14:53" this week, "Since Nov 12, 14:53" before.
    static func since(_ date: Date, now: Date) -> String {
        let time = date.formatted(date: .omitted, time: .shortened)
        if Calendar.current.isDate(date, inSameDayAs: now) { return String(localized: "Since \(time)") }
        if now.timeIntervalSince(date) < 6 * 86_400 { return String(localized: "Since \(date.formatted(.dateTime.weekday(.abbreviated))) \(time)") }
        return String(localized: "Since \(date.formatted(.dateTime.month(.abbreviated).day())), \(time)")
    }

    static func firstName(_ person: FamilyPerson) -> String {
        person.name.split(separator: " ").first.map(String.init) ?? person.name
    }

    /// "You 9:40 AM–11:20 AM · David since 2:05 PM": who was at a place today and when, most recent first.
    static func visits(_ visits: [FamilyDayPlace.Visit], now: Date) -> String {
        visits.map { "\($0.person.isSelf ? String(localized: "You") : firstName($0.person)) \(span($0.start, $0.end, now: now))" }.joined(separator: " · ")
    }

    /// A stay that had a point in the last 30 minutes is still going on: "since 2:05 PM". One that began before today
    /// says so: "yesterday 9:10 PM–7:30 AM".
    static func span(_ start: Date, _ end: Date, now: Date) -> String {
        let time = Date.FormatStyle(date: .omitted, time: .shortened)
        let calendar = Calendar.current
        let began = calendar.isDate(start, inSameDayAs: now) ? start.formatted(time)
            : calendar.isDate(start, inSameDayAs: calendar.date(byAdding: .day, value: -1, to: now) ?? now) ? "yesterday \(start.formatted(time))"
            : "\(start.formatted(.dateTime.weekday(.abbreviated))) \(start.formatted(time))"
        if now.timeIntervalSince(end) < 30 * 60 { return "since \(began)" }
        return start == end ? began : "\(began)–\(end.formatted(time))"
    }
}

/// Today's places from the members' trails. Consecutive points near each other (FamilyStays.samePlace, wider for
/// rough points; points rougher than FamilyStays.roughest are skipped) are one stay, named by its first named point;
/// a stay nobody named is left out, and so is a lone point between others a few minutes away (passing through). The
/// latest stay starts where FamilyStays.since says, so the member's "Since" and their day agree. Only for showing;
/// the agent reads the raw points.
struct FamilyDayPlace: Identifiable, Equatable {
    struct Visit: Equatable { let person: FamilyPerson; let start: Date; let end: Date }
    struct Stop: Equatable, Identifiable {
        let place: String; var start: Date; var end: Date; let latitude: Double; let longitude: Double
        var id: Date { start }
    }
    let place: String
    let latitude: Double
    let longitude: Double
    var visits: [Visit]
    var id: String { place }
    var last: Date { visits.map(\.end).max() ?? .distantPast }
}

enum FamilyDayPlaces {
    /// A lone point this close in time to the points around it was taken on the way.
    static let passing: TimeInterval = 3 * 60

    /// One member's stays that reach into today, oldest first.
    static func stops(_ trail: FamilyTrail?, now: Date) -> [FamilyDayPlace.Stop] {
        guard let trail, trail.sharing else { return [] }
        let today = Calendar.current.startOfDay(for: now)
        return stops(trail.points).filter { $0.end >= today }
    }

    /// When the stay at the member's `latest` point began: the start of their latest stay when it holds that point, so
    /// the row's "Since", the pin's "Here for" and their day agree; FamilyStays.since alone while the place has no name.
    static func since(_ trail: FamilyTrail?, latest: FamilyLocation) -> Date? {
        guard let date = latest.date else { return nil }
        // The row speaks of `latest`: it ends the points, also when a trail read after a newer point runs past it.
        let points = (trail?.points ?? []).filter { ($0.date ?? .distantFuture) < date } + [latest]
        if let current = stops(points).last, current.end == date { return current.start }
        return FamilyStays.since(points, latest: latest)
    }

    private static func stops(_ trail: [FamilyLocation]) -> [FamilyDayPlace.Stop] {
        let points = trail.filter { $0.date != nil && $0.accuracy <= FamilyStays.roughest }
        var runs: [[FamilyLocation]] = []
        for point in points {
            if let anchor = runs.last?.first,
               FamilyGeo.distance(anchor.latitude, anchor.longitude, point.latitude, point.longitude) <= max(FamilyStays.samePlace, anchor.accuracy + point.accuracy) {
                runs[runs.count - 1].append(point)
            } else { runs.append([point]) }
        }
        var stops: [FamilyDayPlace.Stop] = []
        for (index, run) in runs.enumerated() {
            guard let first = run.first, let last = run.last, let start = first.date, let end = last.date,
                  let place = run.lazy.compactMap(\.place).first(where: { !$0.isEmpty }) else { continue }
            if run.count == 1, index > 0, index < runs.count - 1,
               let before = runs[index - 1].last?.date, let after = runs[index + 1].first?.date,
               start.timeIntervalSince(before) < passing, after.timeIntervalSince(start) < passing { continue }
            if let previous = stops.last, previous.place == place { stops[stops.count - 1].end = end; continue }
            stops.append(.init(place: place, start: start, end: end, latitude: first.latitude, longitude: first.longitude))
        }
        // The latest stay reaches back over every point near the latest one (FamilyStays.since), taking them from the
        // stays before it.
        if let latest = points.last, let since = FamilyStays.since(points, latest: latest), var current = stops.last,
           current.end == latest.date, since < current.start {
            stops.removeLast()
            current.start = since
            stops = stops.compactMap { stop in
                guard stop.start < since else { return nil }
                var stop = stop
                stop.end = min(stop.end, since)
                return stop
            }
            if let previous = stops.last, previous.place == current.place { stops[stops.count - 1].end = current.end }
            else { stops.append(current) }
        }
        return stops
    }

    /// Every place someone stayed today, the most recent first; each with its visits, the most recent first.
    static func today(_ trails: [FamilyTrail], now: Date) -> [FamilyDayPlace] {
        var places: [FamilyDayPlace] = []
        for trail in trails {
            for stop in stops(trail, now: now) {
                let visit = FamilyDayPlace.Visit(person: trail.person, start: stop.start, end: stop.end)
                if let index = places.firstIndex(where: { $0.place == stop.place }) { places[index].visits.append(visit) }
                else { places.append(.init(place: stop.place, latitude: stop.latitude, longitude: stop.longitude, visits: [visit])) }
            }
        }
        return places.map { place in
            var place = place
            place.visits.sort { $0.end > $1.end }
            return place
        }.sorted { $0.last > $1.last }
    }
}

/// A member's face: their picture, or their initials on their colour, in a rounded square.
struct FamilyMemberFace: View {
    @Environment(AppModel.self) private var app: AppModel?
    let person: FamilyPerson
    let tone: Color
    var size: CGFloat = 56
    @State private var loaded: (address: String, image: UIImage)?

    private var address: String? {
        guard let app else { return person.imageUrl }
        return app.personImageAddress(person.imageUrl, isSelf: person.isSelf)
    }

    private var picture: UIImage? {
        guard let address else { return nil }
        if let preview = app?.ownPhotoPreview(address: address, isSelf: person.isSelf) { return preview }
        if let loaded, loaded.address == address { return loaded.image }
        return FaceImages.shared.cached(address)
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: size * 0.3, style: .continuous)
        ZStack {
            shape.fill(tone)
            if let picture { Image(uiImage: picture).resizable().scaledToFill() }
            else {
                Text(PersonInitials.of(person.name)).font(.system(size: size * 0.38, weight: .semibold, design: .rounded))
                    .foregroundStyle(InstantStyle.onForest)
            }
        }
        .frame(width: size, height: size).clipShape(shape)
        .accessibilityHidden(true)
        .task(id: address) {
            guard let address, loaded?.address != address else { return }
            if let image = await FaceImages.shared.load(address), !Task.isCancelled { loaded = (address, image) }
        }
    }
}

/// A member on the map: their face in a bubble of their colour with a point under it; the chosen one is larger and
/// says how long they have been there.
struct FamilyMemberPin: View {
    let person: FamilyPerson
    let tone: Color
    var selected = false
    var callout: String?

    var body: some View {
        VStack(spacing: -1) {
            FamilyMemberFace(person: person, tone: tone, size: 44)
                .padding(3)
                .background(RoundedRectangle(cornerRadius: 17, style: .continuous).fill(tone))
                .overlay(RoundedRectangle(cornerRadius: 17, style: .continuous).strokeBorder(.white.opacity(0.95), lineWidth: 2))
            PinTail().fill(tone).frame(width: 14, height: 9)
        }
        .overlay(alignment: .topLeading) {
            if let callout {
                HStack(spacing: 5) {
                    ImpoIcon("map-pin", size: 14).foregroundStyle(tone).accessibilityHidden(true)
                    Text(callout).font(AppFont.meta).foregroundStyle(InstantStyle.ink).lineLimit(1)
                }
                .padding(.horizontal, 10).padding(.vertical, 6)
                .background(InstantStyle.paperElevated, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
                .shadow(color: InstantStyle.floatShadow, radius: 6, y: 2)
                .fixedSize()
                .offset(x: 46, y: -18)
                .accessibilityIdentifier("familyMap.pin.callout")
            }
        }
        .scaleEffect(selected ? 1.12 : 1, anchor: .bottom)
        .shadow(color: .black.opacity(0.25), radius: 4, y: 2)
        .animation(.spring(response: 0.3, dampingFraction: 0.7), value: selected)
    }
}

struct PinTail: Shape {
    func path(in rect: CGRect) -> Path {
        Path { path in
            path.move(to: CGPoint(x: rect.minX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.maxX, y: rect.minY))
            path.addLine(to: CGPoint(x: rect.midX, y: rect.maxY))
            path.closeSubpath()
        }
    }
}

/// A white card of the sheet.
struct FamilyMapCard<Content: View>: View {
    @ViewBuilder let content: Content
    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) { content }
            .padding(AppSpace.s4).frame(maxWidth: .infinity, alignment: .leading)
            .paperSurface(cornerRadius: AppRadii.xxl)
    }
}

struct FamilyMapSectionTitle: View {
    let text: String
    var body: some View {
        Text(text).font(AppFont.h3).foregroundStyle(InstantStyle.ink).padding(.leading, AppSpace.s1).accessibilityAddTraits(.isHeader)
    }
}

/// The icon square on the left of a gadget or place row, the size of a member's face.
struct FamilyMapTile: View {
    let icon: String
    var body: some View {
        ImpoIcon(icon, size: 22).foregroundStyle(InstantStyle.iconStrong)
            .frame(width: 56, height: 56)
            .background(InstantStyle.secondary, in: RoundedRectangle(cornerRadius: 17, style: .continuous))
            .accessibilityHidden(true)
    }
}

/// An empty card: a mark, what will show here and how it gets here.
struct FamilyMapEmpty: View {
    let icon: String
    let title: String
    let detail: String
    var body: some View {
        VStack(spacing: AppSpace.s2) {
            ImpoIcon(icon, size: 28).foregroundStyle(InstantStyle.forest)
                .frame(width: 64, height: 64).background(InstantStyle.accentMuted, in: Circle())
                .padding(.bottom, AppSpace.s1)
            Text(title).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
            Text(detail).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
        }
        .multilineTextAlignment(.center).fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: .infinity).padding(.vertical, AppSpace.s2)
        .accessibilityElement(children: .combine)
    }
}

/// One stay in a member's day: a dot on a line in their colour, the place and when.
struct FamilyMapStopRow: View {
    let stop: FamilyDayPlace.Stop
    let tone: Color
    let first: Bool
    let last: Bool
    let now: Date
    var body: some View {
        HStack(alignment: .top, spacing: AppSpace.s3) {
            VStack(spacing: 0) {
                Rectangle().fill(first ? .clear : tone.opacity(0.35)).frame(width: 2, height: 6)
                Circle().fill(first ? tone : InstantStyle.paperElevated).frame(width: 12, height: 12)
                    .overlay(Circle().strokeBorder(tone, lineWidth: 2.5))
                Rectangle().fill(last ? .clear : tone.opacity(0.35)).frame(width: 2).frame(maxHeight: .infinity)
            }.frame(width: 12)
            VStack(alignment: .leading, spacing: 2) {
                Text(stop.place).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink)
                Text(FamilyMapText.span(stop.start, stop.end, now: now).capitalizedFirst).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            }
            .padding(.bottom, last ? 0 : AppSpace.s3)
            Spacer(minLength: 0)
        }
        .accessibilityElement(children: .combine).accessibilityIdentifier("familyMap.stop")
    }
}

private extension String {
    var capitalizedFirst: String { prefix(1).uppercased() + dropFirst() }
}

/// The map's look: Map, Satellite or Hybrid, each a small live map of where the big one is, and what it shows.
struct FamilyMapTypeSheet: View {
    @Environment(\.dismiss) private var dismiss
    @Binding var kind: FamilyMapKind
    @Binding var pointsOfInterest: Bool
    @Binding var traffic: Bool
    let region: MKCoordinateRegion?

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text("Map type").font(AppFont.h3).accessibilityAddTraits(.isHeader)
                Spacer()
                CircleButton(symbol: "x", label: String(localized: "Close")) { dismiss() }
            }
            HStack(spacing: AppSpace.s3) {
                ForEach(FamilyMapKind.allCases) { item in
                    let on = item == kind
                    Button { kind = item; Haptics.tap() } label: {
                        VStack(spacing: AppSpace.s2) {
                            Map(initialPosition: region.map { .region($0) } ?? .automatic, interactionModes: []) {}
                                .mapStyle(item.style(pointsOfInterest: true, traffic: false))
                                .allowsHitTesting(false)
                                .frame(height: 92)
                                .clipShape(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous))
                                .overlay(RoundedRectangle(cornerRadius: AppRadii.lg, style: .continuous)
                                    .strokeBorder(on ? InstantStyle.forest : InstantStyle.border, lineWidth: on ? 3 : 1))
                            Text(item.title).font(on ? AppFont.rowTitle : AppFont.ui).foregroundStyle(on ? InstantStyle.forest : InstantStyle.ink)
                        }
                    }
                    .buttonStyle(PressStyle())
                    .accessibilityLabel(item.title).accessibilityAddTraits(on ? .isSelected : [])
                    .accessibilityIdentifier("familyMap.kind.\(item.rawValue)")
                }
            }
            .padding(.top, AppSpace.s4)
            Divider().overlay(InstantStyle.border).padding(.vertical, AppSpace.s5)
            Text("Map details").font(AppFont.h3).accessibilityAddTraits(.isHeader)
            detailRow(icon: "map-pin", title: String(localized: "Places of interest"), detail: String(localized: "Shops, restaurants and parks"), isOn: $pointsOfInterest)
                .disabled(kind == .satellite)
            detailRow(icon: "navigation", title: String(localized: "Traffic"), detail: String(localized: "Live traffic on the roads"), isOn: $traffic)
                .disabled(kind == .satellite)
            Spacer(minLength: 0)
        }
        .padding(AppSpace.s5)
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .presentationDetents([.height(470)])
        .presentationCornerRadius(AppRadii.xxl + 4)
        .presentationBackground(InstantStyle.paper)
    }

    private func detailRow(icon: String, title: String, detail: String, isOn: Binding<Bool>) -> some View {
        Toggle(isOn: isOn) {
            HStack(spacing: AppSpace.s3) {
                ImpoIcon(icon, size: 20).foregroundStyle(InstantStyle.iconStrong)
                    .frame(width: 44, height: 44).background(InstantStyle.secondary, in: Circle())
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(AppFont.rowTitle)
                    Text(detail).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
                }
            }
        }
        .padding(.top, AppSpace.s3)
    }
}

#if DEBUG
extension FamilyMapFixture {
    /// Lin (this phone) at work since the morning, David on his way back from Wangjing, Mei without a report.
    static func sample(now: Date = Date()) -> FamilyMapFixture {
        func at(_ minutesAgo: Double) -> String { FamilyDates.string(now.addingTimeInterval(-minutesAgo * 60)) }
        let arguments = ProcessInfo.processInfo.arguments
        let sheetName = arguments.firstIndex(of: "--family-sheet").flatMap { arguments.indices.contains($0 + 1) ? arguments[$0 + 1] : nil }
        let sheet = sheetName.flatMap { ["half": FamilySheetDetent.half, "full": .full][$0] } ?? .peek
        if let data = UserDefaults.standard.data(forKey: "instant.familyMapFixture"), let given = try? JSONDecoder().decode(Given.self, from: data) {
            var members: [FamilyMemberLocation] = [], trails: [String: FamilyTrail] = [:]
            for member in given.members {
                let person = FamilyPerson(userId: member.id, name: member.name, isSelf: member.isSelf ?? false)
                let points = member.points.map {
                    FamilyLocation(latitude: $0.latitude, longitude: $0.longitude, accuracy: $0.accuracy ?? 12, at: at($0.minutesAgo), place: $0.place)
                }
                members.append(FamilyMemberLocation(person: person, role: member.role, sharing: !points.isEmpty, location: points.last))
                if !points.isEmpty { trails[member.id] = FamilyTrail(person: person, from: at(24 * 60), to: at(0), points: points) }
            }
            return FamilyMapFixture(name: given.name, members: members, trails: trails, sheet: sheet)
        }
        let lin = FamilyPerson(userId: "u1", name: "Lin Chen", isSelf: true)
        let david = FamilyPerson(userId: "u2", name: "David Chen")
        let mei = FamilyPerson(userId: "u3", name: "Mei")
        let home = (39.9800, 116.3500), work = (39.9925, 116.3901), wangjing = (39.9960, 116.4740), anzhen = (39.9842, 116.4074)
        func point(_ p: (Double, Double), _ minutesAgo: Double, _ place: String?, accuracy: Double = 12) -> FamilyLocation {
            FamilyLocation(latitude: p.0, longitude: p.1, accuracy: accuracy, at: at(minutesAgo), place: place)
        }
        let linPoints = [point(home, 14 * 60, "Home, Haidian"), point(home, 11 * 60, nil), point((39.9860, 116.3700), 10 * 60 + 40, nil, accuracy: 30),
                         point(work, 10 * 60 + 20, "National Stadium, Chaoyang"), point(work, 6 * 60, nil), point(work, 1, nil)]
        let davidPoints = [point(home, 13 * 60, "Home, Haidian"), point(wangjing, 9 * 60, "Wangjing SOHO, Chaoyang"),
                           point(wangjing, 3 * 60, nil), point((39.9900, 116.4400), 50, nil, accuracy: 40),
                           point(anzhen, 25, "Anzhen Bridge, Chaoyang", accuracy: 60)]
        let from = at(24 * 60), to = at(0)
        return FamilyMapFixture(name: "The Chens", members: [
            FamilyMemberLocation(person: lin, role: "owner", sharing: true, location: linPoints.last),
            FamilyMemberLocation(person: david, role: "member", sharing: true, location: davidPoints.last),
            FamilyMemberLocation(person: mei, role: "member", location: nil),
        ], trails: [
            "u1": FamilyTrail(person: lin, from: from, to: to, points: linPoints),
            "u2": FamilyTrail(person: david, from: from, to: to, points: davidPoints),
        ], sheet: sheet)
    }

    private struct Given: Decodable {
        struct Point: Decodable { let latitude: Double; let longitude: Double; let minutesAgo: Double; let place: String?; let accuracy: Double? }
        struct Member: Decodable { let id: String; let name: String; let isSelf: Bool?; let role: String; let points: [Point] }
        let name: String
        let members: [Member]
    }
}
#endif

private extension GroupCoordinate {
    var mapCoordinate: CLLocationCoordinate2D {
        let shown = FamilyGeo.display(latitude, longitude)
        return CLLocationCoordinate2D(latitude: shown.latitude, longitude: shown.longitude)
    }
}

private struct FixedGroupLocationSheet: View {
    @Environment(\.dismiss) private var dismiss
    let control: FamilyLocationControl
    let save: (GroupCoordinate) async throws -> Void
    @State private var input: String
    @State private var camera: MapCameraPosition
    @State private var edited = false
    @State private var saving = false
    @State private var error: String?
    @FocusState private var typing: Bool

    init(control: FamilyLocationControl, region: MKCoordinateRegion?, save: @escaping (GroupCoordinate) async throws -> Void) {
        self.control = control
        self.save = save
        _input = State(initialValue: control.point?.text ?? "")
        _camera = State(initialValue: control.point.map { .rect(FamilyTrailMap.fit([$0.mapCoordinate], least: 1200)) }
            ?? region.map { .region($0) } ?? .rect(.world))
    }

    private var point: GroupCoordinate? { GroupCoordinate(input) }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s3) {
            HStack {
                Text(control.point == nil ? String(localized: "Set a fixed location") : String(localized: "Change fixed location"))
                    .font(AppFont.h3).accessibilityAddTraits(.isHeader)
                Spacer()
                CircleButton(symbol: "x", label: String(localized: "Close")) { dismiss() }
            }
            Text("Tap the map or enter coordinates. Groups you share with see only the location you set here.")
                .font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted)
            MapReader { proxy in
                Map(position: $camera, interactionModes: [.pan, .zoom]) {
                    if let point { Marker(String(localized: "You"), coordinate: point.mapCoordinate).tint(InstantStyle.forest) }
                }
                .task {
                    guard let fix = try? await CurrentLocationReader().currentFix(maximumAge: 15),
                          !Task.isCancelled, !camera.positionedByUser, !edited, !typing, !saving else { return }
                    let here = FamilyGeo.display(fix.coordinate.latitude, fix.coordinate.longitude)
                    let center = CLLocationCoordinate2D(latitude: here.latitude, longitude: here.longitude)
                    camera = .rect(FamilyTrailMap.fit([center], least: max(1200, fix.horizontalAccuracy * 4)))
                }
                .onTapGesture { position in
                    guard let value = proxy.convert(position, from: .local) else { return }
                    edited = true
                    typing = false
                    input = GroupCoordinate(displayLatitude: value.latitude, displayLongitude: value.longitude).text
                }
            }
            .clipShape(RoundedRectangle(cornerRadius: AppRadii.lg))
            TextField("Latitude, longitude (WGS-84)", text: $input)
                .textFieldStyle(.roundedBorder).keyboardType(.numbersAndPunctuation).focused($typing)
                .onChange(of: input) {
                    edited = true
                    if typing, let point { camera = .rect(FamilyTrailMap.fit([point.mapCoordinate], least: 1200)) }
                }
            if !input.isEmpty && point == nil {
                StatusLine(text: String(localized: "Enter latitude (−90 to 90), then longitude (−180 to 180), separated by a comma."), tone: .attention)
            }
            if let error { StatusLine(text: error, tone: .attention) }
            Button(saving ? String(localized: "Saving…") : String(localized: "Save")) {
                if let point { submit(point) }
            }.buttonStyle(PrimaryButtonStyle()).disabled(point == nil)
        }
        .padding(AppSpace.s5).disabled(saving).interactiveDismissDisabled(saving)
        .foregroundStyle(InstantStyle.ink).tint(InstantStyle.forest)
        .presentationBackground(InstantStyle.paper)
    }

    private func submit(_ point: GroupCoordinate) {
        guard !saving else { return }
        typing = false
        saving = true
        error = nil
        Task {
            defer { saving = false }
            do { try await save(point); dismiss() }
            catch { self.error = FamilyText.message(for: error) }
        }
    }
}
