@preconcurrency import Darwin
import Foundation
import InstantClient
import os
import UIKit

final class ChatOpenMonitor: Sendable {
    enum Checkpoint: String, Sendable {
        case selection
        case history
        case merge
        case navigation
        case rows
        case message
        case markdown
        case widget
        case visible
    }

    struct Stall: Equatable, Sendable {
        let checkpoint: Checkpoint
        let elapsedMS: UInt64
        let unresponsiveMS: UInt64

        var error: NSError {
            NSError(domain: "ai.impo.chat_open_stall", code: 1, userInfo: [
                NSLocalizedDescriptionKey: "chat_open_stall",
                "last_checkpoint": checkpoint.rawValue,
                "elapsed_ms": elapsedMS,
                "unresponsive_ms": unresponsiveMS,
            ])
        }
    }

    struct Window: Sendable {
        let start: DispatchTime
        private var lastResponse: DispatchTime
        private(set) var active = true
        var checkpoint: Checkpoint = .selection

        init(now: DispatchTime) {
            start = now
            lastResponse = now
        }

        var deadline: DispatchTime { lastResponse + .seconds(3) }

        mutating func cancel() { active = false }

        mutating func sample(at now: DispatchTime, mainResponded: Bool) -> Stall? {
            guard active else { return nil }
            if now >= deadline {
                active = false
                return Stall(checkpoint: checkpoint,
                             elapsedMS: (now.uptimeNanoseconds - start.uptimeNanoseconds) / 1_000_000,
                             unresponsiveMS: (now.uptimeNanoseconds - lastResponse.uptimeNanoseconds) / 1_000_000)
            }
            if mainResponded {
                lastResponse = now
                if now >= start + .seconds(5) { active = false }
            }
            return nil
        }
    }

    typealias Reporter = @Sendable (Stall) -> Void
    @MainActor static var reporter: Reporter?
    @MainActor private static var current: ChatOpenMonitor?

    private let window = OSAllocatedUnfairLock(initialState: Window(now: .now()))
    private let report: Reporter

    private init(report: @escaping Reporter) { self.report = report }

    @MainActor static func begin() {
        cancel()
        guard let reporter, UIApplication.shared.applicationState == .active else { return }
        let monitor = ChatOpenMonitor(report: reporter)
        current = monitor
        monitor.scheduleHeartbeat()
        monitor.scheduleCheck(at: monitor.window.withLock { $0.deadline })
    }

    @MainActor static func mark(_ checkpoint: Checkpoint, _ detail: @autoclosure () -> String = "") {
        HangProbe.shared.mark(checkpoint.rawValue, detail())
        current?.window.withLock { $0.checkpoint = checkpoint }
    }

    @MainActor static func cancel() {
        current?.window.withLock { $0.cancel() }
        current = nil
    }

    @MainActor private func scheduleHeartbeat() {
        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(500)) { [weak self] in
            guard let self, Self.current === self else { return }
            guard UIApplication.shared.applicationState == .active else { Self.cancel(); return }
            if self.sample(mainResponded: true) != nil {
                self.scheduleHeartbeat()
            } else {
                Self.current = nil
            }
        }
    }

    private func scheduleCheck(at deadline: DispatchTime) {
        DispatchQueue.global(qos: .utility).asyncAfter(deadline: deadline) { [weak self] in
            guard let self, let next = self.sample(mainResponded: false) else { return }
            self.scheduleCheck(at: next)
        }
    }

    private func sample(mainResponded: Bool) -> DispatchTime? {
        let (stall, next) = window.withLock {
            let stall = $0.sample(at: .now(), mainResponded: mainResponded)
            return (stall, $0.active ? $0.deadline : nil)
        }
        if let stall {
            DispatchQueue.global(qos: .utility).async { [report] in report(stall) }
        }
        return next
    }
}

final class HangProbe: @unchecked Sendable {
    struct Event: Codable, Equatable, Sendable {
        let id: String
        let at: String
        let name: String
        let fields: [String: String]
        let stack: [String]
    }

    struct Report: Codable, Equatable, Sendable {
        let launch: String
        let app: String
        let os: String
        let device: String
        let events: [Event]
    }

    struct Trail: Sendable {
        private(set) var openedAt: UInt64 = 0
        private(set) var circle = ""
        private(set) var entries: [String] = []
        private(set) var counts: [String: Int] = [:]
        var settled = true

        mutating func open(_ circle: String, at now: UInt64) {
            self.circle = circle
            openedAt = now
            entries = []
            counts = [:]
            settled = false
        }

        mutating func mark(_ stage: String, _ detail: String, at now: UInt64) {
            counts[stage, default: 0] += 1
            entries.append("\((now - min(openedAt, now)) / 1_000_000):\(stage)\(detail.isEmpty ? "" : "=" + detail)")
            if entries.count > 80 { entries.removeFirst(entries.count - 60) }
        }

        var fields: [String: String] {
            var recent: [String] = []
            var length = 0
            for entry in entries.reversed() {
                length += entry.utf8.count + 1
                if length > 900 { break }
                recent.append(entry)
            }
            return ["circle": circle, "trail": recent.reversed().joined(separator: " "),
                    "counts": counts.sorted { $0.key < $1.key }.map { "\($0.key)=\($0.value)" }.joined(separator: " ")]
        }
    }

    private struct Access: Sendable {
        let url: URL
        let provider: any InstantTokenProvider
        var token: String?
    }

    private struct Shared: Sendable {
        var trail = Trail()
        var answered: UInt64 = 0
        var foreground = true
        var access: Access?
    }

    static let shared = HangProbe()
    static let samplePoints: [Double] = [0.8, 2, 3, 4, 6, 10, 20, 40]
    static let frameLimit = 110
    private static let depth = 400

    private let state = OSAllocatedUnfairLock(initialState: Shared())
    private let files = DispatchQueue(label: "ai.impo.hang-probe", qos: .userInitiated)
    private let launch = UUID().uuidString.lowercased()
    private let folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("HangProbe", isDirectory: true)
    private let session: URLSession = {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.timeoutIntervalForRequest = 15
        return URLSession(configuration: configuration)
    }()
    private let addresses = UnsafeMutablePointer<UInt>.allocate(capacity: HangProbe.depth)
    private let link = UnsafeMutablePointer<UInt>.allocate(capacity: 2)
    private let main = OSAllocatedUnfairLock<thread_t?>(initialState: nil)
    private var written = 0
    private var sending = false
    #if arch(arm64)
    private let registers = UnsafeMutablePointer<arm_thread_state64_t>.allocate(capacity: 1)
    #endif

    @MainActor func start(version: String, build: String) {
        let port = pthread_mach_thread_np(pthread_self())
        guard main.withLock({ value in
            guard value == nil else { return false }
            value = port
            return true
        }) else { return }
        app = "\(version) (\(build))"
        let system = UIDevice.current
        os = "\(system.systemName) \(system.systemVersion)"
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true,
            attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
        record("app.launch", ["memory_mb": String(Self.memory() / 1_048_576)])
        NotificationCenter.default.addObserver(forName: UIApplication.didReceiveMemoryWarningNotification, object: nil, queue: nil) { [weak self] _ in
            self?.record("app.memory_warning", ["memory_mb": String(Self.memory() / 1_048_576)])
        }
        let thread = Thread { [self] in watch(port) }
        thread.name = "ai.impo.hang-probe"
        thread.qualityOfService = .userInteractive
        thread.stackSize = 1_048_576
        thread.start()
    }

    private var app = "?"
    private var os = "?"
    private let device: String = {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }()

    private var running: Bool { main.withLock { $0 != nil } }

    func opened(_ circle: String) {
        guard running else { return }
        state.withLock { $0.trail.open(circle, at: DispatchTime.now().uptimeNanoseconds) }
        record("circle.open", ["circle": circle, "memory_mb": String(Self.memory() / 1_048_576)])
        refresh()
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("--hang-probe-block") {
            DispatchQueue.main.asyncAfter(deadline: .now() + 1) { Self.blockForCheck() }
        }
        #endif
    }

    func mark(_ stage: String, _ detail: String = "") {
        guard running else { return }
        let now = DispatchTime.now().uptimeNanoseconds
        state.withLock { $0.trail.mark(stage, detail, at: now) }
    }

    func setForeground(_ active: Bool) {
        guard running else { return }
        let changed = state.withLock { value in
            defer { value.foreground = active }
            return value.foreground != active
        }
        if changed { record(active ? "app.foreground" : "app.background") }
        if active { refresh() }
    }

    func connect(url: URL, provider: any InstantTokenProvider) {
        guard running else { return }
        state.withLock { $0.access = Access(url: url, provider: provider, token: nil) }
        refresh()
    }

    func record(_ name: String, _ fields: [String: String] = [:], stack: [String] = []) {
        guard running else { return }
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        let event = Event(id: UUID().uuidString.lowercased(), at: formatter.string(from: Date()), name: name,
                          fields: fields.filter { !$0.value.isEmpty }.mapValues { String($0.prefix(900)) }, stack: stack)
        files.async { [self] in
            let report = Report(launch: launch, app: app, os: os, device: device, events: [event])
            written += 1
            let name = "\(Int(Date().timeIntervalSince1970 * 1000))-\(String(format: "%05d", written)).json"
            if let data = try? JSONEncoder().encode(report) {
                try? data.write(to: folder.appendingPathComponent(name), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            }
            let kept = pending()
            for file in kept.dropLast(300) { try? FileManager.default.removeItem(at: file) }
            send()
        }
    }

    private func refresh() {
        guard let access = state.withLock({ $0.access }) else { return }
        Task.detached { [self] in
            let token = try? await access.provider.token()
            state.withLock { if $0.access?.url == access.url { $0.access?.token = token } }
            files.async { [self] in send() }
        }
    }

    private func pending() -> [URL] {
        ((try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)) ?? [])
            .filter { $0.pathExtension == "json" }.sorted { $0.lastPathComponent < $1.lastPathComponent }
    }

    private func send() {
        guard !sending, let access = state.withLock({ $0.access }), let token = access.token, let file = pending().first,
              let body = try? Data(contentsOf: file) else { return }
        sending = true
        var request = URLRequest(url: access.url.appendingPathComponent("api/v1/client-diagnostics"))
        request.httpMethod = "POST"
        request.httpBody = body
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        session.dataTask(with: request) { [self] _, response, _ in
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            files.async { [self] in
                sending = false
                if (200..<300).contains(status) || status == 400 || status == 413 {
                    try? FileManager.default.removeItem(at: file)
                    send()
                } else if status == 401 {
                    state.withLock { if $0.access?.token == token { $0.access?.token = nil } }
                }
            }
        }.resume()
    }

    private func watch(_ port: thread_t) {
        _ = capture(port)
        var ticket: UInt64 = 0
        var asked = DispatchTime.now().uptimeNanoseconds
        var refreshed = asked
        var next = 0
        var stalled = false
        while true {
            let before = DispatchTime.now().uptimeNanoseconds
            usleep(200_000)
            let now = DispatchTime.now().uptimeNanoseconds
            let (answered, foreground, trail) = state.withLock { ($0.answered, $0.foreground, $0.trail) }
            if now - refreshed > 20_000_000_000, foreground {
                refreshed = now
                refresh()
            }
            if now - before > 1_500_000_000 || !foreground {
                asked = now
                next = 0
                continue
            }
            let waited = Double(now - asked) / 1_000_000_000
            if answered == ticket {
                if stalled { record("main.recovered", ["seconds": String(format: "%.1f", waited)]) }
                stalled = false
                next = 0
                let sinceOpen = now - min(trail.openedAt, now)
                if !trail.settled, sinceOpen > 5_000_000_000 {
                    state.withLock { $0.trail.settled = true }
                    record("circle.responsive", trail.fields.merging(["memory_mb": String(Self.memory() / 1_048_576)]) { $1 })
                }
                ticket += 1
                asked = now
                let sent = ticket
                DispatchQueue.main.async { [self] in state.withLock { $0.answered = sent } }
                continue
            }
            guard next < Self.samplePoints.count, waited >= Self.samplePoints[next] else { continue }
            let brief = next == 0
            next += 1
            if brief, now - min(trail.openedAt, now) > 60_000_000_000 { continue }
            stalled = stalled || !brief
            let count = capture(port)
            var fields = trail.fields
            fields["seconds"] = String(format: "%.1f", waited)
            fields["since_open_ms"] = String((now - min(trail.openedAt, now)) / 1_000_000)
            fields["memory_mb"] = String(Self.memory() / 1_048_576)
            fields["depth"] = String(count)
            fields.merge(Self.activity(port)) { $1 }
            record(brief ? "main.slow" : "main.stall", fields, stack: symbols(count))
        }
    }

    private func capture(_ port: thread_t) -> Int {
        #if arch(arm64)
        let words = mach_msg_type_number_t(MemoryLayout<arm_thread_state64_t>.size / MemoryLayout<natural_t>.size)
        let raw = UnsafeMutableRawPointer(registers).assumingMemoryBound(to: natural_t.self)
        var size = words
        guard thread_suspend(port) == KERN_SUCCESS else { return 0 }
        defer { thread_resume(port) }
        guard thread_get_state(port, thread_state_flavor_t(ARM_THREAD_STATE64), raw, &size) == KERN_SUCCESS else { return 0 }
        let mask: UInt = 0x0000_000F_FFFF_FFFF
        addresses[0] = UInt(registers.pointee.__pc) & mask
        addresses[1] = UInt(registers.pointee.__lr) & mask
        var count = 2
        var frame = UInt(registers.pointee.__fp)
        while count < Self.depth, frame != 0, frame & 7 == 0 {
            var read: vm_size_t = 0
            guard vm_read_overwrite(mach_task_self_, vm_address_t(frame), 16, vm_address_t(UInt(bitPattern: link)), &read) == KERN_SUCCESS,
                  read == 16 else { break }
            let address = link[1] & mask
            if address == 0 { break }
            addresses[count] = address
            count += 1
            if link[0] <= frame { break }
            frame = link[0]
        }
        return count
        #else
        return 0
        #endif
    }

    private func symbols(_ count: Int) -> [String] {
        let head = min(count, Self.frameLimit - 30)
        let indices = Array(0..<head) + Array(max(head, count - 30)..<max(head, count))
        return indices.map { index in
            var info = Dl_info()
            guard dladdr(UnsafeRawPointer(bitPattern: addresses[index]), &info) != 0, let path = info.dli_fname, let base = info.dli_fbase else {
                return "\(index) ? 0x\(String(addresses[index], radix: 16))"
            }
            let image = String(cString: path).split(separator: "/").last.map(String.init) ?? "?"
            let offset = String(addresses[index] - UInt(bitPattern: base), radix: 16)
            let symbol = image == "Instant" ? "" : info.dli_sname.map { " " + String(cString: $0) } ?? ""
            return String("\(index) \(image)+0x\(offset)\(symbol)".unicodeScalars.filter { $0.isASCII && $0.value > 31 }.prefix(118).map(Character.init))
        }
    }

    private static func activity(_ port: thread_t) -> [String: String] {
        var info = thread_basic_info()
        var size = mach_msg_type_number_t(MemoryLayout<thread_basic_info>.size / MemoryLayout<natural_t>.size)
        let result = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(size)) { thread_info(port, thread_flavor_t(THREAD_BASIC_INFO), $0, &size) }
        }
        guard result == KERN_SUCCESS else { return [:] }
        let states = [TH_STATE_RUNNING: "running", TH_STATE_STOPPED: "stopped", TH_STATE_WAITING: "waiting",
                      TH_STATE_UNINTERRUPTIBLE: "uninterruptible", TH_STATE_HALTED: "halted"]
        return ["main_cpu_percent": String(Int(info.cpu_usage) * 100 / Int(TH_USAGE_SCALE)), "main_state": states[info.run_state] ?? "?"]
    }

    private static func memory() -> UInt64 {
        var info = task_vm_info_data_t()
        var size = mach_msg_type_number_t(MemoryLayout<task_vm_info_data_t>.size / MemoryLayout<natural_t>.size)
        let result = withUnsafeMutablePointer(to: &info) {
            $0.withMemoryRebound(to: integer_t.self, capacity: Int(size)) { task_info(mach_task_self_, task_flavor_t(TASK_VM_INFO), $0, &size) }
        }
        return result == KERN_SUCCESS ? info.phys_footprint : 0
    }

    #if DEBUG
    @inline(never) private static func blockForCheck() {
        let end = Date().addingTimeInterval(7)
        var value = 0.0
        while Date() < end { value += sin(value + 1) }
        ListeningDiagnostics.shared.record("hang_probe.check", ["ms": String(Int(value.magnitude))])
    }
    #endif
}
