import Darwin
import Foundation
#if os(watchOS)
import WatchKit
#else
import UIKit
#endif

/// Battery readings describe the whole device. CPU time describes this process,
/// including all its threads. Neither is a measurement of watts or app-only drain.
struct RewindEnergyReading {
    var elapsedSeconds: TimeInterval
    var cpuSeconds: Double?
    var battery: Double?
    var charging: String
}

struct RewindEnergyTracker {
    private var previous: RewindEnergyReading?
    private var batteryStart: RewindEnergyReading?
    private var context: String?

    mutating func sample(_ reading: RewindEnergyReading, context: String) -> [String: String] {
        var fields = ["charging": reading.charging]
        let battery = reading.battery.flatMap { $0.isFinite && (0...1).contains($0) ? $0 : nil }
        fields["batteryPercent"] = battery.map { Self.number($0 * 100) } ?? "unknown"
        if let cpu = reading.cpuSeconds { fields["cpuSeconds"] = Self.number(cpu) }
        if let previous, reading.elapsedSeconds > previous.elapsedSeconds {
            let elapsed = reading.elapsedSeconds - previous.elapsedSeconds
            fields["intervalSeconds"] = Self.number(elapsed)
            if self.context == context, elapsed >= 1, let cpu = reading.cpuSeconds, let oldCPU = previous.cpuSeconds, cpu >= oldCPU {
                fields["cpuDeltaSeconds"] = Self.number(cpu - oldCPU)
                fields["cpuPercentOneCore"] = Self.number(100 * (cpu - oldCPU) / elapsed)
            }
        }
        // Do not join across context changes, charging, unknown readings, clock
        // resets or suspension gaps that could hide a charge/discharge cycle.
        let batteryIncreased = previous?.battery.flatMap { old in battery.map { $0 > old } } ?? false
        if self.context != context || reading.charging != "unplugged" || battery == nil || batteryIncreased ||
            previous.map({ reading.elapsedSeconds <= $0.elapsedSeconds || reading.elapsedSeconds - $0.elapsedSeconds > 180 ||
                $0.charging != "unplugged" }) == true {
            batteryStart = nil
        }
        if let battery, reading.charging == "unplugged" {
            if batteryStart == nil { batteryStart = reading }
            if let start = batteryStart, let initial = start.battery {
                let elapsed = reading.elapsedSeconds - start.elapsedSeconds
                if elapsed >= 300, initial >= battery {
                    fields["batteryWindowSeconds"] = Self.number(elapsed)
                    fields["batteryDropPercentagePoints"] = Self.number((initial - battery) * 100)
                    fields["batteryPercentagePointsPerHour"] = Self.number((initial - battery) * 100 * 3600 / elapsed)
                }
            }
        }
        self.context = context; previous = reading
        return fields
    }

    static func number(_ value: Double) -> String { String(format: "%.3f", locale: Locale(identifier: "en_US_POSIX"), value) }
}

/// One coalescible sample a minute while the OS lets the app execute. This never
/// requests background execution or wakes a suspended app to collect telemetry.
@MainActor final class RewindEnergyMonitor {
    static let shared = RewindEnergyMonitor()
    private let clockOrigin = ContinuousClock.now
    private var timer: Timer?
    private var observers: [NSObjectProtocol] = []
    private var tracker = RewindEnergyTracker()
    private var context = ["phase": "idle", "sessionId": "none"]
    private var counters: [String: Int] = [:]
    private(set) var summary = String(localized: "Energy sampling starts when Impo opens.")

    func start() {
        guard timer == nil else { return }
        #if os(watchOS)
        WKInterfaceDevice.current().isBatteryMonitoringEnabled = true
        // WatchKit exposes battery snapshots, without UIKit's battery notifications.
        let names: [Notification.Name] = [WKExtension.applicationDidBecomeActiveNotification,
            WKExtension.applicationWillResignActiveNotification]
        #else
        UIDevice.current.isBatteryMonitoringEnabled = true
        let names: [Notification.Name] = [UIDevice.batteryStateDidChangeNotification, UIDevice.batteryLevelDidChangeNotification,
            UIApplication.didBecomeActiveNotification, UIApplication.didEnterBackgroundNotification]
        #endif
        for name in names + [ProcessInfo.thermalStateDidChangeNotification, .NSProcessInfoPowerStateDidChange] {
            observers.append(NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in
                Task { @MainActor [weak self] in self?.sample(reason: "system_change") }
            })
        }
        let timer = Timer(timeInterval: 60, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in self?.sample(reason: "periodic") }
        }
        timer.tolerance = 10
        RunLoop.main.add(timer, forMode: .common)
        self.timer = timer
        sample(reason: "launch")
    }

    func setPhase(_ phase: String, sessionID: String? = nil) {
        guard timer != nil else { return }
        sample(reason: "phase_end")
        context["phase"] = phase; context["sessionId"] = sessionID ?? "none"
        sample(reason: "phase_start")
    }

    func setContext(_ fields: [String: String]) { context.merge(fields) { _, new in new } }
    func count(_ name: String, by amount: Int = 1) { counters[name, default: 0] += amount }

    func sample(reason: String) {
        guard timer != nil else { return }
        let process = ProcessInfo.processInfo
        #if os(watchOS)
        let device = WKInterfaceDevice.current()
        let foreground = WKApplication.shared().applicationState == .active
        let platform = "watch"
        #else
        let device = UIDevice.current
        let foreground = UIApplication.shared.applicationState == .active
        let platform = "iphone"
        #endif
        let charging: String
        switch device.batteryState {
        case .unplugged: charging = "unplugged"
        case .charging: charging = "charging"
        case .full: charging = "full"
        default: charging = "unknown"
        }
        let thermal: String
        switch process.thermalState {
        case .nominal: thermal = "nominal"
        case .fair: thermal = "fair"
        case .serious: thermal = "serious"
        case .critical: thermal = "critical"
        @unknown default: thermal = "unknown"
        }
        var usage = rusage()
        let cpu = getrusage(RUSAGE_SELF, &usage) == 0
            ? Double(usage.ru_utime.tv_sec) + Double(usage.ru_utime.tv_usec) / 1_000_000 +
                Double(usage.ru_stime.tv_sec) + Double(usage.ru_stime.tv_usec) / 1_000_000 : nil
        // ContinuousClock includes device sleep, unlike awake-time counters.
        let elapsed = clockOrigin.duration(to: .now).components
        let seconds = Double(elapsed.seconds) + Double(elapsed.attoseconds) / 1e18
        var fields = tracker.sample(.init(elapsedSeconds: seconds, cpuSeconds: cpu,
            battery: Double(device.batteryLevel), charging: charging),
            context: "\(context["phase"] ?? "idle")|\(context["sessionId"] ?? "none")|\(foreground)|\(process.isLowPowerModeEnabled)|\(context["network"] ?? "unknown")|\(context["locationEnabled"] ?? "unknown")")
        fields.merge(context) { _, new in new }
        fields.merge(counters.mapValues(String.init)) { _, new in new }; counters.removeAll(keepingCapacity: true)
        fields["device"] = platform; fields["reason"] = reason
        fields["foreground"] = String(foreground); fields["thermal"] = thermal
        fields["lowPower"] = String(process.isLowPowerModeEnabled)
        fields["version"] = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "?"
        fields["build"] = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "?"
        fields["osVersion"] = process.operatingSystemVersionString
        #if targetEnvironment(simulator)
        fields["simulator"] = "true"
        #else
        fields["simulator"] = "false"
        #endif
        ListeningDiagnostics.shared.record("energy.sample", fields)
        let batteryLabel = fields["batteryPercent"] == "unknown" ? "unknown" : "\(fields["batteryPercent"] ?? "unknown")%"
        summary = String(localized: "Battery: \(String(describing: batteryLabel)) · \(String(describing: charging))\nThermal: \(String(describing: thermal)) · Low Power Mode: \(process.isLowPowerModeEnabled ? "on" : "off")")
        if let cpu = fields["cpuPercentOneCore"] { summary += String(localized: "\nApp CPU: \(String(describing: cpu))% of one core (interval average)") }
        if let rate = fields["batteryPercentagePointsPerHour"] { summary += String(localized: "\nDevice battery drop: \(String(describing: rate)) percentage points/hour") }
    }
}
