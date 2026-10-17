// Preserve the iOS artwork; macOS needs its own transparent icon mask and sizes.
import AppKit

let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
let resources = root.appendingPathComponent("desktop/resources")
let source = root.appendingPathComponent("ios/App/Resources/Assets.xcassets/AppIcon.appiconset/AppIcon.png")
guard let appIcon = NSImage(contentsOf: source),
      let mark = NSImage(contentsOf: root.appendingPathComponent("web/public/assets/instant-mark.svg")) else {
    fatalError("The shared Impo artwork could not be loaded")
}

func png(size: Int, draw: (NSRect) -> Void) -> Data {
    let bitmap = NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: size, pixelsHigh: size,
        bitsPerSample: 8, samplesPerPixel: 4, hasAlpha: true, isPlanar: false, colorSpaceName: .deviceRGB,
        bytesPerRow: 0, bitsPerPixel: 0)!
    NSGraphicsContext.saveGraphicsState()
    NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: bitmap)
    NSGraphicsContext.current?.imageInterpolation = .high
    draw(NSRect(x: 0, y: 0, width: size, height: size))
    NSGraphicsContext.restoreGraphicsState()
    return bitmap.representation(using: .png, properties: [:])!
}

try Data(contentsOf: source).write(to: resources.appendingPathComponent("app-icon.png"))
let iconset = root.appendingPathComponent("desktop/build/Impo.iconset")
try FileManager.default.createDirectory(at: iconset, withIntermediateDirectories: true)
for size in [16, 32, 128, 256, 512] {
    for scale in [1, 2] {
        let pixels = size * scale
        let data = png(size: pixels) { bounds in
            let tile = bounds.insetBy(dx: bounds.width * 0.1, dy: bounds.height * 0.1)
            NSBezierPath(roundedRect: tile, xRadius: tile.width * 0.225, yRadius: tile.height * 0.225).addClip()
            appIcon.draw(in: tile, from: .zero, operation: .copy, fraction: 1)
        }
        try data.write(to: iconset.appendingPathComponent("icon_\(size)x\(size)\(scale == 2 ? "@2x" : "").png"))
        if pixels == 1024 { try data.write(to: resources.appendingPathComponent("app-icon-mac.png")) }
    }
}
let process = Process()
process.executableURL = URL(fileURLWithPath: "/usr/bin/iconutil")
process.arguments = ["-c", "icns", iconset.path, "-o", resources.appendingPathComponent("app-icon.icns").path]
try process.run(); process.waitUntilExit()
guard process.terminationStatus == 0 else { fatalError("iconutil failed") }

for scale in [1, 2] {
    let data = png(size: 18 * scale) { bounds in
        let height = bounds.height
        let width = height * 400 / 1150
        mark.draw(in: NSRect(x: (bounds.width - width) / 2, y: 0, width: width, height: height),
            from: NSRect(x: 440, y: 44, width: 400, height: 1150), operation: .copy, fraction: 1)
    }
    try data.write(to: resources.appendingPathComponent("tray-icon\(scale == 2 ? "@2x" : "").png"))
}
print("Generated Mac app and full-color menu-bar icons from the shared Impo artwork.")
