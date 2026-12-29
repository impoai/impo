import SwiftUI
import MapKit
import InstantClient

/// A trail link in a Family's reply drawn as a route (contracts/reply-parts.md, Trail links): the viewer reads the
/// member's points with their own access, and the card draws a line through them with the start and the end, under the
/// link's label. Tapping the map opens it large with the places in order.
struct FamilyTrailCard: View {
    @Environment(AppModel.self) private var app
    let label: String
    let link: FamilyTrailLink
    @State private var state = LoadState.loading
    @State private var expanded = false

    enum LoadState: Equatable { case loading, loaded(FamilyTrail), failed }

    var body: some View {
        VStack(alignment: .leading, spacing: AppSpace.s2) {
            Text(label).font(AppFont.rowTitle).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
            content
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: link) { await load() }
        .sheet(isPresented: $expanded) {
            if case .loaded(let trail) = state { FamilyTrailSheet(label: label, trail: trail).swipeToDismiss() }
        }
        .accessibilityElement(children: .contain).accessibilityIdentifier("reply.trail")
    }

    @ViewBuilder private var content: some View {
        switch state {
        case .loading:
            RoundedRectangle(cornerRadius: AppRadii.md).fill(InstantStyle.secondary).frame(height: 220).overlay { ProgressView() }
        case .failed:
            note(String(localized: "Couldn't load this route."))
        case .loaded(let trail):
            if !trail.sharing { note(String(localized: "\(trail.person.name) doesn't share their location.")) }
            else if trail.points.isEmpty { note(String(localized: "No places were reported in this time.")) }
            else {
                // The small map does not take gestures (the reply scrolls); a clear button over it opens it large.
                FamilyTrailMap(trail: trail, interactive: false)
                    .allowsHitTesting(false)
                    .frame(height: 220).clipShape(RoundedRectangle(cornerRadius: AppRadii.md))
                    .overlay {
                        Button { expanded = true } label: { Color.clear.contentShape(Rectangle()) }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Open the route on a map").accessibilityIdentifier("reply.trail.open")
                    }
                Text(Self.summary(trail)).font(AppFont.meta).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
            }
        }
    }

    private func note(_ text: String) -> some View {
        Text(text).font(AppFont.bodySmall).foregroundStyle(InstantStyle.muted).fixedSize(horizontal: false, vertical: true)
    }

    private func load() async {
        guard let api = app.familyClient() else { state = .failed; return }
        do { state = .loaded(try await api.familyTrail(link)) }
        catch is CancellationError {}
        catch { state = .failed }
    }

    /// "School → Home · 3:05 PM–4:50 PM": the first and last named places and when the points were measured.
    static func summary(_ trail: FamilyTrail) -> String {
        let places = trail.points.compactMap(\.place)
        var parts: [String] = []
        if let first = places.first, let last = places.last { parts.append(first == last ? first : "\(first) → \(last)") }
        if let start = trail.points.first?.date, let end = trail.points.last?.date { parts.append(FamilyTrailStops.span(start, end)) }
        if trail.truncated { parts.append("first 1,000 points") }
        return parts.joined(separator: " · ")
    }
}

/// The route on a map: a line through the points in order, the start as a ring and the end as the member's pin.
/// Points are stored in WGS-84 and shifted for drawing in mainland China (FamilyGeo.display).
struct FamilyTrailMap: View {
    let trail: FamilyTrail
    var interactive: Bool

    var body: some View {
        let points = trail.points.map(Self.coordinate)
        Map(initialPosition: .rect(Self.fit(points)), interactionModes: interactive ? .all : []) {
            MapPolyline(coordinates: points)
                .stroke(InstantStyle.forest, style: StrokeStyle(lineWidth: 4, lineCap: .round, lineJoin: .round))
            if let start = points.first, points.count > 1 {
                Annotation(String(localized: "Start"), coordinate: start) {
                    Circle().fill(.white).frame(width: 14, height: 14).overlay(Circle().stroke(InstantStyle.forest, lineWidth: 3))
                }
            }
            if let end = points.last {
                Annotation(trail.person.name, coordinate: end, anchor: .bottom) {
                    VStack(spacing: -1) {
                        PersonAvatar(name: trail.person.name, imageURL: trail.person.imageUrl, size: 30, isSelf: trail.person.isSelf)
                            .padding(2).background(Circle().fill(InstantStyle.forest))
                        PinTail().fill(InstantStyle.forest).frame(width: 10, height: 7)
                    }.shadow(color: .black.opacity(0.25), radius: 2, y: 1)
                }
            }
        }
        .mapStyle(.standard(pointsOfInterest: .excludingAll))
    }

    static func coordinate(_ point: FamilyLocation) -> CLLocationCoordinate2D {
        let shown = FamilyGeo.display(point.latitude, point.longitude)
        return CLLocationCoordinate2D(latitude: shown.latitude, longitude: shown.longitude)
    }

    /// Every point with a margin around it, and at least `least` metres across so a single place is not a street corner.
    static func fit(_ points: [CLLocationCoordinate2D], least metres: Double = 600) -> MKMapRect {
        guard let first = points.first else { return .world }
        var rect = MKMapRect(origin: MKMapPoint(first), size: MKMapSize(width: 0, height: 0))
        for point in points.dropFirst() { rect = rect.union(MKMapRect(origin: MKMapPoint(point), size: MKMapSize(width: 0, height: 0))) }
        let least = MKMapPointsPerMeterAtLatitude(first.latitude) * metres
        let width = max(rect.size.width * 1.4, least), height = max(rect.size.height * 1.4, least)
        return MKMapRect(x: rect.midX - width / 2, y: rect.midY - height / 2, width: width, height: height)
    }
}

/// The places of a trail in order: consecutive points with the same place name are one stop. Unnamed points join the
/// stop before them. Only for showing; the agent reads the raw points.
enum FamilyTrailStops {
    struct Stop: Equatable, Identifiable { let place: String; let start: Date; let end: Date; var id: Date { start } }

    static func stops(_ trail: FamilyTrail) -> [Stop] {
        var stops: [Stop] = []
        for point in trail.points {
            guard let date = point.date else { continue }
            if let last = stops.last, point.place == nil || point.place == last.place {
                stops[stops.count - 1] = Stop(place: last.place, start: last.start, end: date)
            } else {
                stops.append(Stop(place: point.place ?? String(localized: "Unknown place"), start: date, end: date))
            }
        }
        return stops
    }

    /// "3:05 PM–4:50 PM" on one day, "Nov 17, 9:00 PM – Nov 18, 7:10 AM" across days.
    static func span(_ start: Date, _ end: Date) -> String {
        let time = Date.FormatStyle(date: .omitted, time: .shortened)
        if Calendar.current.isDate(start, inSameDayAs: end) {
            return start == end ? start.formatted(time) : "\(start.formatted(time))–\(end.formatted(time))"
        }
        let both = Date.FormatStyle(date: .abbreviated, time: .shortened)
        return "\(start.formatted(both)) – \(end.formatted(both))"
    }
}

/// The route large: the map to move and zoom, and the places in order with their times.
struct FamilyTrailSheet: View {
    @Environment(\.dismiss) private var dismiss
    let label: String
    let trail: FamilyTrail

    var body: some View {
        ZStack {
            InstantBackground()
            VStack(spacing: 0) {
                BackHeader(title: String(localized: "Route"), onBack: { dismiss() }) { EmptyView() }
                FamilyTrailMap(trail: trail, interactive: true).frame(maxHeight: .infinity)
                ScrollView {
                    VStack(alignment: .leading, spacing: AppSpace.s2) {
                        Text(label).font(AppFont.h3).fixedSize(horizontal: false, vertical: true)
                        ForEach(FamilyTrailStops.stops(trail)) { stop in
                            HStack(alignment: .firstTextBaseline, spacing: AppSpace.s3) {
                                Text(FamilyTrailStops.span(stop.start, stop.end)).font(AppFont.meta).foregroundStyle(InstantStyle.muted)
                                    .frame(minWidth: 120, alignment: .leading)
                                Text(stop.place).font(AppFont.bodySmall).foregroundStyle(InstantStyle.ink).fixedSize(horizontal: false, vertical: true)
                            }
                        }
                    }
                    .padding(AppLayout.pageInset)
                }
                .frame(maxHeight: 280)
                .fixedSize(horizontal: false, vertical: true)
            }
        }
        .accessibilityIdentifier("reply.trail.sheet")
    }
}
