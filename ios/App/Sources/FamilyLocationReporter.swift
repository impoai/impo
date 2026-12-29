import Foundation
import InstantClient
@preconcurrency import CoreLocation

@MainActor final class FamilyLocationReporter: NSObject, @preconcurrency CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var permissionRequest: CheckedContinuation<Bool, Never>?
    private var queue = FamilyLocationQueue()
    /// The account client while reporting; nil stops.
    private var client: InstantClient?
    /// The account and Family the queued points belong to; another one drops them.
    private var key: String?
    private var sending = false
    private let geocoder = CLGeocoder()
    /// The last point a place was found for; a point within 50 m of it takes the same place.
    private var lastNamed: (latitude: Double, longitude: Double, place: String)?
    private var naming = false
    private struct CheckIn {
        let key: String
        let client: InstantClient
        var fix = FamilyLocationCheckIn()
        var timeout: Task<Void, Never>?
    }
    private var activeCheckIn: CheckIn?
    private let checkInGeocoder = CLGeocoder()
    private var authorized: Bool { [.authorizedWhenInUse, .authorizedAlways].contains(manager.authorizationStatus) }

    override init() {
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
        // Every fix arrives, also standing still, so the queue can refresh the point every 5 minutes; foreground only.
        manager.distanceFilter = kCLDistanceFilterNone
    }

    /// Follows the app: a client to report with (the account's, since Family routes need no context), or nil to stop.
    /// `key` names the account and Family; a new one drops points that were measured for the old one.
    func use(_ client: InstantClient?, key: String?) {
        if key != self.key { queue.reset(); lastNamed = nil; self.key = key }
        self.client = client
        follow()
        if client != nil, authorized { flush() }
    }

    func requestPermission() async -> Bool {
        guard manager.authorizationStatus == .notDetermined else { return authorized }
        guard permissionRequest == nil else { return false }
        return await withCheckedContinuation { continuation in
            permissionRequest = continuation
            manager.requestWhenInUseAuthorization()
        }
    }

    func checkIn(_ client: InstantClient?, key: String?) {
        if let running = activeCheckIn, client == nil || running.key != key { endCheckIn() }
        guard let client, let key, activeCheckIn == nil, self.client == nil || self.key != key, authorized,
              FamilyLocationCheckIn.isDue(lastSent: FamilyLocationSent.last(key), now: Date()) else { return }
        let timeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(FamilyLocationCheckIn.window))
            guard !Task.isCancelled, let self, self.activeCheckIn?.key == key else { return }
            self.finishCheckIn(with: self.activeCheckIn?.fix.best)
        }
        activeCheckIn = CheckIn(key: key, client: client, timeout: timeout)
        follow()
    }

    private func follow() {
        if (client != nil || activeCheckIn != nil) && authorized { manager.startUpdatingLocation() } else { manager.stopUpdatingLocation() }
    }

    private func endCheckIn() {
        activeCheckIn?.timeout?.cancel()
        activeCheckIn = nil
        follow()
    }

    private func finishCheckIn(with point: FamilyLocationPoint?) {
        guard let running = activeCheckIn else { return }
        endCheckIn()
        guard let point else { return }
        Task {
            let mark = try? await checkInGeocoder.reverseGeocodeLocation(CLLocation(latitude: point.latitude, longitude: point.longitude)).first
            var named = point
            named.place = mark.flatMap(FamilyPlaceNames.name)
            named.named = true
            guard key == running.key, authorized else { return }
            if (try? await running.client.reportFamilyLocations([named])) != nil { FamilyLocationSent.record([named], key: running.key) }
        }
    }

    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        if manager.authorizationStatus != .notDetermined {
            let request = permissionRequest
            permissionRequest = nil
            request?.resume(returning: authorized)
        }
        follow()
    }

    func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard authorized, client != nil || activeCheckIn != nil else { return }
        var taken = false
        for location in locations where location.horizontalAccuracy >= 0 && abs(location.timestamp.timeIntervalSinceNow) < 120 {
            let point = FamilyLocationPoint(latitude: location.coordinate.latitude, longitude: location.coordinate.longitude,
                                            accuracy: location.horizontalAccuracy, at: location.timestamp)
            if client != nil, queue.offer(point) { taken = true }
            if let ready = activeCheckIn?.fix.offer(point) { finishCheckIn(with: ready) }
        }
        if taken { nameThenFlush() }
    }

    /// Names waiting points one at a time, oldest first, then sends what is ready. A place that cannot be found does
    /// not hold a point back.
    private func nameThenFlush() {
        guard !naming else { return }
        guard let point = queue.unnamed else { flush(); return }
        if let last = lastNamed, FamilyGeo.distance(last.latitude, last.longitude, point.latitude, point.longitude) < 50 {
            queue.name(point.id, place: last.place)
            nameThenFlush()
            return
        }
        naming = true
        let key = key
        Task {
            let mark = try? await geocoder.reverseGeocodeLocation(CLLocation(latitude: point.latitude, longitude: point.longitude)).first
            let place = mark.flatMap(FamilyPlaceNames.name)
            naming = false
            guard key == self.key else { nameThenFlush(); return }
            if let place { lastNamed = (point.latitude, point.longitude, place) }
            queue.name(point.id, place: place)
            nameThenFlush()
        }
    }

    func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {}

    /// Sends waiting points, oldest first, one request at a time.
    private func flush() {
        guard authorized, !sending, let client, !queue.next.isEmpty else { return }
        let points = queue.next, key = key
        sending = true
        Task {
            guard self.key == key, self.client != nil, authorized else { sending = false; return }
            var more = false
            do {
                try await client.reportFamilyLocations(points)
                if let key { FamilyLocationSent.record(points, key: key) }
                if key == self.key { queue.sent(points); more = !queue.next.isEmpty }
            } catch let error as InstantAPIError where error.statusCode == 400 || error.statusCode == 409 {
                // The server refused these points (a clock far ahead, or sharing turned off on another device):
                // sending them again cannot succeed.
                if key == self.key { queue.sent(points) }
            } catch {}
            sending = false
            if more { flush() }
        }
    }
}
