import AppKit

let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
let resources = root.appendingPathComponent("desktop/resources")
let generator = Process()
generator.executableURL = URL(fileURLWithPath: "/usr/bin/env")
generator.arguments = ["swift", root.appendingPathComponent("scripts/app-icons.swift").path]
try generator.run(); generator.waitUntilExit()
guard generator.terminationStatus == 0 else { fatalError("The app icon renderer failed") }
guard let mark = NSImage(contentsOf: root.appendingPathComponent("ios/Brand/Assets.xcassets/ImpoMark.imageset/ImpoMark.png")) else {
    fatalError("The in-app Impo mark could not be loaded")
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

for scale in [1, 2] {
    let data = png(size: 18 * scale) { bounds in
        let height = bounds.height
        let width = height * mark.size.width / mark.size.height
        mark.draw(in: NSRect(x: (bounds.width - width) / 2, y: 0, width: width, height: height),
            from: .zero, operation: .copy, fraction: 1)
    }
    try data.write(to: resources.appendingPathComponent("tray-icon\(scale == 2 ? "@2x" : "").png"))
}
// A downloaded update: the same full-color mark beside an orange badge with an up arrow.
let badge = NSColor(srgbRed: 0xE0 / 255.0, green: 0x91 / 255.0, blue: 0x4D / 255.0, alpha: 1)
for scale in [1, 2] {
    let data = png(size: 18 * scale) { bounds in
        let unit = bounds.height / 18
        let height = bounds.height
        let width = height * mark.size.width / mark.size.height
        mark.draw(in: NSRect(x: unit, y: 0, width: width, height: height),
            from: .zero, operation: .copy, fraction: 1)
        let circle = NSRect(x: 9 * unit, y: 1 * unit, width: 9 * unit, height: 9 * unit)
        badge.setFill(); NSBezierPath(ovalIn: circle).fill()
        let arrow = NSBezierPath()
        arrow.lineWidth = 1.4 * unit; arrow.lineCapStyle = .round; arrow.lineJoinStyle = .round
        arrow.move(to: NSPoint(x: circle.midX, y: circle.minY + 2.2 * unit))
        arrow.line(to: NSPoint(x: circle.midX, y: circle.maxY - 2.2 * unit))
        arrow.move(to: NSPoint(x: circle.midX - 2 * unit, y: circle.maxY - 4.2 * unit))
        arrow.line(to: NSPoint(x: circle.midX, y: circle.maxY - 2.2 * unit))
        arrow.line(to: NSPoint(x: circle.midX + 2 * unit, y: circle.maxY - 4.2 * unit))
        NSColor.white.setStroke(); arrow.stroke()
    }
    try data.write(to: resources.appendingPathComponent("tray-icon-update\(scale == 2 ? "@2x" : "").png"))
}
let unreadRed = NSColor(srgbRed: 0xFF / 255.0, green: 0x3B / 255.0, blue: 0x30 / 255.0, alpha: 1)
for scale in [1, 2] {
    let data = png(size: 18 * scale) { bounds in
        let unit = bounds.height / 18
        let height = bounds.height
        let width = height * mark.size.width / mark.size.height
        mark.draw(in: NSRect(x: unit, y: 0, width: width, height: height),
            from: .zero, operation: .copy, fraction: 1)
        unreadRed.setFill(); NSBezierPath(ovalIn: NSRect(x: 10 * unit, y: 10 * unit, width: 7 * unit, height: 7 * unit)).fill()
    }
    try data.write(to: resources.appendingPathComponent("tray-icon-unread\(scale == 2 ? "@2x" : "").png"))
}
print("Generated Mac app and full-color menu-bar icons from the shared Impo artwork.")
