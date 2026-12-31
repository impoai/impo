import Foundation
import CoreFoundation
#if os(iOS)
import CoreMotion
import AVFoundation
import Metal
#endif

public struct MiniGameAsset: Sendable, Equatable {
    public let bytes: Int
    public let type: String
}

public struct GameRuntimeUpdate: Error, Equatable, Sendable {
    public let minimum: Int
    public let installed: MiniGameRuntime

    public var requiredVersion: String { MiniGameRuntime.displayVersion(minimum) }
    public var currentVersion: String { MiniGameRuntime.displayVersion(installed.rawValue) }

    public init(minimum: Int, installed: MiniGameRuntime = .current) {
        self.minimum = minimum
        self.installed = installed
    }
}

public enum MiniGameRuntime: Int, Sendable {
    case unsupported = 0
    case legacy = 1
    case sdk11 = 2
    case sdk12 = 3
    case sdk13 = 4
    case sdk14 = 5
    case sdk15 = 6
    case sdk20 = 7
    case host21 = 8
    case host22 = 9
    case godot = 10
    case host24 = 11

    case tilt = 13
    case face = 14
    case combined = 15
    case host26 = 16
    case host26Tilt = 17
    case host26Face = 18
    case host26Combined = 19

    public var supportsTilt: Bool { [.tilt, .combined, .host26Tilt, .host26Combined].contains(self) }
    public var supportsFace: Bool { [.face, .combined, .host26Face, .host26Combined].contains(self) }
    public var supportsTracking: Bool { rawValue >= Self.host26.rawValue }

    /// A folder of the shared `minigames` resources, which an app copies whole or folder by folder.
    public static func resources(_ name: String) -> URL? {
        Bundle.main.url(forResource: name, withExtension: nil, subdirectory: "minigames") ?? Bundle.main.url(forResource: name, withExtension: nil)
    }

    func acceptsMinimum(_ minimum: Int) -> Bool {
        switch minimum {
        case 12, 14: supportsFace
        case 13: supportsTilt
        case 16: supportsTracking
        default: minimum > 0 && minimum <= Self.host24.rawValue && minimum <= rawValue
        }
    }

    public static let current: MiniGameRuntime = {
        #if os(visionOS)
        // The spatial host ships Godot but does not request camera, head or hand data.
        return resources("godot") == nil ? .host22 : .godot
        #else
        let tracking = resources("tracking") != nil
        #if os(iOS) && !targetEnvironment(simulator) && !targetEnvironment(macCatalyst)
        let face = resources("gnm") != nil
            && Bundle.main.object(forInfoDictionaryKey: "NSCameraUsageDescription") != nil
            && MTLCreateSystemDefaultDevice()?.supportsFamily(.apple5) == true
            && AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: .front) != nil
            && [.notDetermined, .authorized].contains(AVCaptureDevice.authorizationStatus(for: .video))
        if Bundle.main.object(forInfoDictionaryKey: "MiniGameTiltEnabled") as? Bool == true,
           Bundle.main.object(forInfoDictionaryKey: "NSMotionUsageDescription") != nil {
            let sensors = CMMotionManager()
            if sensors.isGyroAvailable && sensors.isDeviceMotionAvailable {
                return tracking ? (face ? .host26Combined : .host26Tilt) : (face ? .combined : .tilt)
            }
        }
        if face { return tracking ? .host26Face : .face }
        #endif
        return tracking ? .host26 : .host24
        #endif
    }()
    public static let baseline = MiniGameRuntime.sdk20

    public static func displayVersion(_ revision: Int) -> String {
        if revision == legacy.rawValue { return "1.0" }
        return MiniGameRuntime(rawValue: revision)?.sdkVersion ?? "r\(revision)"
    }

    public var sdkVersion: String? {
        switch self {
        case .unsupported, .legacy: nil
        case .sdk11: "1.1"
        case .sdk12: "1.2"
        case .sdk13: "1.3"
        case .sdk14: "1.4"
        case .sdk15: "1.5"
        case .sdk20: "2.0"
        case .host21: "2.1"
        case .host22: "2.2"
        case .godot: "2.3"
        case .host24: "2.4"
        case .tilt: "2.4+tilt"
        case .face: "2.5+face"
        case .combined: "2.5+face+tilt"
        case .host26: "2.6"
        case .host26Tilt: "2.6+tilt"
        case .host26Face: "2.6+face"
        case .host26Combined: "2.6+face+tilt"
        }
    }

    public func supports(minRuntime: Int, packRuntime: Int?) -> Bool {
        let profile = packRuntime ?? minRuntime
        return acceptsMinimum(minRuntime) && (minRuntime <= Self.host24.rawValue || profile == Self.sdk20.rawValue) && profile > 0 && profile <= minRuntime &&
            Self.pack(profile) != nil && (packRuntime == nil || minRuntime >= Self.baseline.rawValue)
    }

    static func pack(_ profile: Int) -> MiniGameRuntime? {
        profile > 0 && (profile <= sdk20.rawValue || profile == godot.rawValue) ? MiniGameRuntime(rawValue: profile) : nil
    }

    public var packLimit: Int { (rawValue >= 4 ? 64 : 8) * 1024 * 1024 }

    func accepts(_ manifest: [String: Any], files: [String: Data]) -> Bool {
        let linked = files["godot.js"] != nil
        let modules = Set(files.keys.filter { $0.lowercased().hasPrefix("toy12/") || $0.lowercased().hasPrefix("toynext/") })
        switch self {
        case .unsupported, .host21, .host22, .host24, .tilt, .face, .combined, .host26, .host26Tilt, .host26Face, .host26Combined: return false
        case .godot:
            return manifest["requiresSDK"] as? String == sdkVersion && manifest["requiresGodot"] as? String == "4.6" &&
                manifest["sdkModules"] == nil && files.keys.allSatisfy { !$0.hasSuffix(".js") || $0 == "game.js" } &&
                assets(manifest, files: files)?.keys.sorted() == ["assets/game.bin"] &&
                files["assets/game.bin"]?.starts(with: Data("GDPC".utf8)) == true
        case .legacy:
            return manifest["requiresSDK"] == nil && manifest["sdkModules"] == nil && !linked && modules.isEmpty
        case .sdk11:
            return manifest["requiresSDK"] as? String == sdkVersion && linked && modules.isEmpty && manifest["sdkModules"] == nil
        default:
            guard manifest["requiresSDK"] as? String == sdkVersion, linked,
                  let names = manifest["sdkModules"] as? [String], names.count <= 256,
                  names.contains("math"), Set(names).count == names.count,
                  names.allSatisfy({ $0.wholeMatch(of: /[a-z][a-z0-9]*/) != nil }),
                  !names.contains("random") || files["licenses/pcg.json"] != nil,
                  files["lobby.js"] == nil, files["table-client.js"] == nil else { return false }
            let directory = self == .sdk12 ? "toy12" : "toyNext"
            guard modules == Set(names.map { "\(directory)/\($0).js" }) else { return false }
            return self == .sdk12 || (names == names.sorted() && assets(manifest, files: files) != nil)
        }
    }

    func assets(_ manifest: [String: Any], files: [String: Data]) -> [String: MiniGameAsset]? {
        guard rawValue >= 4 else { return [:] }
        guard let entries = manifest["assets"] as? [[String: Any]], entries.count <= 96 else { return nil }
        var assets = [String: MiniGameAsset]()
        var paths = [String]()
        var total = 0
        for entry in entries {
            guard Set(entry.keys) == ["path", "bytes", "type"],
                  let path = entry["path"] as? String,
                  path.wholeMatch(of: /assets\/(?:[a-z0-9_-]+\/)*[a-z0-9_-]+\.(?:png|jpg|jpeg|webp|wav|mp3|bin)/) != nil,
                  let data = files[path], let count = entry["bytes"] as? NSNumber,
                  CFGetTypeID(count) != CFBooleanGetTypeID(), count.doubleValue == Double(data.count),
                  (1...16 * 1024 * 1024).contains(data.count), validPackAsset(path, data),
                  let type = entry["type"] as? String, type == Self.assetType(path),
                  assets[path] == nil else { return nil }
            paths.append(path)
            total += data.count
            assets[path] = MiniGameAsset(bytes: data.count, type: type)
        }
        let code = files.filter { $0.key.hasSuffix(".js") || $0.key.hasSuffix(".json") }
        guard paths == paths.sorted(), total <= 48 * 1024 * 1024,
              code.values.allSatisfy({ $0.count <= 1024 * 1024 && String(data: $0, encoding: .utf8) != nil }),
              code.values.reduce(0, { $0 + $1.count }) <= 8 * 1024 * 1024,
              Set(files.keys) == Set(code.keys).union(assets.keys) else { return nil }
        return assets
    }

    static func assetType(_ path: String) -> String {
        switch path.split(separator: ".").last {
        case "png": "image/png"
        case "jpg", "jpeg": "image/jpeg"
        case "webp": "image/webp"
        case "wav": "audio/wav"
        case "mp3": "audio/mpeg"
        default: "application/octet-stream"
        }
    }
}
